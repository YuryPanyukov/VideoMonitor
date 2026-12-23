Доработка приложения в части работы камеры на сервере и клиенте.

Практический гайд, как сделать предпросмотр камеры на сервере (наблюдателе) удобным, добавить **зум**, фокус, экспозицию, переключение камер и фонарик, а также подтверждение: **да, клиент видит именно те кадры, которые вы настроили на сервере**.

---

<details>
<summary>1. Подтверждение: кадр сервера = кадр клиента</summary>

Да. По вашей архитектуре (раздел 4.5 и 7 документа) путь выглядит так:

```
Камера (Camera2)
   ↓ SurfaceTextureHelper
VideoSource → VideoTrack (наблюдатель)
   ↓ PeerConnection (WebRTC, DTLS-SRTP)
Клиент: SurfaceViewRenderer
```

Локальный предпросмотр на сервере (`LocalPreview`) и видеопоток клиента берут кадры из **одного и того же сеанса камеры** (или изключительно из медиа-сессии, когда клиент подключён). Поэтому любые изменения, которые вы применяете на сервере — зум, фокус, экспозиция, смена камеры — мгновенно попадают в `VideoTrack` и клиент получает уже обработанное изображение.

Отдельный «лёгкий» превью (`640×480`) работает только когда клиент не смотрит. Как только клиент подключается (`webrtc_offer`), превью останавливается, и кадры идут напрямую в медиа-сессию → клиент.

</details>

---

<details>
<summary>2. Что добавить в интерфейс сервера (ObserverScreen)</summary>

На экране наблюдателя поверх камеры рекомендую надlayть:

| Элемент | Зачем |
|---------|-------|
| **Сетка 3×3** | Выравнивание кадра (уже у вас есть, но можно сделать её прозрачной и аккуратной) |
| **Ползунок зума** | Цифровой зум от `1.0×` до максимального поддерживаемого камерой |
| **Ползунок экспозиции** | Коррекция яркости (EV compensation) |
| **Кнопка фокуса** | Автофокус / ручной фокус по тапу |
| **Кнопка фонарика** | Вкл/выкл точечного освещения |
| **Кнопка смены камеры** | Задняя ↔ передняя |
| **Чипы качества** | Low / Medium / High (уже есть) |

Все элементы должны быть полупрозрачными и не перекрывать центр кадра, где ребёнок.

</details>

---

<details>
<summary>3. Реализация зума (Camera2)</summary>

Вы используете кастомный `ObserverCameraCapturer` на **Camera2**. Цифровой зум в Camera2 делается через `SCALER_CROP_REGION`: мы обрезаем центральную часть сенсора и растягиваем её на весь кадр.

### 3.1. Добавьте в `ObserverCameraCapturer`

