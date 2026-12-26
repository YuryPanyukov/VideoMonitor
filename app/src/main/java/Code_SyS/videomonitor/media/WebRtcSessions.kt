package Code_SyS.videomonitor.media

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import androidx.core.content.ContextCompat
import Code_SyS.videomonitor.data.VideoQuality
import Code_SyS.videomonitor.protocol.MsgType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.RTCStatsCollectorCallback
import org.webrtc.RTCStatsReport
import org.webrtc.RtpReceiver
import org.webrtc.RtpSender
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoSink
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

internal open class SimpleSdpObserver : SdpObserver {
    override fun onCreateSuccess(sdp: SessionDescription?) {}
    override fun onSetSuccess() {}
    override fun onCreateFailure(error: String?) {}
    override fun onSetFailure(error: String?) {}
}

/**
 * Медиа-сессия наблюдателя: отправляет клиенту микрофон и камеру,
 * принимает голос клиента (воспроизводится через WebRTC ADM).
 *
 * В режиме «только звук» ([audioOnly] = true) камера не открывается и видеотрек
 * не создаётся — остаётся микрофон, статистика уровня звука и тревоги по громкости.
 */
class ObserverMediaSession(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onSignal: (String, Map<String, String>) -> Unit,
    private val onAudioLevel: (Double) -> Unit,
    private val onLog: (String) -> Unit = {},
    private val motionDetectionEnabled: () -> Boolean = { false },
    private val onMotion: () -> Unit = {},
    private val previewSinkProvider: () -> VideoSink? = { null },
    private val previewEglContext: EglBase.Context? = null,
    private val preferredCameraId: () -> String? = { null },
    private val onCameraReady: (ObserverCameraCapturer) -> Unit = {},
    private val audioOnly: Boolean = false
) {
    private val resources = WebRtcCore.createResources(context, previewEglContext)
    private var pc: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var audioTrack: AudioTrack? = null
    private var videoSource: VideoSource? = null
    private var videoTrack: VideoTrack? = null
    private var videoSender: RtpSender? = null
    @Volatile
    private var cameraCapturer: ObserverCameraCapturer? = null
    private var surfaceHelper: SurfaceTextureHelper? = null
    private val audioManager by lazy {
        context.applicationContext.getSystemService(AudioManager::class.java)
    }

    private val iceLock = Any()
    private val pendingRemoteIce = ArrayDeque<IceCandidate>()
    private var remoteDescriptionSet = false
    private var statsJob: Job? = null
    @Volatile
    private var closed = false
    @Volatile
    private var desiredQuality: VideoQuality = VideoQuality.MEDIUM

    fun startWithOffer(offerSdp: String) {
        if (closed) return
        val config = PeerConnection.RTCConfiguration(emptyList<PeerConnection.IceServer>()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        val peer = resources.factory.createPeerConnection(config, buildObserver())
        if (peer == null) {
            onLog("Не удалось создать PeerConnection наблюдателя")
            return
        }
        pc = peer

        routeAudioForCall()

        runCatching {
            val src = resources.factory.createAudioSource(MediaConstraints())
            audioSource = src
            val track = resources.factory.createAudioTrack("observer-audio", src)
            audioTrack = track
            peer.addTrack(track)
        }.onFailure { onLog("Аудио недоступно: ${it.message}") }

        if (audioOnly) {
            // Режим «только звук»: камера не нужна — не открываем её и не создаём видеотрек.
            onLog("Режим «только звук»: камера не используется")
        } else {
            val cameraTrack = createCameraTrack()
            if (cameraTrack != null) {
                videoTrack = cameraTrack
                videoSender = peer.addTrack(cameraTrack)
                applyVideoQuality(desiredQuality)
            }
        }

        val offer = SessionDescription(SessionDescription.Type.OFFER, offerSdp)
        peer.setRemoteDescription(object : SimpleSdpObserver() {
            override fun onSetSuccess() {
                flushPendingIce(peer)
                peer.createAnswer(object : SimpleSdpObserver() {
                    override fun onCreateSuccess(sdp: SessionDescription?) {
                        if (sdp == null) return
                        peer.setLocalDescription(object : SimpleSdpObserver() {
                            override fun onSetSuccess() {
                                onSignal(MsgType.ANSWER, mapOf("sdp" to sdp.description))
                                applyVideoQuality(desiredQuality)
                                startStatsLoop(peer)
                            }

                            override fun onSetFailure(error: String?) {
                                onLog("setLocalDescription(answer): $error")
                            }
                        }, sdp)
                    }

                    override fun onCreateFailure(error: String?) {
                        onLog("createAnswer: $error")
                    }
                }, MediaConstraints())
            }

            override fun onSetFailure(error: String?) {
                onLog("setRemoteDescription(offer): $error")
            }
        }, offer)
    }

    fun handleIce(sdpMid: String, sdpMLineIndex: Int, candidate: String) {
        val ice = IceCandidate(sdpMid.ifBlank { null }, sdpMLineIndex, candidate)
        val peer = pc
        val addedDirectly = synchronized(iceLock) {
            if (remoteDescriptionSet && peer != null) {
                true
            } else {
                pendingRemoteIce.add(ice)
                false
            }
        }
        if (addedDirectly) runCatching { peer?.addIceCandidate(ice) }
    }

    private fun flushPendingIce(peer: PeerConnection) {
        val queued = synchronized(iceLock) {
            remoteDescriptionSet = true
            pendingRemoteIce.toList().also { pendingRemoteIce.clear() }
        }
        queued.forEach { runCatching { peer.addIceCandidate(it) } }
    }

    private fun createCameraTrack(): VideoTrack? {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) return null
        return runCatching {
            val capturer = ObserverCameraCapturer(
                context = context,
                eglContext = resources.eglBase.eglBaseContext,
                onLog = onLog,
                motionDetectionEnabled = motionDetectionEnabled,
                onMotion = onMotion,
                previewSinkProvider = previewSinkProvider,
                initialCameraId = preferredCameraId(),
                onCameraReady = onCameraReady
            )
            // isScreencast=false: камера отдаёт кадры с metadata rotation,
            // которую должен применить энкодер (для screencast=false).
            val source = resources.factory.createVideoSource(false)
            val helper = SurfaceTextureHelper.create("ObserverCamera", resources.eglBase.eglBaseContext)
            capturer.initialize(helper, context, source.capturerObserver)
            capturer.startCapture(1280, 720, 15)
            cameraCapturer = capturer
            videoSource = source
            surfaceHelper = helper
            resources.factory.createVideoTrack("observer-video", source)
        }.onFailure {
            onLog("Камера недоступна: ${it.message}")
        }.getOrNull()
    }

    /** Активный захват камеры этой медиа-сессии (для управления зумом/фокусом). */
    val camera: ObserverCameraCapturer? get() = cameraCapturer

    /**
     * Нужна ли камере этого сеанса. В режиме «только звук» камерой владеет
     * локальный предпросмотр наблюдателя, а не медиа-сессия.
     */
    val usesCamera: Boolean get() = !audioOnly

    /** Фонарик во время передачи видео: включается в сеансе камеры. */
    fun setTorch(on: Boolean): Boolean = cameraCapturer?.setTorch(on) == true

    /** Переключение камеры на ходу (без разрыва медиа-сессии). */
    fun switchCamera(id: String?): Boolean = cameraCapturer?.switchCamera(id) == true

    val activeCameraId: String? get() = cameraCapturer?.activeCameraId

    /** Записывает короткий клип по событию (движение или громкий звук). */
    fun recordEventClip(file: java.io.File, durationMs: Long, onFinished: (Boolean) -> Unit) {
        val capturer = cameraCapturer
        // В режиме «только звук» камеры нет — клип записать нечем.
        if (capturer == null) {
            onFinished(false)
            return
        }
        capturer.recordClip(file, durationMs, onFinished)
    }

    /** Применяет пресет качества к видеокодеру (битрейт и масштаб). */
    fun applyVideoQuality(quality: VideoQuality) {
        desiredQuality = quality
        val sender = videoSender ?: return
        runCatching {
            val params = sender.parameters
            params.encodings.forEach { encoding ->
                encoding.maxBitrateBps = quality.maxBitrateBps
                encoding.scaleResolutionDownBy = quality.scaleResolutionDownBy
            }
            sender.setParameters(params)
        }.onFailure { onLog("Не удалось применить качество видео: ${it.message}") }
    }

    private fun routeAudioForCall() {
        runCatching {
            audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
            audioManager?.isSpeakerphoneOn = true
        }.onFailure { onLog("Не удалось переключить аудиовыход: ${it.message}") }
    }

    private fun restoreAudioRoute() {
        runCatching {
            audioManager?.isSpeakerphoneOn = false
            audioManager?.mode = AudioManager.MODE_NORMAL
        }
    }

    private fun startStatsLoop(peer: PeerConnection) {
        statsJob?.cancel()
        statsJob = scope.launch(Dispatchers.Default) {
            while (isActive && !closed) {
                delay(500)
                runCatching {
                    peer.getStats(object : RTCStatsCollectorCallback {
                        override fun onStatsDelivered(report: RTCStatsReport?) {
                            if (report == null) return
                            val level = report.statsMap.values
                                .mapNotNull { AudioLevelParser.extract(it.type, it.members) }
                                .maxOrNull()
                            if (level != null) onAudioLevel(level)
                        }
                    })
                }
            }
        }
    }

    private fun buildObserver() = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidate(candidate: IceCandidate?) {
            val c = candidate ?: return
            onSignal(
                MsgType.ICE,
                mapOf(
                    "sdpMid" to (c.sdpMid ?: ""),
                    "sdpMLineIndex" to c.sdpMLineIndex.toString(),
                    "candidate" to c.sdp
                )
            )
        }

        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
        override fun onAddStream(stream: MediaStream?) {}
        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(channel: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
        override fun onTrack(transceiver: RtpTransceiver?) {}
    }

    fun close() {
        if (closed) return
        closed = true
        statsJob?.cancel()
        statsJob = null
        runCatching { cameraCapturer?.stopCapture() }
        runCatching { cameraCapturer?.dispose() }
        cameraCapturer = null
        runCatching { surfaceHelper?.dispose() }
        surfaceHelper = null
        restoreAudioRoute()
        runCatching { videoTrack?.dispose() }
        videoTrack = null
        runCatching { videoSource?.dispose() }
        videoSource = null
        runCatching { audioTrack?.dispose() }
        audioTrack = null
        runCatching { audioSource?.dispose() }
        audioSource = null
        runCatching { pc?.close() }
        runCatching { pc?.dispose() }
        pc = null
        resources.dispose()
    }
}
