package Code_SyS.videomonitor.client

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.SurfaceHolder
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import Code_SyS.videomonitor.network.NsdDiscovery
import Code_SyS.videomonitor.protocol.QrCodec
import Code_SyS.videomonitor.ui.PermissionNotice
import Code_SyS.videomonitor.ui.SettingsScreen
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.delay
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoFrame

private fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

@Composable
fun ClientScreen(
    onChangeRole: () -> Unit,
    viewModel: ClientViewModel = viewModel()
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val battery by viewModel.batteryPercent.collectAsStateWithLifecycle()
    val charging by viewModel.batteryCharging.collectAsStateWithLifecycle()
    val torchOn by viewModel.torchOn.collectAsStateWithLifecycle()
    val torchError by viewModel.torchError.collectAsStateWithLifecycle()
    val alertText by viewModel.alertText.collectAsStateWithLifecycle()
    val alertsEnabled by viewModel.alertsEnabled.collectAsStateWithLifecycle()
    val alertSound by viewModel.alertSound.collectAsStateWithLifecycle()
    val alertVibrate by viewModel.alertVibrate.collectAsStateWithLifecycle()
    val cameras by viewModel.cameras.collectAsStateWithLifecycle()
    val selectedCameraId by viewModel.selectedCameraId.collectAsStateWithLifecycle()
    val cameraError by viewModel.cameraError.collectAsStateWithLifecycle()
    val mediaActive by viewModel.mediaActive.collectAsStateWithLifecycle()
    val mediaStatus by viewModel.mediaStatus.collectAsStateWithLifecycle()
    val talking by viewModel.talking.collectAsStateWithLifecycle()
    val soundEnabled by viewModel.soundEnabled.collectAsStateWithLifecycle()
    val mediaError by viewModel.mediaError.collectAsStateWithLifecycle()
    val volumeLevel by viewModel.volumeLevel.collectAsStateWithLifecycle()
    val savedConnection by viewModel.savedConnection.collectAsStateWithLifecycle()
    val audioOnly by viewModel.audioOnly.collectAsStateWithLifecycle()

    var message by remember { mutableStateOf<String?>(null) }
    var fullscreen by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    val discovery = remember { NsdDiscovery(context) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    DisposableEffect(Unit) {
        onDispose { discovery.stop() }
    }

    LaunchedEffect(searching) {
        if (searching) {
            delay(10_000)
            if (searching) {
                discovery.stop()
                searching = false
                message = "Камера не найдена в сети. Проверьте Wi-Fi и что наблюдение запущено."
            }
        }
    }

    fun startDiscovery() {
        message = null
        searching = true
        discovery.start(
            onFound = { info ->
                mainHandler.post {
                    searching = false
                    viewModel.connect(info)
                }
            },
            onError = { error ->
                mainHandler.post {
                    searching = false
                    message = error
                }
            }
        )
    }

    BackHandler(enabled = fullscreen) { fullscreen = false }

    LaunchedEffect(mediaActive, audioOnly) {
        if (!mediaActive || audioOnly) fullscreen = false
    }

    val view = LocalView.current
    DisposableEffect(fullscreen) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (fullscreen) {
            controller?.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (fullscreen) controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Пока идёт просмотр, не даём экрану погаснуть и прервать сессию.
    DisposableEffect(mediaActive) {
        val window = (view.context as? Activity)?.window
        if (mediaActive) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    val scanLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val contents = result.contents
        if (!contents.isNullOrBlank()) {
            val info = QrCodec.parse(contents)
            if (info == null) {
                message = "Не удалось распознать QR-код. Убедитесь, что это QR-код наблюдателя."
            } else {
                message = null
                viewModel.connect(info)
            }
        }
    }

    fun launchScanner() {
        val options = ScanOptions().apply {
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("Наведите камеру на QR-код наблюдателя")
            setBeepEnabled(false)
            setOrientationLocked(false)
        }
        runCatching { scanLauncher.launch(options) }
            .onFailure { message = "Не удалось открыть сканер: ${it.message}" }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) launchScanner() else message = "Для сканирования QR-кода нужен доступ к камере."
    }

    fun startScan() {
        if (hasPermission(context, Manifest.permission.CAMERA)) {
            launchScanner()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val audioOk = result[Manifest.permission.RECORD_AUDIO]
            ?: hasPermission(context, Manifest.permission.RECORD_AUDIO)
        val notifOk = if (Build.VERSION.SDK_INT >= 33) {
            result[Manifest.permission.POST_NOTIFICATIONS]
                ?: hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)
        } else true
        if (audioOk && notifOk) {
            message = null
            viewModel.startMedia()
        } else {
            message = "Для просмотра, прослушивания и голосовой связи нужны разрешения на микрофон и уведомления."
        }
    }

    fun startMediaWithPermissions() {
        val required = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = required.filter { !hasPermission(context, it) }
        if (missing.isEmpty()) {
            message = null
            viewModel.startMedia()
        } else {
            mediaPermissionLauncher.launch(missing.toTypedArray())
        }
    }

    val requiredPermissions = buildList {
        add(Manifest.permission.CAMERA)
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }

    LaunchedEffect(alertText) {
        if (alertText != null) {
            delay(8_000)
            viewModel.clearAlert()
        }
    }

    if (showSettings) {
        SettingsScreen(
            role = "client",
            onBack = { showSettings = false },
            onVideoQualityChange = { viewModel.setVideoQuality(it) },
            onAudioOnlyChange = { viewModel.setAudioOnly(it) }
        )
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
    Scaffold(modifier = Modifier.fillMaxSize()) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Режим клиента",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { showSettings = true }) { Text("Настройки") }
            }

            PermissionNotice(permissions = requiredPermissions, context = context)

            alertText?.let { text ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "⚠ $text",
                            modifier = Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontWeight = FontWeight.Bold
                        )
                        TextButton(onClick = { viewModel.clearAlert() }) { Text("Скрыть") }
                    }
                }
            }

            message?.let { text ->
                Text(text, color = MaterialTheme.colorScheme.error)
            }

            when (val current = state) {
                ClientState.Idle -> {
                    if (savedConnection != null) {
                        Text(
                            "Сохранённое подключение: ${savedConnection!!.host}:${savedConnection!!.port}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Button(
                            onClick = { viewModel.connect(savedConnection!!) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Подключиться к камере") }
                        Spacer(Modifier.height(4.dp))
                        OutlinedButton(
                            onClick = { startScan() },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Сканировать QR-код заново") }
                    } else {
                        Text(
                            "Отсканируйте QR-код, показанный на телефоне-наблюдателе. " +
                                "Оба устройства должны быть в одной Wi-Fi-сети.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Button(onClick = { startScan() }, modifier = Modifier.fillMaxWidth()) {
                            Text("Сканировать QR-код")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    if (searching) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator()
                            Text("  Поиск камеры в сети…")
                        }
                    } else {
                        OutlinedButton(
                            onClick = { startDiscovery() },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Найти камеру в Wi-Fi") }
                    }
                    Spacer(Modifier.height(8.dp))
                }

                is ClientState.Connecting -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(1.dp))
                        Text("  Подключение к ${current.info.host}:${current.info.port}…")
                    }
                }

                is ClientState.Reconnecting -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator()
                        Text(
                            "  Переподключение… попытка ${current.attempt}, " +
                                "следующая через ${current.nextDelaySec} с"
                        )
                    }
                    Text(
                        "Проверьте, что наблюдатель запущен и устройства в одной Wi-Fi-сети. " +
                            "Подключение восстановится автоматически.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { viewModel.disconnect() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Отключиться") }
                }

                is ClientState.Error -> {
                    Text(current.message, color = MaterialTheme.colorScheme.error)
                    current.info?.let { info ->
                        Button(
                            onClick = { viewModel.connect(info) },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Повторить подключение") }
                    }
                    OutlinedButton(
                        onClick = { startScan() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Сканировать QR-код заново") }
                }

                is ClientState.Connected -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                "Подключено",
                                color = Color(0xFF2E7D32),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text("Устройство: ${current.deviceName}")
                            Text("Адрес: ${current.info.host}:${current.info.port}")
                            Text("Версия протокола: ${current.serverVersion}")
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Батарея наблюдателя: ${battery?.let { "$it%" } ?: "—"}" +
                                    if (charging) " (заряжается)" else ""
                            )
                            if (battery != null) {
                                Spacer(Modifier.height(4.dp))
                                LinearProgressIndicator(
                                    progress = { (battery ?: 0) / 100f },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }

                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text(
                                if (audioOnly) "Звук (только звук)" else "Звук и видео",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                "WebRTC: " + when (mediaStatus) {
                                    MediaStatus.OFF -> "не запущено"
                                    MediaStatus.CONNECTING -> "подключение…"
                                    MediaStatus.CONNECTED -> "подключено"
                                    MediaStatus.FAILED -> "ошибка соединения"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (mediaStatus == MediaStatus.FAILED) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                            Spacer(Modifier.height(8.dp))
                            if (cameras.isNotEmpty() && !audioOnly) {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "Камера наблюдателя",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    cameras.forEach { camera ->
                                        if (camera.id == selectedCameraId) {
                                            Button(onClick = { viewModel.setCamera(camera.id) }) {
                                                Text(camera.name)
                                            }
                                        } else {
                                            OutlinedButton(
                                                onClick = { viewModel.setCamera(camera.id) }
                                            ) { Text(camera.name) }
                                        }
                                    }
                                }
                                cameraError?.let { error ->
                                    Text(error, color = MaterialTheme.colorScheme.error)
                                }
                            }
                            if (mediaActive) {
                                if (audioOnly) {
                                    // Режим «только звук»: видео не передаётся, камера наблюдателя выключена.
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(120.dp)
                                            .background(Color.Black),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            "Ночной дозор: только звук\nКамера наблюдателя выключена",
                                            color = Color.White,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                } else if (fullscreen) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(220.dp)
                                            .background(Color.Black)
                                    )
                                } else {
                                    val videoAspect by viewModel.videoAspect.collectAsStateWithLifecycle()
                                    VideoPreview(
                                        viewModel = viewModel,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .aspectRatio(videoAspect ?: (16f / 9f)),
                                        onClick = { fullscreen = true }
                                    )
                                }
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "Уровень звука у наблюдателя: $volumeLevel%",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                LinearProgressIndicator(
                                    progress = { volumeLevel / 100f },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(Modifier.height(8.dp))
                            } else {
                                Text(
                                    if (audioOnly) {
                                        "Нажмите «Слушать», чтобы получать звук от наблюдателя. " +
                                            "Видео и камера наблюдателя выключены."
                                    } else {
                                        "Нажмите «Смотреть и слушать», чтобы получать видео и звук от наблюдателя."
                                    },
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            mediaError?.let { error ->
                                Text(error, color = MaterialTheme.colorScheme.error)
                            }
                            Spacer(Modifier.height(8.dp))
                            if (mediaActive) {
                                OutlinedButton(
                                    onClick = { viewModel.stopMedia() },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(if (audioOnly) "Остановить прослушивание" else "Остановить просмотр")
                                }
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = { viewModel.setTalk(!talking) },
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = if (talking) {
                                        ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.error
                                        )
                                    } else {
                                        ButtonDefaults.buttonColors()
                                    }
                                ) {
                                    Text(if (talking) "Говорить: микрофон включён" else "Говорить")
                                }
                                Spacer(Modifier.height(8.dp))
                                OutlinedButton(
                                    onClick = { viewModel.setSoundEnabled(!soundEnabled) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(if (soundEnabled) "Выключить звук камеры" else "Включить звук камеры")
                                }
                            } else {
                                Button(
                                    onClick = { startMediaWithPermissions() },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(if (audioOnly) "Слушать" else "Смотреть и слушать") }
                            }
                        }
                    }

                    if (!audioOnly) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp)) {
                                Text("Фонарик наблюдателя", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    when (torchOn) {
                                        true -> "Сейчас включён"
                                        false -> "Сейчас выключен"
                                        null -> "Состояние неизвестно"
                                    },
                                    style = MaterialTheme.typography.bodySmall
                                )
                                torchError?.let { error ->
                                    Text(error, color = MaterialTheme.colorScheme.error)
                                }
                                Spacer(Modifier.height(8.dp))
                                Button(
                                    onClick = { viewModel.toggleTorch() },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(if (torchOn == true) "Выключить фонарик" else "Включить фонарик")
                                }
                            }
                        }
                    }

                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Уведомления о громком звуке", style = MaterialTheme.typography.titleMedium)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Предупреждения")
                                    Text(
                                        "Получать уведомления о громком звуке и движении",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = alertsEnabled,
                                    onCheckedChange = { viewModel.setAlertsEnabled(it) }
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Звук", modifier = Modifier.weight(1f))
                                Switch(
                                    checked = alertSound,
                                    onCheckedChange = { viewModel.setAlertSound(it) }
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Вибрация", modifier = Modifier.weight(1f))
                                Switch(
                                    checked = alertVibrate,
                                    onCheckedChange = { viewModel.setAlertVibrate(it) }
                                )
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = { viewModel.disconnect() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Отключиться") }
                }
            }

            TextButton(
                onClick = {
                    viewModel.disconnect()
                    onChangeRole()
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Сменить роль") }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (fullscreen && mediaActive && !audioOnly) {
        val videoAspectFull by viewModel.videoAspect.collectAsStateWithLifecycle()
        VideoPreview(
            viewModel = viewModel,
            modifier = Modifier
                .fillMaxSize()
                .aspectRatio(videoAspectFull ?: (16f / 9f)),
            onClick = { fullscreen = false }
        )
    }
    }
}