```kotlin
package Code_SyS.videomonitor.media

import android.hardware.camera2.*
import android.util.Size
import android.view.Surface
import androidx.camera.core.Size
import org.webrtc.EglBase
import org.webrtc.VideoFrame
import org.webrtc.VideoSink

class ObserverCameraCapturer private constructor(
    private val cameraManager: CameraManager,
    private val cameraId: String,
    private val eglBase: EglBase,
    private val videoSink: VideoSink,
    private val clipRenderer: VideoSink? = null,
    private val localPreviewSink: VideoSink? = null
) : CameraDevice.StateCallback() {

    // Состояние камеры
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var captureRequestBuilder: CaptureRequest.Builder? = null

    // Зум
    private var zoomLevel: Float = 1.0f
    private var maxDigitalZoom: Float = 1.0f
    private var sensorSize: Size? = null

    // Фокус и экспозиция
    private var focusMode: Int = CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
    private var exposureCompensation: Int = 0

    // ... 기존 свойства (torch, rotation и т.д.)

    companion object {
        fun create(
            cameraManager: CameraManager,
            cameraId: String,
            eglBase: EglBase,
            videoSink: VideoSink,
            clipRenderer: VideoSink? = null,
            localPreviewSink: VideoSink? = null
        ): ObserverCameraCapturer {
            return ObserverCameraCapturer(cameraManager, cameraId, eglBase, videoSink, clipRenderer, localPreviewSink)
        }
    }

    // --- Инициализация параметров зума ---
    fun initCameraCharacteristics(characteristics: CameraCharacteristics, previewSize: Size) {
        sensorSize = previewSize

        val availableMaxZoom = characteristics.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1.0f
        maxDigitalZoom = availableMaxZoom.coerceAtLeast(1.0f)

        // Опционально: если нужно ограничить зум для производительности
        // maxDigitalZoom = maxDigitalZoom.coerceAtMost(3.0f)
    }

    // --- Установка зума (вызывается из UI) ---
    fun setZoom(level: Float) {
        zoomLevel = level.coerceIn(1.0f, maxDigitalZoom)
        applyZoomAndCrop()
    }

    fun getZoom(): Float = zoomLevel
    fun getMaxZoom(): Float = maxDigitalZoom

    private fun applyZoomAndCrop() {
        val builder = captureRequestBuilder ?: return
        val size = sensorSize ?: return

        // Вычисляем центральный кроп в зависимости от зума
        val cropWidth = (size.width.toFloat() / zoomLevel).toInt()
        val cropHeight = (size.height.toFloat() / zoomLevel).toInt()
        val left = (size.width - cropWidth) / 2
        val top = (size.height - cropHeight) / 2
        val right = left + cropWidth
        val bottom = top + cropHeight

        builder.set(CaptureRequest.SCALER_CROP_REGION, android.graphics.Rect(left, top, right, bottom))

        // Применяем к сессии
        try {
            captureSession?.setRepeatingRequest(builder.build(), null, null)
        } catch (e: Exception) {
            // Логирование
        }
    }

    // --- Фокус ---
    fun setFocusMode(mode: Int) {
        focusMode = mode
        applyCaptureRequest()
    }

    fun requestAutoFocus() {
        captureRequestBuilder?.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START)
        applyCaptureRequest()
    }

    // --- Экспозиция ---
    fun setExposureCompensation(ev: Int, characteristics: CameraCharacteristics) {
        val range = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        if (range != null) {
            exposureCompensation = ev.coerceIn(range.lower.toInt(), range.upper.toInt())
            applyCaptureRequest()
        }
    }

    fun getExposureRange(characteristics: CameraCharacteristics): IntRange? =
        characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)

    // --- Применение текущего билдера (фокус, экспозиция, фонарик) ---
    private fun applyCaptureRequest() {
        val builder = captureRequestBuilder ?: return

        builder.set(CaptureRequest.CONTROL_AF_MODE, focusMode)
        builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposureCompensation)
        builder.set(CaptureRequest.FLASH_MODE, if (isTorchOn) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)

        try {
            captureSession?.setRepeatingRequest(builder.build(), null, null)
        } catch (e: Exception) {
            // обработка ошибки
        }
    }

    // --- Внутреннее: при создании сессии запоминаем builder ---
    fun setCaptureRequestBuilder(builder: CaptureRequest.Builder) {
        captureRequestBuilder = builder
        applyZoomAndCrop() // применим зум при старте
        applyCaptureRequest() // фокус, экспозиция, фонарик
    }

    fun setCaptureSession(session: CameraCaptureSession) {
        captureSession = session
        applyZoomAndCrop()
        applyCaptureRequest()
    }

    // ... остальной код (onOpened, startCapture, onFrameAvailable и т.д.)
    // В onFrameAvailable отдавайте кадр в videoSink, localPreviewSink, clipRenderer как у вас уже есть
}
```

**Как это использовать:** после открытия камеры и получения `CameraCharacteristics` вызовите `initCameraCharacteristics(characteristics, previewSize)`. При ползунке зума в UI вызывайте `capturer.setZoom(value)`.

</details>

---

<details>
<summary>4. Дополнительные настройки камеры</summary>

### 4.1. Переключение камеры
У вас уже есть логика смены `cameraSelector`. Дополнительно сохраняйте `cameraId` в `DataStore` и при старте передавайте в `ObserverCameraCapturer.create(...)`.

### 4.2. Фонарик (torch)
Управляется через `CaptureRequest.FLASH_MODE` в билдере (см. `applyCaptureRequest()` выше). Если камера временно закрыта — используйте отдельный `TorchController` через `CameraManager.setTorchMode(cameraId, true)`.

