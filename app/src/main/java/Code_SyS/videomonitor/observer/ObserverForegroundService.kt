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
import Code_SyS.videomonitor.R
import Code_SyS.videomonitor.RadioNannyApp
import Code_SyS.videomonitor.media.ObserverMediaSession
import Code_SyS.videomonitor.network.NetworkUtils
import Code_SyS.videomonitor.network.ServerEvent
import Code_SyS.videomonitor.network.SignalingServer
import Code_SyS.videomonitor.protocol.ConnectionInfo
import Code_SyS.videomonitor.protocol.MsgType
import Code_SyS.videomonitor.session.VolumeAnalyzer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ObserverForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var server: SignalingServer? = null
    private var mediaSession: ObserverMediaSession? = null
    private val torchController by lazy { TorchController(applicationContext) }
    private val volumeAnalyzer = VolumeAnalyzer(windowSize = 5, cooldownMs = 10_000)
    @Volatile
    private var thresholdPercent: Int = 15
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
            val activeServer = srv ?: error("Сервер не запущен")
            settings.setObserverPort(port)
            val ip = NetworkUtils.localWifiIpv4()
                ?: error("Нет подключения к Wi-Fi. Подключите телефон к локальной сети.")
            val info = ConnectionInfo(ip, port, token)
            ObserverSessionManager.onSessionStarted(info)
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
                val srv = SignalingServer(
                    expectedToken = token,
                    deviceName = deviceName,
                    bindPort = preferredPort
                )
                onCreated(srv)
                val started = runCatching { srv.start() }.isSuccess
                if (started) return preferredPort
                srv.stop()
                if (attempt < 6) delay(250)
            }
        }
        val fallback = SignalingServer(
            expectedToken = token,
            deviceName = deviceName,
            bindPort = 0
        )
        onCreated(fallback)
        return fallback.start()
    }

    private suspend fun collectEvents(srv: SignalingServer) {
        srv.events.collect { event ->
            when (event) {
                is ServerEvent.ClientConnected -> {
                    Log.i(TAG, "Client connected: ${event.remote}")
                    ObserverSessionManager.onClientConnected(event.remote)
                    updateNotification("Клиент подключён: ${event.remote}")
                    sendBattery(srv)
                }
                ServerEvent.ClientDisconnected -> {
                    Log.i(TAG, "Client disconnected")
                    ObserverSessionManager.onClientDisconnected()
                    updateNotification("Ожидание клиента")
                    mediaSession?.close()
                    mediaSession = null
                    volumeAnalyzer.reset()
                    runCatching { torchController.setTorch(false) }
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
                    mediaSession?.close()
                    lateinit var session: ObserverMediaSession
                    session = ObserverMediaSession(
                        context = applicationContext,
                        scope = scope,
                        onSignal = { type, payload ->
                            if (mediaSession === session) scope.launch { srv.send(type, payload) }
                        },
                        onAudioLevel = { level -> handleAudioLevel(srv, level) },
                        onLog = { Log.d(TAG, it) }
                    )
                    mediaSession = session
                    session.startWithOffer(sdp)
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
                }
                MsgType.TORCH -> {
                    val on = env.payload["on"].toBoolean()
                    // Пока идёт видео, камера занята захватом — фонарик переключаем в её сеансе.
                    val viaCamera = mediaSession?.setTorch(on) == true
                    val result = if (viaCamera) {
                        Result.success(Unit)
                    } else {
                        torchController.setTorch(on)
                    }
                    Log.i(TAG, "Torch on=$on viaCamera=$viaCamera ok=${result.isSuccess} err=${result.exceptionOrNull()?.message}")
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
            if (shouldAlert) {
                Log.i(TAG, "Volume alert: $level")
                srv.send(MsgType.ALERT, mapOf("level" to percent.toString()))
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
        runCatching { mediaSession?.close() }
        mediaSession = null
        runCatching { server?.stop() }
        server = null
        runCatching { torchController.setTorch(false) }
        ObserverSessionManager.onSessionStopped()
        scope.cancel()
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
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_radio)
            .setContentTitle("Радио няня — активна")
            .setContentText(state)
            .setOngoing(true)
            .setSilent(true)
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
    }
}
