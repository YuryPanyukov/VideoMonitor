package Code_SyS.videomonitor.media

import android.content.Context
import android.util.Log
import Code_SyS.videomonitor.protocol.MsgType
import kotlinx.coroutines.CoroutineScope
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoSink
import org.webrtc.VideoTrack

/**
 * Медиа-сессия клиента: принимает видео и аудио наблюдателя,
 * отправляет голос клиента при включённом микрофоне.
 */
class ClientMediaSession(
    context: Context,
    @Suppress("unused") private val scope: CoroutineScope,
    private val onSignal: (String, Map<String, String>) -> Unit,
    private val onVideoTrack: (VideoTrack?) -> Unit = {},
    private val onIceState: (PeerConnection.IceConnectionState?) -> Unit = {},
    private val onError: (String) -> Unit = {},
    private val onVideoSize: (Int, Int) -> Unit = { _, _ -> },
    private val onLog: (String) -> Unit = {},
    eglContext: EglBase.Context? = null
) {
    private val resources = WebRtcCore.createResources(context, eglContext)
    private var pc: PeerConnection? = null
    private var audioSource: AudioSource? = null
    private var localAudioTrack: AudioTrack? = null
    private var remoteVideoTrack: VideoTrack? = null
    private var renderer: VideoSink? = null

    // Сообщает размер кадра (с учётом поворота) для адаптивного контейнера видео.
    private val sizeReporter = VideoSink { frame ->
        val w = frame.buffer.width
        val h = frame.buffer.height
        val rotated = frame.rotation == 90 || frame.rotation == 270
        val dw = if (rotated) h else w
        val dh = if (rotated) w else h
        if (dw > 0 && dh > 0) onVideoSize(dw, dh)
    }

    private val iceLock = Any()
    private val pendingRemoteIce = ArrayDeque<IceCandidate>()
    private var remoteDescriptionSet = false
    @Volatile
    private var localDescriptionSet = false
    @Volatile
    private var talkEnabled = false
    @Volatile
    private var closed = false

    private fun reportError(message: String) {
        onLog(message)
        onError(message)
    }

    fun start() {
        if (closed) return
        val config = PeerConnection.RTCConfiguration(emptyList<PeerConnection.IceServer>()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        }
        val peer = resources.factory.createPeerConnection(config, buildObserver())
        if (peer == null) {
            reportError("Не удалось создать WebRTC-соединение")
            return
        }
        pc = peer

        runCatching {
            val src = resources.factory.createAudioSource(MediaConstraints())
            audioSource = src
            // Трек добавляется включённым, чтобы в SDP аудио-линия была sendrecv;
            // глушим его уже после установки локального описания.
            val track = resources.factory.createAudioTrack("client-audio", src)
            localAudioTrack = track
            peer.addTrack(track)
        }.onFailure { reportError("Микрофон клиента недоступен: ${it.message}") }

        runCatching {
            peer.addTransceiver(
                MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
            )
        }.onFailure { reportError("Не удалось добавить видео-трансивер: ${it.message}") }

        peer.createOffer(object : SimpleSdpObserver() {
            override fun onCreateSuccess(sdp: SessionDescription?) {
                if (sdp == null) return
                peer.setLocalDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        localDescriptionSet = true
                        onLog("Локальное описание клиента: ${sdp.description.length} символов")
                        onSignal(MsgType.OFFER, mapOf("sdp" to sdp.description))
                        runCatching { localAudioTrack?.setEnabled(talkEnabled) }
                    }

                    override fun onSetFailure(error: String?) {
                        reportError("Ошибка установки локального описания: $error")
                    }
                }, sdp)
            }

            override fun onCreateFailure(error: String?) {
                reportError("Ошибка создания offer: $error")
            }
        }, MediaConstraints())
    }

    fun handleAnswer(answerSdp: String) {
        val peer = pc ?: return
        val answer = SessionDescription(SessionDescription.Type.ANSWER, answerSdp)
        peer.setRemoteDescription(object : SimpleSdpObserver() {
            override fun onSetSuccess() {
                flushPendingIce(peer)
            }

            override fun onSetFailure(error: String?) {
                reportError("Ошибка принятия ответа наблюдателя: $error")
            }
        }, answer)
    }

    private fun flushPendingIce(peer: PeerConnection) {
        val queued = synchronized(iceLock) {
            remoteDescriptionSet = true
            pendingRemoteIce.toList().also { pendingRemoteIce.clear() }
        }
        queued.forEach { runCatching { peer.addIceCandidate(it) } }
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

    fun setTalkEnabled(enabled: Boolean) {
        talkEnabled = enabled
        if (localDescriptionSet || enabled) {
            runCatching { localAudioTrack?.setEnabled(enabled) }
            onLog("Режим «говорить»: ${if (enabled) "включён" else "выключен"}")
        }
    }

    fun attachRenderer(sink: VideoSink?) {
        renderer?.let { old -> runCatching { remoteVideoTrack?.removeSink(old) } }
        renderer = sink
        if (sink != null) {
            runCatching { remoteVideoTrack?.addSink(sink) }
        }
    }

    private var rotationLogged = false

    private fun attachRemoteVideo(track: VideoTrack) {
        if (remoteVideoTrack === track) return
        renderer?.let { runCatching { remoteVideoTrack?.removeSink(it) } }
        runCatching { remoteVideoTrack?.removeSink(sizeReporter) }
        remoteVideoTrack = track
        renderer?.let { runCatching { track.addSink(it) } }
        runCatching { track.addSink(sizeReporter) }
        if (!rotationLogged) {
            rotationLogged = true
            Log.d("VIDEO_ROT", "Client: videoTrack added, " +
                "track.id=${track.id()}, " +
                "renderer=${renderer != null}")
        }
        onVideoTrack(track)
    }

    private fun buildObserver() = object : PeerConnection.Observer {
        override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
            onIceState(state)
        }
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
        override fun onAddStream(stream: MediaStream?) {
            stream?.videoTracks?.forEach { track -> attachRemoteVideo(track) }
        }

        override fun onRemoveStream(stream: MediaStream?) {}
        override fun onDataChannel(channel: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
            val track = receiver?.track()
            if (track is VideoTrack) attachRemoteVideo(track)
        }

        override fun onTrack(transceiver: RtpTransceiver?) {
            val track = transceiver?.receiver?.track()
            if (track is VideoTrack) attachRemoteVideo(track)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        attachRenderer(null)
        runCatching { remoteVideoTrack?.dispose() }
        remoteVideoTrack = null
        runCatching { onVideoTrack(null) }
        runCatching { localAudioTrack?.dispose() }
        localAudioTrack = null
        runCatching { audioSource?.dispose() }
        audioSource = null
        runCatching { pc?.close() }
        runCatching { pc?.dispose() }
        pc = null
        resources.dispose()
    }
}
