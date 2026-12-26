package Code_SyS.videomonitor.client

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import Code_SyS.videomonitor.RadioNannyApp
import Code_SyS.videomonitor.data.SettingsRepository
import Code_SyS.videomonitor.data.VideoQuality
import Code_SyS.videomonitor.media.CameraCatalog
import Code_SyS.videomonitor.media.CameraOption
import Code_SyS.videomonitor.media.ClientMediaSession
import Code_SyS.videomonitor.notify.AlertNotifier
import Code_SyS.videomonitor.protocol.AlertKind
import Code_SyS.videomonitor.protocol.ConnectionInfo
import Code_SyS.videomonitor.protocol.MsgType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.webrtc.EglBase
import org.webrtc.PeerConnection
import org.webrtc.SurfaceViewRenderer

enum class MediaStatus { OFF, CONNECTING, CONNECTED, FAILED }

/**
 * Хранит намерение пользователя смотреть/слушать и решает,
 * нужно ли автоматически поднять медиа после восстановления сигнального соединения.
 */
internal class MediaAutoRestart {
    private var wanted = false
    private var connected = false

    fun userStart() {
        wanted = true
    }

    fun userStop() {
        wanted = false
    }

    fun newConnection() {
        wanted = false
        connected = false
    }

    fun onState(isConnected: Boolean): Boolean {
        val shouldRestart = isConnected && !connected && wanted
        connected = isConnected
        return shouldRestart
    }
}

class ClientViewModel(app: Application) : AndroidViewModel(app) {
    private val settings = (app as RadioNannyApp).settings
    private val manager = ClientConnectionManager(
        scope = viewModelScope,
        clientIdProvider = { settings.getOrCreateClientId() }
    )
    private val notifier = AlertNotifier(app)
    private val mediaScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Общий EglBase для рендерера клиента (живёт до onCleared). */
    val eglBase: EglBase by lazy { EglBase.create() }

    val state: StateFlow<ClientState> = manager.state

    private val _batteryPercent = MutableStateFlow<Int?>(null)
    val batteryPercent: StateFlow<Int?> = _batteryPercent.asStateFlow()

    private val _batteryCharging = MutableStateFlow(false)
    val batteryCharging: StateFlow<Boolean> = _batteryCharging.asStateFlow()

    private val _torchOn = MutableStateFlow<Boolean?>(null)
    val torchOn: StateFlow<Boolean?> = _torchOn.asStateFlow()

    private val _torchError = MutableStateFlow<String?>(null)
    val torchError: StateFlow<String?> = _torchError.asStateFlow()

    private val _alertText = MutableStateFlow<String?>(null)
    val alertText: StateFlow<String?> = _alertText.asStateFlow()

    private val _mediaActive = MutableStateFlow(false)
    val mediaActive: StateFlow<Boolean> = _mediaActive.asStateFlow()

    private val _mediaStatus = MutableStateFlow(MediaStatus.OFF)
    val mediaStatus: StateFlow<MediaStatus> = _mediaStatus.asStateFlow()

    private val _talking = MutableStateFlow(false)
    val talking: StateFlow<Boolean> = _talking.asStateFlow()

    /** Воспроизводится ли звук наблюдателя (false — клиент выключил звук). */
    private val _soundEnabled = MutableStateFlow(true)
    val soundEnabled: StateFlow<Boolean> = _soundEnabled.asStateFlow()

    private val _mediaError = MutableStateFlow<String?>(null)
    val mediaError: StateFlow<String?> = _mediaError.asStateFlow()

    private val _volumeLevel = MutableStateFlow(0)
    val volumeLevel: StateFlow<Int> = _volumeLevel.asStateFlow()

    private val _savedConnection = MutableStateFlow<ConnectionInfo?>(null)
    val savedConnection: StateFlow<ConnectionInfo?> = _savedConnection.asStateFlow()