@Composable
private fun VideoPreview(
    viewModel: ClientViewModel,
    modifier: Modifier,
    onClick: () -> Unit
) {
    val eglBase = viewModel.eglBase
    var renderer by remember { mutableStateOf<SurfaceViewRenderer?>(null) }

    AndroidView(
        factory = { ctx ->
            LoggingSurfaceViewRenderer(ctx).apply {
                init(eglBase.eglBaseContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                setEnableHardwareScaler(true)
                setMirror(false)
                Log.d("VIDEO_ROT", "Client renderer init: scalingType=SCALE_ASPECT_FIT, mirror=false")
                renderer = this
                viewModel.onRendererReady(this)
            }
        },
        modifier = modifier
            .background(Color.Black)
            .clickable(onClick = onClick)
    )

    DisposableEffect(Unit) {
        onDispose {
            renderer?.let {
                viewModel.onRendererReleased(it)
                runCatching { it.release() }
            }
            renderer = null
        }
    }
}

/**
 * SurfaceViewRenderer с диагностикой VIDEO_ROT:
 * логирует размер поверхности после surfaceChanged и rotation первого кадра.
 */
private class LoggingSurfaceViewRenderer(context: Context) : SurfaceViewRenderer(context) {
    private var firstFrameLogged = false

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        Log.d("VIDEO_ROT", "Client surfaceChanged: ${width}x${height}")
        super.surfaceChanged(holder, format, width, height)
    }

    override fun onFrame(frame: VideoFrame) {
        if (!firstFrameLogged) {
            firstFrameLogged = true
            Log.d(
                "VIDEO_ROT",
                "Client first frame: rotation=${frame.rotation}, " +
                    "size=${frame.buffer.width}x${frame.buffer.height}"
            )
        }
        super.onFrame(frame)
    }
}
