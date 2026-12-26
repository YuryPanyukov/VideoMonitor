package Code_SyS.videomonitor.observer

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import Code_SyS.videomonitor.data.VideoQuality
import Code_SyS.videomonitor.media.CameraFrameTransform
import Code_SyS.videomonitor.protocol.QrCodec
import Code_SyS.videomonitor.ui.PermissionNotice
import Code_SyS.videomonitor.ui.QrBitmap
import Code_SyS.videomonitor.ui.SettingsScreen
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

@Composable
fun ObserverScreen(
    onChangeRole: () -> Unit,
    viewModel: ObserverViewModel = viewModel()
) {
    val context = LocalContext.current
    val state by viewModel.sessionState.collectAsStateWithLifecycle()
    val pendingClient by viewModel.pendingClient.collectAsStateWithLifecycle()
    val threshold by viewModel.thresholdPercent.collectAsStateWithLifecycle()
    val alertsEnabled by viewModel.alertsEnabled.collectAsStateWithLifecycle()
    val cameras by LocalPreview.cameras.collectAsStateWithLifecycle()
    val selectedCameraId by LocalPreview.selectedCameraId.collectAsStateWithLifecycle()
    val previewTorchOn by LocalPreview.torchOn.collectAsStateWithLifecycle()
    val zoom by CameraControls.zoom.collectAsStateWithLifecycle()
    val maxZoom by CameraControls.maxZoom.collectAsStateWithLifecycle()
    val exposure by CameraControls.exposure.collectAsStateWithLifecycle()
    val exposureRange by CameraControls.exposureRange.collectAsStateWithLifecycle()
    val focusPoint by CameraControls.focusPoint.collectAsStateWithLifecycle()
    val videoQuality by viewModel.videoQuality.collectAsStateWithLifecycle()
    var previewEnabled by remember { mutableStateOf(false) }
    val previewVisible by LocalPreview.visible.collectAsStateWithLifecycle()
    var previewAspect by remember { mutableStateOf(4f / 3f) }
    var permissionError by remember { mutableStateOf<String?>(null) }
    var showVendorDialog by remember { mutableStateOf(false) }
    var showResetTokenDialog by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var ignoringBattery by remember { mutableStateOf(viewModel.isIgnoringBatteryOptimizations(context)) }

    LaunchedEffect(previewEnabled) {
        LocalPreview.visible.value = previewEnabled
        if (!previewEnabled) LocalPreview.torchOn.value = false
    }

    // Не даём экрану погаснуть, пока идёт локальный предпросмотр камеры.
    val view = LocalView.current
    DisposableEffect(previewEnabled) {
        val window = (view.context as? Activity)?.window
        if (previewEnabled) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    LaunchedEffect(focusPoint) {
        if (focusPoint != null) {
            delay(2_000)
            CameraControls.clearFocusPoint()
        }
    }

    LaunchedEffect(previewVisible) {
        previewEnabled = previewVisible
        if (!previewVisible) CameraControls.clearFocusPoint()
    }

    LifecycleResumeEffect(Unit) {
        ignoringBattery = viewModel.isIgnoringBatteryOptimizations(context)
        onPauseOrDispose { }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val audioOk = result[Manifest.permission.RECORD_AUDIO]
            ?: hasPermission(context, Manifest.permission.RECORD_AUDIO)
        val cameraOk = result[Manifest.permission.CAMERA]
            ?: hasPermission(context, Manifest.permission.CAMERA)
        val notifOk = if (Build.VERSION.SDK_INT >= 33) {
            result[Manifest.permission.POST_NOTIFICATIONS]
                ?: hasPermission(context, Manifest.permission.POST_NOTIFICATIONS)
        } else true
        if (audioOk && cameraOk && notifOk) {
            permissionError = null
            viewModel.startService(context)
        } else {
            val missing = buildList {
                if (!audioOk) add("микрофон")
                if (!cameraOk) add("камера")
                if (!notifOk) add("уведомления")
            }
            permissionError = "Наблюдение не начато: нет разрешений (${missing.joinToString(", ")}). " +
                "Разрешите их в настройках приложения."
        }
    }

    fun requestStart() {
        val required = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.CAMERA)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = required.filter { !hasPermission(context, it) }
        if (missing.isEmpty()) {
            permissionError = null
            viewModel.startService(context)
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    val requiredPermissions = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        add(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }

    val active = state is SessionState.Waiting || state is SessionState.ClientConnected

    if (showSettings) {
        SettingsScreen(role = "observer", onBack = { showSettings = false })
        return
    }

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
                    "Режим наблюдателя",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = { showSettings = true }) { Text("Настройки") }
            }
            Text(
                "Телефон слушает громкость и передаёт видео/аудио клиенту по локальной сети.",
                style = MaterialTheme.typography.bodySmall
            )

            PermissionNotice(permissions = requiredPermissions, context = context)

            if (active) {
                OutlinedButton(
                    onClick = {
                        viewModel.stopService(context)
                        permissionError = null
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Остановить наблюдение") }
            } else {
                Button(onClick = { requestStart() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Начать наблюдение")
                }
            }

            permissionError?.let { error ->
                Text(error, color = MaterialTheme.colorScheme.error)
            }

            when (val current = state) {
                SessionState.Idle -> {
                    Text(
                        "Нажмите «Начать наблюдение». Приложение запросит разрешения на микрофон, " +
                            "камеру и уведомления и покажет QR-код для подключения клиента.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                is SessionState.Error -> {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        )
                    ) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Ошибка", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(4.dp))
                            Text(current.reason)
                        }
                    }
                }
                is SessionState.Waiting, is SessionState.ClientConnected -> {
                    val info = when (current) {
                        is SessionState.Waiting -> current.info
                        is SessionState.ClientConnected -> current.info
                        else -> error("unreachable")
                    }
                    val statusText = when (current) {
                        is SessionState.ClientConnected -> "Клиент подключён: ${current.remote}"
                        else -> "Ожидание клиента…"
                    }
                    val qrText = remember(info) { QrCodec.encode(info) }
                    val qrBitmap = remember(qrText) { QrBitmap.generate(qrText, 720) }
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            qrBitmap?.let { bitmap ->
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = "QR-код подключения",
                                    modifier = Modifier.size(260.dp)
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                statusText,
                                style = MaterialTheme.typography.titleMedium,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(4.dp))
                            Text("IP: ${info.host}:${info.port}")
                            Text(
                                "Токен: ${info.token.take(8)}…",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Клиент сканирует этот QR-код. Устройства должны быть в одной Wi-Fi-сети " +
                                    "(без изоляции клиентов на роутере).",
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Токен сохраняется после перезапуска приложения: клиент может " +
                                    "подключаться по нему снова без нового сканирования.",
                                style = MaterialTheme.typography.bodySmall,
                                textAlign = TextAlign.Center
                            )
                            TextButton(onClick = { showResetTokenDialog = true }) {
                                Text("Сбросить токен")
                            }
                        }
                    }
                }
            }

            if (active) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Просмотр камеры", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "Показывает видео с камеры на этом телефоне — удобно выставить камеру.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = previewEnabled,
                                onCheckedChange = { previewEnabled = it }
                            )
                        }
                        if (previewEnabled) {
                            Spacer(Modifier.height(8.dp))
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(previewAspect)
                                    .background(Color.Black)
                            ) {
                                ObserverPreviewView(
                                    modifier = Modifier.fillMaxSize(),
                                    onAspectChanged = { previewAspect = it },
                                    onTap = { x, y -> CameraControls.requestFocus(x, y) }
                                )
                                CameraGridOverlay(modifier = Modifier.fillMaxSize())
                                focusPoint?.let { point ->
                                    Canvas(modifier = Modifier.fillMaxSize()) {
                                        drawCircle(
                                            color = Color.White.copy(alpha = 0.85f),
                                            radius = 26.dp.toPx(),
                                            center = Offset(
                                                point.first * size.width,
                                                point.second * size.height
                                            ),
                                            style = Stroke(width = 2.dp.toPx())
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(8.dp))

                            Text(
                                "Зум: ${"%.1f".format(zoom)}×",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Slider(
                                value = zoom,
                                onValueChange = { CameraControls.setZoom(it) },
                                valueRange = 1f..maxZoom.coerceAtLeast(1f),
                                enabled = maxZoom > 1f,
                                modifier = Modifier.fillMaxWidth()
                            )

                            exposureRange?.let { range ->
                                Text(
                                    "Экспозиция: $exposure шаг EV",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Slider(
                                    value = exposure.toFloat()
                                        .coerceIn(range.first.toFloat(), range.last.toFloat()),
                                    onValueChange = { CameraControls.setExposure(it.roundToInt()) },
                                    valueRange = range.first.toFloat()..range.last.toFloat(),
                                    steps = (range.last - range.first - 1).coerceAtLeast(0),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedButton(
                                    onClick = { CameraControls.requestFocus(0.5f, 0.5f) },
                                    modifier = Modifier.weight(1f)
                                ) { Text("Фокус") }
                                OutlinedButton(
                                    onClick = { LocalPreview.torchOn.value = !previewTorchOn },
                                    modifier = Modifier.weight(1f)
                                ) { Text(if (previewTorchOn) "Фонарик вкл" else "Фонарик") }
                            }

                            if (cameras.size > 1) {
                                val index = cameras.indexOfFirst { it.id == selectedCameraId }
                                val next = cameras[(index + 1).mod(cameras.size)]
                                Spacer(Modifier.height(8.dp))
                                OutlinedButton(
                                    onClick = { viewModel.selectCamera(next.id) },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Сменить камеру: ${next.name}") }
                            }

                            Spacer(Modifier.height(8.dp))
                            Text("Качество видео", style = MaterialTheme.typography.titleSmall)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                VideoQuality.entries.forEach { quality ->
                                    if (quality == videoQuality) {
                                        Button(onClick = { viewModel.setVideoQuality(quality) }) {
                                            Text(quality.title)
                                        }
                                    } else {
                                        OutlinedButton(onClick = { viewModel.setVideoQuality(quality) }) {
                                            Text(quality.title)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Предупреждения", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Уведомления клиенту о громком звуке и движении",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = alertsEnabled,
                            onCheckedChange = { viewModel.setAlertsEnabled(it) }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Порог громкости", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Клиент получит уведомление, если сглаженный уровень звука выше $threshold%. " +
                            "Повысьте порог, чтобы предупреждений было меньше.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Slider(
                        value = threshold.toFloat(),
                        onValueChange = { viewModel.setThreshold(it.roundToInt()) },
                        valueRange = 1f..100f,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            if (!ignoringBattery) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Фоновая работа", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Чтобы система не останавливала наблюдение при заблокированном экране, " +
                                "отключите оптимизацию батареи для приложения.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { openBatteryOptimizationSettings(context) }) {
                            Text("Отключить оптимизацию батареи")
                        }
                    }
                }
            }

            OutlinedButton(
                onClick = { showVendorDialog = true },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Настройка фоновой работы (Xiaomi, Samsung и др.)") }

            TextButton(
                onClick = {
                    if (active) viewModel.stopService(context)
                    onChangeRole()
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Сменить роль") }

            Spacer(Modifier.height(24.dp))
        }
    }

    pendingClient?.let { remote ->
        AlertDialog(
            onDismissRequest = { viewModel.rejectPendingClient() },
            title = { Text("Новый клиент") },
            text = {
                Text("Устройство $remote хочет подключиться к наблюдению. Разрешить доступ?")
            },
            confirmButton = {
                TextButton(onClick = { viewModel.approvePendingClient() }) { Text("Принять") }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.rejectPendingClient() }) { Text("Отклонить") }
            }
        )
    }

    if (showResetTokenDialog) {
        AlertDialog(
            onDismissRequest = { showResetTokenDialog = false },
            title = { Text("Сбросить токен?") },
            text = {
                Text(
                    "Старый токен и QR-код перестанут работать. Клиенту нужно будет " +
                        "отсканировать новый QR-код."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showResetTokenDialog = false
                    viewModel.resetToken(context)
                }) { Text("Сбросить") }
            },
            dismissButton = {
                TextButton(onClick = { showResetTokenDialog = false }) { Text("Отмена") }
            }
        )
    }

    if (showVendorDialog) {
        AlertDialog(
            onDismissRequest = { showVendorDialog = false },
            title = { Text("Фоновая работа по вендорам") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Xiaomi / Redmi (MIUI): Настройки → Приложения → Радио няня → Автозапуск (вкл), Экономия батареи → «Нет ограничений».")
                    Text("Huawei (EMUI): Настройки → Батарея → Запуск приложений → Радио няня → «Управлять вручную» (включить все пункты).")
                    Text("Samsung (One UI): Настройки → Уход за устройством → Батарея → Ограничения в фоне → «Никогда не спать» для приложения.")
                    Text("Oppo / Vivo / Realme: Настройки → Батарея → Разрешить фоновую активность + Автозапуск.")
                    Text("На Android 14+ запускайте наблюдение только из открытого приложения.")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showVendorDialog = false
                    openAppSettings(context)
                }) { Text("Открыть настройки") }
            },
            dismissButton = {
                TextButton(onClick = { showVendorDialog = false }) { Text("Закрыть") }
            }
        )
    }
}

/** Сетка 3×3 поверх предпросмотра — помогает выставить камеру. */
@Composable
private fun CameraGridOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val lineColor = Color.White.copy(alpha = 0.5f)
        val stroke = 1.dp.toPx()
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val thirdW = w / 3f
        val thirdH = h / 3f
        drawLine(lineColor, Offset(thirdW, 0f), Offset(thirdW, h), stroke)
        drawLine(lineColor, Offset(2f * thirdW, 0f), Offset(2f * thirdW, h), stroke)
        drawLine(lineColor, Offset(0f, thirdH), Offset(w, thirdH), stroke)
        drawLine(lineColor, Offset(0f, 2f * thirdH), Offset(w, 2f * thirdH), stroke)
    }
}