    private val _cameras = MutableStateFlow<List<CameraOption>>(emptyList())
    val cameras: StateFlow<List<CameraOption>> = _cameras.asStateFlow()

    private val _selectedCameraId = MutableStateFlow("")
    val selectedCameraId: StateFlow<String> = _selectedCameraId.asStateFlow()

    private val _cameraError = MutableStateFlow<String?>(null)
    val cameraError: StateFlow<String?> = _cameraError.asStateFlow()

    /** Реальные пропорции входящего видео (ширина/высота). null — ещё неизвестно. */
    private val _videoAspect = MutableStateFlow<Float?>(null)
    val videoAspect: StateFlow<Float?> = _videoAspect.asStateFlow()

    val alertsEnabled: StateFlow<Boolean> = settings.alertsEnabled.stateIn(
        viewModelScope, SharingStarted.Eagerly, true
    )
    val alertSound: StateFlow<Boolean> = settings.alertSound.stateIn(
        viewModelScope, SharingStarted.Eagerly, true
    )
    val alertVibrate: StateFlow<Boolean> = settings.alertVibrate.stateIn(
        viewModelScope, SharingStarted.Eagerly, true
    )
    val videoQuality: StateFlow<VideoQuality> = settings.videoQuality.stateIn(
        viewModelScope, SharingStarted.Eagerly, SettingsRepository.DEFAULT_VIDEO_QUALITY
    )

    /** Режим «только звук» (ночной дозор): видео не запрашивается, камера наблюдателя выключена. */
    private val _audioOnly = MutableStateFlow(false)
    val audioOnly: StateFlow<Boolean> = _audioOnly.asStateFlow()

    private var mediaSession: ClientMediaSession? = null
    private var renderer: SurfaceViewRenderer? = null
    private val mediaAutoRestart = MediaAutoRestart()

    init {
        viewModelScope.launch {
            settings.savedConnection.collect { _savedConnection.value = it }
        }

        viewModelScope.launch {
            settings.audioOnly.collect { _audioOnly.value = it }
        }

        viewModelScope.launch {
            manager.messages.collect { env ->
                when (env.type) {
                    MsgType.ALERT -> {
                        if (!alertsEnabled.value) return@collect
                        if (env.payload["kind"] == AlertKind.MOTION) {
                            _alertText.value = "Движение в кадре"
                            runCatching {
                                notifier.notifyMotionAlert(alertSound.value, alertVibrate.value)
                            }
                        } else {
                            val level = env.payload["level"]?.toIntOrNull() ?: 0
                            _alertText.value = "Громкий звук у наблюдателя: $level%"
                            runCatching {
                                notifier.notifyVolumeAlert(level, alertSound.value, alertVibrate.value)
                            }
                        }
                    }
                    MsgType.CAMERAS -> {
                        _cameras.value = CameraCatalog.decodePayload(env.payload)
                        env.payload["selected"]?.takeIf { it.isNotBlank() }?.let {
                            _selectedCameraId.value = it
                        }
                        _cameraError.value = null
                    }
                    MsgType.CAMERA_STATE -> {
                        if (env.payload["ok"].toBoolean()) {
                            env.payload["id"]?.takeIf { it.isNotBlank() }?.let {
                                _selectedCameraId.value = it
                            }
                            _cameraError.value = null
                        } else {
                            _cameraError.value = env.payload["error"]?.takeIf { it.isNotBlank() }
                                ?: "Не удалось переключить камеру"
                        }
                    }
                    MsgType.LEVEL -> {
                        _volumeLevel.value = env.payload["level"]?.toIntOrNull()?.coerceIn(0, 100) ?: 0
                    }
                    MsgType.BATTERY -> {
                        _batteryPercent.value = env.payload["percent"]?.toIntOrNull()
                        _batteryCharging.value = env.payload["charging"].toBoolean()
                    }
                    MsgType.ANSWER -> {
                        val sdp = env.payload["sdp"] ?: return@collect
                        mediaSession?.handleAnswer(sdp)
                    }
                    MsgType.ICE -> {
                        val candidate = env.payload["candidate"] ?: return@collect
                        mediaSession?.handleIce(
                            sdpMid = env.payload["sdpMid"].orEmpty(),
                            sdpMLineIndex = env.payload["sdpMLineIndex"]?.toIntOrNull() ?: 0,
                            candidate = candidate
                        )
                    }
                    MsgType.TORCH_STATE -> {
                        val ok = env.payload["ok"].toBoolean()
                        if (ok) {
                            _torchOn.value = env.payload["on"].toBoolean()
                            _torchError.value = null
                        } else {
                            _torchError.value = env.payload["error"]
                                ?.takeIf { it.isNotBlank() }
                                ?: "Не удалось переключить фонарик"
                        }
                    }
                    MsgType.VIDEO_QUALITY_STATE -> {
                        VideoQuality.fromKey(env.payload["quality"])?.let { quality ->
                            viewModelScope.launch { settings.setVideoQuality(quality) }
                        }
                    }
                }
            }
        }

        viewModelScope.launch {
            manager.state.collect { st ->
                val shouldResumeMedia = mediaAutoRestart.onState(st is ClientState.Connected)
                if (st is ClientState.Connected) {
                    if (shouldResumeMedia) startMediaInternal()
                    // Сообщаем наблюдателю текущее качество видео при каждом подключении.
                    manager.send(
                        MsgType.SET_VIDEO_QUALITY,
                        mapOf("quality" to videoQuality.value.key)
                    )
                } else {
                    closeMediaSession()
                    _batteryPercent.value = null
                    _batteryCharging.value = false
                    _torchOn.value = null
                    _volumeLevel.value = 0
                }
            }
        }
    }