### 4.3. Качество и разрешение
При смене качества (`LOW`/`MEDIUM`/`HIGH`) пересоздавайте `CaptureRequest` с новым `SCALER_CROP_REGION` и `targetFpsRange`, как у вас уже сделано в `ObserverCameraCapturer`.

</details>

---

<details>
<summary>5. Jetpack Compose UI для экрана настроек сервера</summary>

Ниже готовый компоузeble экран. Предполагается, что у вас есть `ObserverViewModel`, который держит ссылку на `ObserverCameraCapturer` и настройки.

```kotlin
package Code_SyS.videomonitor.observer

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import Code_SyS.videomonitor.media.ObserverCameraCapturer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ObserverSetupScreen(
    viewModel: ObserverViewModel = viewModel()
) {
    val capturer = viewModel.cameraCapturer
    val zoom by viewModel.zoom.collectAsStateWithLifecycle()
    val maxZoom by viewModel.maxZoom.collectAsStateWithLifecycle()
    val exposure by viewModel.exposure.collectAsStateWithLifecycle()
    val exposureRange by viewModel.exposureRange.collectAsStateWithLifecycle()
    val isTorchOn by viewModel.isTorchOn.collectAsStateWithLifecycle()
    val availableCameras by viewModel.availableCameras.collectAsStateWithLifecycle()
    val selectedCameraId by viewModel.selectedCameraId.collectAsStateWithLifecycle()

    Box(Modifier.fillMaxSize()) {
        // --- Камера (предпросмотр) ---
        // Подставьте вашу реализацию AndroidView с PreviewView / TextureView / SurfaceViewRenderer
        CameraPreviewView(
            modifier = Modifier.fillMaxSize(),
            onCameraReady = { characteristics, size ->
                viewModel.initCamera(characteristics, size)
            }
        )

        // --- Сетка 3×3 ---
        GridOverlay(modifier = Modifier.fillMaxSize())

        // --- Темная панель управления снизу ---
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(16.dp)
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = 0.6f),
                            Color.Black.copy(alpha = 0.0f)
                        )
                    )
                )
        ) {
            // Row с основными кнопками
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                // Переключение камеры
                if (availableCameras.size > 1) {
                    IconButton(onClick = { viewModel.switchCamera() }) {
                        Icon(
                            imageVector = Icons.Default.FlipCameraAndroid,
                            contentDescription = "Сменить камеру",
                            tint = Color.White
                        )
                    }
                }

                // Фонарик
                IconButton(onClick = { viewModel.toggleTorch() }) {
                    Icon(
                        imageVector = if (isTorchOn) Icons.Default.FlashlightOn else Icons.Default.FlashlightOff,
                        contentDescription = if (isTorchOn) "Выключить фонарик" else "Включить фонарик",
                        tint = if (isTorchOn) Color.Yellow else Color.White
                    )
                }

                // Автофокус по тапу
                IconButton(onClick = { viewModel.requestAutoFocus() }) {
                    Icon(
                        imageVector = Icons.Default.AutoFocus,
                        contentDescription = "Автофокус",
                        tint = Color.White
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // --- Ползунок зума ---
            Text(
                text = "Зум: ${"%.1f".format(zoom)}×",
                color = Color.White,
                fontSize = 14.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
            Slider(
                value = zoom,
                onValueChange = { viewModel.setZoom(it) },
                valueRange = 1.0f..maxZoom.coerceAtLeast(1.0f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp),
                enabled = maxZoom > 1.0f
            )

            Spacer(modifier = Modifier.height(12.dp))

            // --- Ползунок экспозиции ---
            exposureRange?.let { range ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("−${range.upper}", color = Color.White, fontSize = 12.sp)
                    Text("+${range.upper}", color = Color.White, fontSize = 12.sp)
                }
                Slider(
                    value = exposure.toFloat(),
                    onValueChange = { viewModel.setExposureCompensation(it.toInt()) },
                    valueRange = range.lower.toFloat()..range.upper.toFloat(),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp)
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            // --- Кнопки качества ---
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                listOf("Низкое", "Среднее", "Высокое").forEach { quality ->
                    OutlinedButton(
                        onClick = { viewModel.setVideoQuality(quality) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(quality)
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }

        // --- Кнопка старта наблюдения ---
        FloatingActionButton(
            onClick = { viewModel.startObserving() },
            modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp)
        ) {
            Text("Старт")
        }
    }
}
```

