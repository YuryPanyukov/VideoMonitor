package Code_SyS.videomonitor.observer

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import Code_SyS.videomonitor.MainActivity
import Code_SyS.videomonitor.R
import Code_SyS.videomonitor.RadioNannyApp
import Code_SyS.videomonitor.data.VideoQuality
import Code_SyS.videomonitor.media.CameraCatalog
import Code_SyS.videomonitor.media.CameraOption
import Code_SyS.videomonitor.media.ClipStorage
import Code_SyS.videomonitor.media.ObserverCameraCapturer
import Code_SyS.videomonitor.media.ObserverMediaSession
import Code_SyS.videomonitor.network.NetworkUtils
import Code_SyS.videomonitor.network.NsdRegistrar
import Code_SyS.videomonitor.network.ServerEvent
import Code_SyS.videomonitor.network.SignalingServer
import Code_SyS.videomonitor.protocol.AlertKind
import Code_SyS.videomonitor.protocol.ConnectionInfo
import Code_SyS.videomonitor.protocol.MsgType
import Code_SyS.videomonitor.protocol.SessionMode
import Code_SyS.videomonitor.session.VolumeAnalyzer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.SurfaceTextureHelper
import java.io.File

class ObserverForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: SignalingServer? = null
    @Volatile
    private var mediaSession: ObserverMediaSession? = null
    private val torchController by lazy { TorchController(applicationContext) }
    private val nsdRegistrar by lazy { NsdRegistrar(applicationContext) }
    private val volumeAnalyzer = VolumeAnalyzer(windowSize = 5, cooldownMs = 10_000)
    @Volatile
    private var thresholdPercent: Int = 15
    @Volatile
    private var videoQuality: VideoQuality = VideoQuality.MEDIUM
    @Volatile
    private var motionDetection: Boolean = true
    @Volatile
    private var eventRecording: Boolean = true
    @Volatile
    private var alertsEnabled: Boolean = true
    @Volatile
    private var selectedCameraId: String = ""
    private var cameras: List<CameraOption> = emptyList()
    @Volatile
    private var previewCapturer: ObserverCameraCapturer? = null
    private var previewHelper: SurfaceTextureHelper? = null
    @Volatile
    private var started = false

    override fun onCreate() {
        super.onCreate()
        createChannel()
        scope.launch {
            (application as RadioNannyApp).settings.thresholdPercent.collect {
                thresholdPercent = it
            }
        }
        scope.launch {
            (application as RadioNannyApp).settings.videoQuality.collect {
                videoQuality = it
                mediaSession?.applyVideoQuality(it)
                server?.let { srv -> scope.launch { sendVideoQualityState(srv) } }
            }
        }
        scope.launch {
            (application as RadioNannyApp).settings.motionDetection.collect {
                motionDetection = it
            }
        }
        scope.launch {
            (application as RadioNannyApp).settings.eventRecording.collect {
                eventRecording = it
            }
        }
        scope.launch {
            (application as RadioNannyApp).settings.alertsEnabled.collect {
                alertsEnabled = it
            }
        }
        scope.launch {
            (application as RadioNannyApp).settings.observerCameraId.collect { id ->
                selectedCameraId = id
                applyCameraSelection(id)
                LocalPreview.selectedCameraId.value = id
                server?.let { srv -> scope.launch { sendCameraState(srv, id) } }
            }
        }
        scope.launch {
            LocalPreview.visible.collect { syncPreview() }
        }
        scope.launch {
            LocalPreview.torchOn.collect { on ->
                val capturer = previewCapturer
                if (capturer != null) {
                    capturer.setTorch(on)
                } else if (LocalPreview.visible.value) {
                    runCatching { torchController.setTorch(on) }
                }
            }
        }
        scope.launch {
            CameraControls.zoom.collect { activeCameraCapturer()?.setZoom(it) }
        }
        scope.launch {
            CameraControls.exposure.collect { activeCameraCapturer()?.setExposureCompensation(it) }
        }
        scope.launch {
            CameraControls.focusRequests.collect { (x, y) -> activeCameraCapturer()?.focusAt(x, y) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ObserverSessionManager.onError("Нет разрешения на микрофон")
            stopSelf()
            return START_NOT_STICKY
        }

        val types = serviceType()
        try {
            startForeground(NOTIFICATION_ID, buildNotification("Запуск…"), types)
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground failed", t)
            ObserverSessionManager.onError("Не удалось запустить фоновый сервис: ${t.message}")
            stopSelf()
            return START_NOT_STICKY
        }

        if (!started) {
            started = true
            scope.launch { runSession() }
        }
        return START_STICKY
    }

    private fun serviceType(): Int {
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        return types
    }

    private suspend fun runSession() {
        val settings = (application as RadioNannyApp).settings
        val token = settings.getOrCreateObserverToken()
        val deviceName = listOf(Build.MANUFACTURER, Build.MODEL)
            .filterNotNull().joinToString(" ").trim().ifBlank { "Android" }
        var srv: SignalingServer? = null
        try {
            val port = startStableServer(settings.getObserverPort(), token, deviceName) { started ->
                srv = started
                server = started
            }
            val activeServer = srv
            if (activeServer == null) {
                Log.e(TAG, "Server not started")
                ObserverSessionManager.onError("Сервер не запущен")
                updateNotification("Ошибка: сервер не запущен")
                server = null
                stopSelf()
                return
            }
            settings.setObserverPort(port)
            val ip = NetworkUtils.localWifiIpv4()
            if (ip == null) {
                Log.e(TAG, "No Wi-Fi connection")
                ObserverSessionManager.onError("Нет подключения к Wi-Fi. Подключите телефон к локальной сети.")
                updateNotification("Ошибка: нет подключения к Wi-Fi")
                activeServer.stop()
                server = null
                stopSelf()
                return
            }
            val info = ConnectionInfo(ip, port, token)

            val cams = CameraCatalog.list(this)
            cameras = cams
            LocalPreview.cameras.value = cams
            val stored = settings.observerCameraId.first()
            val initialCamera = cams.firstOrNull { it.id == stored }?.id
                ?: cams.firstOrNull()?.id.orEmpty()
            LocalPreview.selectedCameraId.value = initialCamera
            if (initialCamera != stored) {
                settings.setObserverCameraId(initialCamera)
            }

            ObserverSessionManager.onSessionStarted(info)
            nsdRegistrar.register(port, token)
            updateNotification("Ожидание клиента")
            Log.i(TAG, "Session started: $ip:$port")

            scope.launch { collectEvents(activeServer) }
            scope.launch { collectMessages(activeServer) }
            scope.launch { batteryLoop(activeServer) }
        } catch (t: Throwable) {
            Log.e(TAG, "Session start failed", t)
            ObserverSessionManager.onError(t.message ?: "Ошибка запуска наблюдения")
            updateNotification("Ошибка: ${t.message ?: "неизвестно"}")
            srv?.stop()
            server = null
            stopSelf()
        }
    }

    /**
     * Пытается занять сохранённый порт (чтобы старый QR-код продолжал работать),
     * и только при неудаче берёт случайный свободный порт.
     */
    private suspend fun startStableServer(
        preferredPort: Int,
        token: String,
        deviceName: String,
        onCreated: (SignalingServer) -> Unit
    ): Int {
        if (preferredPort > 0) {
            repeat(7) { attempt ->
                val srv = createSignalingServer(token, deviceName, preferredPort)
                onCreated(srv)
                val started = runCatching { srv.start() }.isSuccess
                if (started) return preferredPort
                srv.stop()
                if (attempt < 6) delay(250)
            }
        }
        val fallback = createSignalingServer(token, deviceName, 0)
        onCreated(fallback)
        return fallback.start()
    }

    private fun createSignalingServer(token: String, deviceName: String, bindPort: Int) =
        SignalingServer(
            expectedToken = token,
            deviceName = deviceName,
            bindPort = bindPort,
            approveClient = { remote, clientKey -> isClientApproved(remote, clientKey) }
        )

    /**
     * Возвращает true без вопроса, если этот клиент уже подтверждался ранее
     * (его постоянный client_id сохранён в DataStore). Новый клиент спрашивает разрешение
     * и после «Принять» запоминается навсегда до сброса токена наблюдателя.
     */
    private suspend fun isClientApproved(remote: String, clientKey: String): Boolean {
        val settings = (application as RadioNannyApp).settings
        val remembered = runCatching { settings.isClientApproved(clientKey) }.getOrDefault(false)
        if (remembered) {
            Log.i(TAG, "Client auto-approved: key=$clientKey remote=$remote")
            return true
        }
        val approved = ObserverSessionManager.requestClientApproval(remote)
        if (approved) {
            runCatching { settings.approveClient(clientKey) }
                .onFailure { Log.w(TAG, "Failed to remember approved client", it) }
            Log.i(TAG, "Client approved and remembered: key=$clientKey remote=$remote")
        }
        return approved
    }

    private suspend fun collectEvents(srv: SignalingServer) {
        srv.events.collect { event ->
            when (event) {
                is ServerEvent.ClientConnected -> {
                    Log.i(TAG, "Client connected: ${event.remote}")
                    ObserverSessionManager.onClientConnected(event.remote)
                    updateNotification("Клиент подключён: ${event.remote}")
                    sendBattery(srv)
                    sendCameraList(srv)
                    sendVideoQualityState(srv)
                }
                ServerEvent.ClientDisconnected -> {
                    Log.i(TAG, "Client disconnected")
                    ObserverSessionManager.onClientDisconnected()
                    updateNotification("Ожидание клиента")
                    mediaSession?.close()
                    mediaSession = null
                    volumeAnalyzer.reset()
                    runCatching { torchController.setTorch(false) }
                    syncPreview()
                }
                is ServerEvent.MessageReceived -> {
                    Log.d(TAG, "WS message: ${event.type}")
                }
            }
        }
    }

    private suspend fun collectMessages(srv: SignalingServer) {
        srv.messages.collect { env ->
            when (env.type) {
                MsgType.OFFER -> {
                    val sdp = env.payload["sdp"] ?: return@collect
                    val audioOnly = SessionMode.fromKey(env.payload["mode"]).audioOnly
                    mediaSession?.close()
                    // В режиме «только звук» камеру занимает не сеанс, а предпросмотр — не трогаем его.
                    if (!audioOnly) stopPreviewCapturer()
                    var session: ObserverMediaSession? = null
                    val newSession = ObserverMediaSession(
                        context = applicationContext,
                        scope = scope,
                        onSignal = { type, payload ->
                            val current = session
                            if (current != null && mediaSession === current) {
                                scope.launch { srv.send(type, payload) }
                            }
                        },
                        onAudioLevel = { level -> handleAudioLevel(srv, level) },
                        onLog = { Log.d(TAG, it) },
                        motionDetectionEnabled = { motionDetection && !audioOnly },
                        onMotion = { handleMotion(srv) },
                        previewSinkProvider = { LocalPreview.sink },
                        previewEglContext = if (audioOnly) null
                        else LocalPreview.sharedEglBase().eglBaseContext,
                        preferredCameraId = { selectedCameraId },
                        onCameraReady = { capturer -> bindCameraControls(capturer) },
                        audioOnly = audioOnly
                    )
                    session = newSession
                    mediaSession = newSession
                    newSession.applyVideoQuality(videoQuality)
                    newSession.startWithOffer(sdp)
                    bindCameraControls(newSession.camera)
                    if (audioOnly) {
                        // Камера свободна — восстанавливаем локальный предпросмотр, если он был включён.
                        syncPreview()
                        updateNotification("Клиент слушает: только звук")
                    }
                    scope.launch {
                        sendCameraList(srv)
                        sendCameraState(srv, selectedCameraId)
                    }
                }
                MsgType.ICE -> {
                    val session = mediaSession ?: return@collect
                    val candidate = env.payload["candidate"] ?: return@collect
                    session.handleIce(
                        sdpMid = env.payload["sdpMid"].orEmpty(),
                        sdpMLineIndex = env.payload["sdpMLineIndex"]?.toIntOrNull() ?: 0,
                        candidate = candidate
                    )
                }
                MsgType.MEDIA_STOP -> {
                    mediaSession?.close()
                    mediaSession = null
                    syncPreview()
                }
                MsgType.SET_VIDEO_QUALITY -> {
                    val quality = VideoQuality.fromKey(env.payload["quality"]) ?: return@collect
                    videoQuality = quality
                    mediaSession?.applyVideoQuality(quality)
                    scope.launch {
                        (application as RadioNannyApp).settings.setVideoQuality(quality)
                        sendVideoQualityState(srv)
                    }
                }
                MsgType.SET_CAMERA -> {
                    val id = env.payload["id"].orEmpty()
                    if (cameras.none { it.id == id }) {
                        scope.launch {
                            srv.send(
                                MsgType.CAMERA_STATE,
                                mapOf("ok" to "false", "error" to "Камера не найдена")
                            )
                        }
                    } else {
                        scope.launch {
                            (application as RadioNannyApp).settings.setObserverCameraId(id)
                        }
                    }
                }
                MsgType.TORCH -> {
                    val on = env.payload["on"].toBoolean()
                    // Пока идёт видео, камера занята захватом — фонарик переключаем в её сеансе.
                    val viaCamera = mediaSession?.setTorch(on) == true
                    val preview = previewCapturer
                    val viaPreview = !viaCamera && preview != null && preview.setTorch(on)
                    if (viaPreview) LocalPreview.torchOn.value = on
                    val result = if (viaCamera || viaPreview) {
                        Result.success(Unit)
                    } else {
                        torchController.setTorch(on)
                    }
                    Log.i(TAG, "Torch on=$on viaCamera=$viaCamera viaPreview=$viaPreview " +
                        "ok=${result.isSuccess} err=${result.exceptionOrNull()?.message}")
                    srv.send(
                        MsgType.TORCH_STATE,
                        mapOf(
                            "on" to on.toString(),
                            "ok" to result.isSuccess.toString(),
                            "error" to (result.exceptionOrNull()?.message ?: "")
                        )
                    )
                }
                else -> Unit
            }
        }
    }

    private fun handleAudioLevel(srv: SignalingServer, level: Double) {
        if (!srv.connected.value) return
        val threshold = thresholdPercent / 100.0
        val shouldAlert = volumeAnalyzer.sample(level, threshold, SystemClock.elapsedRealtime())
        val percent = (level * 100).toInt().coerceIn(0, 100)
        scope.launch {
            srv.send(MsgType.LEVEL, mapOf("level" to percent.toString()))
            if (shouldAlert && alertsEnabled) {
                Log.i(TAG, "Volume alert: $level")
                srv.send(
                    MsgType.ALERT,
                    mapOf("kind" to AlertKind.VOLUME, "level" to percent.toString())
                )
                recordEventClip("volume")
            }
        }
    }

    private fun handleMotion(srv: SignalingServer) {
        if (!alertsEnabled) return
        Log.i(TAG, "Motion alert")
        scope.launch {
            if (srv.connected.value) {
                srv.send(MsgType.ALERT, mapOf("kind" to AlertKind.MOTION))
            }
            recordEventClip("motion")
        }
    }

    private suspend fun sendCameraList(srv: SignalingServer) {
        if (!srv.connected.value) return
        if (cameras.isEmpty()) {
            cameras = CameraCatalog.list(this)
            LocalPreview.cameras.value = cameras
        }
        srv.send(
            MsgType.CAMERAS,
            CameraCatalog.encodePayload(cameras, selectedCameraId)
        )
    }

    private suspend fun sendCameraState(srv: SignalingServer, id: String) {
        if (!srv.connected.value) return
        srv.send(MsgType.CAMERA_STATE, mapOf("ok" to "true", "id" to id))
    }

    private suspend fun sendVideoQualityState(srv: SignalingServer) {
        if (!srv.connected.value) return
        srv.send(MsgType.VIDEO_QUALITY_STATE, mapOf("quality" to videoQuality.key))
    }

    private fun applyCameraSelection(id: String) {
        // У разных модулей разные диапазоны зума/экспозиции — сбрасываем перед переключением.
        CameraControls.resetForCameraChange()
        mediaSession?.switchCamera(id)
        previewCapturer?.switchCamera(id)
        bindCameraControls(activeCameraCapturer())
    }

    private fun activeCameraCapturer(): ObserverCameraCapturer? =
        mediaSession?.camera ?: previewCapturer

    private fun bindCameraControls(capturer: ObserverCameraCapturer?) {
        capturer ?: return
        CameraControls.updateLimits(capturer.maxZoom, capturer.exposureRange)
        capturer.setZoom(CameraControls.zoom.value)
        capturer.setExposureCompensation(CameraControls.exposure.value)
    }

    /** Локальный предпросмотр камеры на телефоне-наблюдателе. */
    private fun syncPreview() {
        val want = LocalPreview.visible.value
        // Камеру занимает только сессия с видео: в режиме «только звук» предпросмотр работает.
        val cameraBusy = mediaSession?.usesCamera == true
        if (want && !cameraBusy) {
            startPreviewCapturer()
        } else {
            stopPreviewCapturer()
        }
    }

    private fun startPreviewCapturer() {
        if (previewCapturer != null || mediaSession?.usesCamera == true) return
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        runCatching {
            // Тот же корневой EGL-контекст, что и у рендерера предпросмотра:
            // иначе SurfaceViewRenderer не видит OES-текстуру кадров камеры.
            val egl = LocalPreview.sharedEglBase()
            val helper = SurfaceTextureHelper.create("ObserverPreview", egl.eglBaseContext)
            val capturer = ObserverCameraCapturer(
                context = applicationContext,
                eglContext = egl.eglBaseContext,
                onLog = { Log.d(TAG, "Preview: $it") },
                previewSinkProvider = { LocalPreview.sink },
                initialCameraId = selectedCameraId,
                onCameraReady = { started -> bindCameraControls(started) }
            )
            capturer.initialize(helper, applicationContext, null)
            capturer.startCapture(640, 480, 15)
            previewHelper = helper
            previewCapturer = capturer
        }.onFailure {
            Log.e(TAG, "Preview start failed", it)
            stopPreviewCapturer()
        }
    }

    private fun stopPreviewCapturer() {
        LocalPreview.torchOn.value = false
        previewCapturer?.let {
            runCatching { it.setTorch(false) }
            runCatching { it.stopCapture() }
            runCatching { it.dispose() }
        }
        previewCapturer = null
        runCatching { previewHelper?.dispose() }
        previewHelper = null
        bindCameraControls(activeCameraCapturer())
    }

    /** Короткий клип по событию. После записи сохраняется в галерею «RadioNanny». */
    private fun recordEventClip(reason: String) {
        if (!eventRecording) return
        val session = mediaSession ?: return
        val file = File(cacheDir, "event_${reason}_${System.currentTimeMillis()}.mp4")
        session.recordEventClip(file, CLIP_DURATION_MS) { saved ->
            scope.launch(Dispatchers.IO) {
                val ok = saved && file.length() > 0 &&
                    ClipStorage.saveToGallery(applicationContext, file, "Радио няня — $reason")
                Log.i(TAG, "Event clip ($reason) saved=$ok")
                runCatching { file.delete() }
            }
        }
    }

    private suspend fun batteryLoop(srv: SignalingServer) {
        while (scope.isActive) {
            if (srv.connected.value) sendBattery(srv)
            delay(30_000)
        }
    }

    private suspend fun sendBattery(srv: SignalingServer) {
        val reading = BatteryReporter.read(applicationContext) ?: return
        srv.send(
            MsgType.BATTERY,
            mapOf(
                "percent" to reading.percent.toString(),
                "charging" to reading.charging.toString()
            )
        )
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Наблюдение продолжается после свайпа приложения из Recents.
        Log.i(TAG, "Task removed, service keeps running")
    }

    override fun onDestroy() {
        started = false
        ObserverSessionManager.onSessionStopped()
        val session = mediaSession
        mediaSession = null
        val preview = previewCapturer
        previewCapturer = null
        val helper = previewHelper
        previewHelper = null
        val srv = server
        server = null
        LocalPreview.torchOn.value = false
        scope.cancel()
        // Остановка камеры/MediaRecorder может ждать до 2 с — уводим её с главного потока.
        cleanupScope.launch {
            runCatching { session?.close() }
            runCatching { preview?.setTorch(false) }
            runCatching { preview?.stopCapture() }
            runCatching { preview?.dispose() }
            runCatching { helper?.dispose() }
            runCatching { srv?.stop() }
            runCatching { nsdRegistrar.unregister() }
            runCatching { torchController.setTorch(false) }
            cleanupScope.cancel()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Радио няня — наблюдение",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setShowBadge(false)
            description = "Постоянное уведомление о работе режима наблюдателя"
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(state: String): Notification {
        val stopIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, ObserverForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val openIntent = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_radio)
            .setContentTitle("Радио няня — активна")
            .setContentText(state)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .addAction(0, "Остановить", stopIntent)
            .build()
    }

    private fun updateNotification(state: String) {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildNotification(state))
    }

    companion object {
        const val TAG = "RadioNanny/Observer"
        const val ACTION_START = "Code_SyS.videomonitor.action.START_OBSERVER"
        const val ACTION_STOP = "Code_SyS.videomonitor.action.STOP_OBSERVER"
        const val NOTIFICATION_ID = 1001
        const val CHANNEL_ID = "observer_session"
        private const val CLIP_DURATION_MS = 10_000L
    }
}