    fun connect(info: ConnectionInfo) {
        // Запоминаем подключение: по нему можно подключаться снова без сканирования QR.
        viewModelScope.launch { settings.saveConnection(info) }
        mediaAutoRestart.newConnection()
        closeMediaSession()
        _alertText.value = null
        _torchError.value = null
        _mediaError.value = null
        _batteryPercent.value = null
        _cameras.value = emptyList()
        _selectedCameraId.value = ""
        _cameraError.value = null
        manager.connect(info)
    }

    fun disconnect() {
        stopMedia()
        manager.disconnect()
    }

    fun startMedia() {
        if (state.value !is ClientState.Connected) return
        mediaAutoRestart.userStart()
        startMediaInternal()
    }

    fun stopMedia() {
        mediaAutoRestart.userStop()
        closeMediaSession()
    }

    private fun startMediaInternal() {
        if (state.value !is ClientState.Connected) return
        if (mediaSession != null) return
        _mediaError.value = null
        _mediaStatus.value = MediaStatus.CONNECTING
        val audioOnlyMode = audioOnly.value
        var session: ClientMediaSession? = null
        val newSession = ClientMediaSession(
            context = getApplication(),
            scope = mediaScope,
            onSignal = { type, payload ->
                val current = session
                if (current != null && mediaSession === current) manager.send(type, payload)
            },
            onIceState = { state ->
                val current = session
                if (current != null && mediaSession === current) {
                    _mediaStatus.value = when (state) {
                        PeerConnection.IceConnectionState.CONNECTED,
                        PeerConnection.IceConnectionState.COMPLETED -> MediaStatus.CONNECTED
                        PeerConnection.IceConnectionState.FAILED -> MediaStatus.FAILED
                        PeerConnection.IceConnectionState.CLOSED -> MediaStatus.OFF
                        else -> MediaStatus.CONNECTING
                    }
                }
            },
            onError = { message ->
                val current = session
                if (current != null && mediaSession === current) _mediaError.value = message
            },
            onVideoSize = { width, height ->
                val current = session
                if (current != null && mediaSession === current && width > 0 && height > 0) {
                    _videoAspect.value = width.toFloat() / height.toFloat()
                }
            },
            onLog = { Log.d(TAG, it) },
            audioOnly = audioOnlyMode,
            // В режиме «только звук» рендерера нет — EGL-контекст сессии не нужен.
            eglContext = if (audioOnlyMode) null else eglBase.eglBaseContext
        )
        session = newSession
        mediaSession = newSession
        newSession.setSoundEnabled(_soundEnabled.value)
        _mediaActive.value = true
        if (!audioOnlyMode) renderer?.let { newSession.attachRenderer(it) }
        newSession.start()
        // Держим процесс живым в фоне, чтобы звук, видео и тревоги работали при выключенном экране.
        ClientForegroundService.start(getApplication())
    }