### Вспомогательная сетка

```kotlin
@Composable
fun GridOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val width = size.width
        val height = size.height
        val strokeWidth = 2f
        val paint = Paint().apply {
            color = Color.White.copy(alpha = 0.35f)
            strokeWidth = strokeWidth
            style = Paint.Style.Stroke
        }

        drawLine(
            p1 = Offset(width / 3f, 0f),
            p2 = Offset(width / 3f, height),
            paint = paint
        )
        drawLine(
            p1 = Offset(2f * width / 3f, 0f),
            p2 = Offset(2f * width / 3f, height),
            paint = paint
        )
        drawLine(
            p1 = Offset(0f, height / 3f),
            p2 = Offset(width, height / 3f),
            paint = paint
        )
        drawLine(
            p1 = Offset(0f, 2f * height / 3f),
            p2 = Offset(width, 2f * height / 3f),
            paint = paint
        )
    }
}
```

</details>

---

<details>
<summary>6. Интеграция с ViewModel (прикладной слой)</summary>

Кратко, как связать UI и камеру:

```kotlin
class ObserverViewModel : ViewModel() {
    // Состояние
    private val _zoom = MutableStateFlow(1.0f)
    val zoom = _zoom.asStateFlow()

    private val _maxZoom = MutableStateFlow(1.0f)
    val maxZoom = _maxZoom.asStateFlow()

    private val _exposure = MutableStateFlow(0)
    val exposure = _exposure.asStateFlow()

    val exposureRange = MutableStateFlow<IntRange?>(null)

    private val _isTorchOn = MutableStateFlow(false)
    val isTorchOn = _isTorchOn.asStateFlow()

    var cameraCapturer: ObserverCameraCapturer? = null
        private set

    fun initCamera(characteristics: CameraCharacteristics, size: android.util.Size) {
        cameraCapturer?.initCameraCharacteristics(characteristics, size)
        _maxZoom.value = cameraCapturer?.getMaxZoom() ?: 1.0f
        exposureRange.value = cameraCapturer?.getExposureRange(characteristics)
    }

    fun setZoom(level: Float) {
        cameraCapturer?.setZoom(level)
        _zoom.value = level
    }

    fun setExposureCompensation(ev: Int) {
        cameraCapturer?.setExposureCompensation(ev, /* characteristics */)
        _exposure.value = ev
    }

    fun toggleTorch() {
        val newState = !_isTorchOn.value
        _isTorchOn.value = newState
        cameraCapturer?.applyTorch(newState) // реализуйте в п처ре
    }

    fun requestAutoFocus() {
        cameraCapturer?.requestAutoFocus()
    }

    fun switchCamera() {
        // пересоздать п처р с другим cameraId
    }

    fun startObserving() {
        // запуск ObserverForegroundService
    }
}
```

</details>

---

<details>
<summary>7. Полезные советы по UX</summary>

1. **Экран не гаснет.** Во время настройки камеры持но держите `FLAG_KEEP_SCREEN_ON`, иначе экран погаснет, пока пользователь настраивает зум.
2. **Ограничьте максимальный зум.** На бюджетных камерах цифровой зум выше 2–3× сильно мылит картинку. Лучше ограничить `maxZoom` до `3.0f`, даже если камера поддерживает больше.
3. **Сбрасывайте зум при смене камеры.** Разные модули (широкоугольная, телеобъектив) имеют разные опции зума.
4. **Показывайте текущее значение.** Пользователь должен видеть `1.5×`, `2.0×` и т.д.
5. **Тап на камеру = фокус.** Добавьте `onTouchEvent` на `PreviewView` / `TextureView` и вызовите `requestAutoFocus()` с координатами касания (Camera2 поддерживает `AF_REGIONS` / `AE_REGIONS`).

</details>

---