@Composable
private fun ObserverPreviewView(
    modifier: Modifier,
    onAspectChanged: (Float) -> Unit,
    onTap: (Float, Float) -> Unit = { _, _ -> }
) {
    // Общий корневой EGL-контекст с захватом камеры (см. LocalPreview.sharedEglBase):
    // без него рендерер не может нарисовать OES-текстуру кадров камеры.
    val eglBase = LocalPreview.sharedEglBase()
    var renderer by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    var lastAspect by remember { mutableStateOf(0f) }

    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                init(eglBase.eglBaseContext, null)
                setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                setEnableHardwareScaler(true)
                setMirror(false)
                renderer = this
                LocalPreview.sink = object : VideoSink {
                    override fun onFrame(frame: VideoFrame) {
                        val rotation = frame.rotation
                        val w = frame.buffer.width
                        val h = frame.buffer.height
                        if (w > 0 && h > 0) {
                            val aspect = CameraFrameTransform.aspectRatio(w, h, rotation)
                            if (aspect != lastAspect) {
                                lastAspect = aspect
                                renderer?.post { onAspectChanged(aspect) }
                            }
                        }
                        renderer?.onFrame(frame)
                    }
                }
            }
        },
        modifier = modifier
            .background(Color.Black)
            .pointerInput(onTap) {
                detectTapGestures { offset ->
                    if (size.width > 0 && size.height > 0) {
                        onTap(
                            (offset.x / size.width).coerceIn(0f, 1f),
                            (offset.y / size.height).coerceIn(0f, 1f)
                        )
                    }
                }
            }
    )

    DisposableEffect(Unit) {
        LocalPreview.visible.value = true
        onDispose {
            LocalPreview.visible.value = false
            LocalPreview.sink = null
            renderer?.let { runCatching { it.release() } }
            renderer = null
        }
    }
}

private fun openBatteryOptimizationSettings(context: Context) {
    val request = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
    }
    runCatching { context.startActivity(request) }
        .onFailure { openAppSettings(context) }
}

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.parse("package:${context.packageName}")
    }
    runCatching { context.startActivity(intent) }
}