    private fun closeMediaSession(sendStop: Boolean = true) {
        ClientForegroundService.stop(getApplication())
        val session = mediaSession ?: return
        mediaSession = null
        _mediaActive.value = false
        _mediaStatus.value = MediaStatus.OFF
        _mediaError.value = null
        _talking.value = false
        runCatching { session.close() }
        if (sendStop && state.value is ClientState.Connected) {
            manager.send(MsgType.MEDIA_STOP)
        }
    }

    fun setTalk(enabled: Boolean) {
        _talking.value = enabled
        mediaSession?.setTalkEnabled(enabled)
    }

    fun setSoundEnabled(enabled: Boolean) {
        _soundEnabled.value = enabled
        mediaSession?.setSoundEnabled(enabled)
    }

    fun toggleTorch() {
        val target = !(_torchOn.value ?: false)
        _torchError.value = null
        manager.send(MsgType.TORCH, mapOf("on" to target.toString()))
    }

    fun onRendererReady(view: SurfaceViewRenderer) {
        renderer = view
        mediaSession?.attachRenderer(view)
    }

    fun onRendererReleased(view: SurfaceViewRenderer) {
        // Старый renderer мог быть уже заменён новым (например, при переходе в полноэкранный режим).
        if (renderer === view) {
            renderer = null
            mediaSession?.attachRenderer(null)
        }
    }

    fun setVideoQuality(quality: VideoQuality) {
        viewModelScope.launch {
            settings.setVideoQuality(quality)
            if (state.value is ClientState.Connected) {
                manager.send(MsgType.SET_VIDEO_QUALITY, mapOf("quality" to quality.key))
            }
        }
    }

    /**
     * Переключает режим «только звук». Если медиа-сессия уже идёт, она перезапускается
     * с новым OFFER: наблюдатель открывает или освобождает камеру.
     */
    fun setAudioOnly(enabled: Boolean) {
        viewModelScope.launch {
            _audioOnly.value = enabled
            settings.setAudioOnly(enabled)
            if (_mediaActive.value) {
                // MEDIA_STOP не отправляем: новый OFFER сам закрывает старую сессию на наблюдателе,
                // и порядок «стоп → offer» не зависит от планировщика корутин отправки.
                closeMediaSession(sendStop = false)
                startMediaInternal()
            }
        }
    }

    fun setCamera(id: String) {
        _cameraError.value = null
        manager.send(MsgType.SET_CAMERA, mapOf("id" to id))
    }

    fun setAlertsEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.setAlertsEnabled(enabled) }
        if (!enabled) clearAlert()
    }

    fun setAlertSound(enabled: Boolean) {
        viewModelScope.launch { settings.setAlertSound(enabled) }
    }

    fun setAlertVibrate(enabled: Boolean) {
        viewModelScope.launch { settings.setAlertVibrate(enabled) }
    }

    fun clearAlert() {
        _alertText.value = null
        runCatching { notifier.cancel() }
    }

    fun clearTorchError() {
        _torchError.value = null
    }

    override fun onCleared() {
        stopMedia()
        manager.disconnect()
        mediaScope.cancel()
        runCatching { eglBase.release() }
        super.onCleared()
    }

    companion object {
        private const val TAG = "RadioNanny/Client"
    }
}
