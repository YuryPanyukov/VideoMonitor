package Code_SyS.videomonitor.media

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.display.DisplayManager
import android.media.MediaRecorder
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Display
import android.view.Surface
import org.webrtc.CapturerObserver
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

private const val TAG_VIDEO_ROT = "VIDEO_ROT"

/** Ограничение цифрового зума: выше 3× изображение на бюджетных камерах слишком мыльное. */
private const val MAX_DIGITAL_ZOOM = 3f

/**
 * Камера наблюдателя на Camera2. В отличие от Camera2Capturer из WebRTC,
 * позволяет включать фонарик в том же сеансе камеры (FLASH_MODE_TORCH),
 * поэтому фонарик работает одновременно с передачей видео.
 *
 * Также умеет:
 * - выбирать камеру (передняя/задняя/внешняя) и переключать её на ходу;
 * - отдавать кадры локальному предпросмотру и записывающему устройству;
 * - определять движение по кадрам (MotionDetector);
 * - записывать короткий клип по событию через отдельный EglRenderer +
 *   MediaRecorder. Сеанс камеры при этом не пересоздаётся, поэтому запись
 *   не прерывает видео, которое получает клиент.
 */
class ObserverCameraCapturer(
    context: Context,
    private val eglContext: EglBase.Context? = null,
    private val onLog: (String) -> Unit = {},
    private val motionDetectionEnabled: () -> Boolean = { false },
    private val onMotion: () -> Unit = {},
    private val previewSinkProvider: () -> VideoSink? = { null },
    initialCameraId: String? = null,
    private val onCameraReady: (ObserverCameraCapturer) -> Unit = {}
) : VideoCapturer {

    private val appContext = context.applicationContext
    private val cameraManager = appContext.getSystemService(CameraManager::class.java)

    private var helper: SurfaceTextureHelper? = null
    private var observer: CapturerObserver? = null

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSurface: Surface? = null

    private var sensorOrientation = 0
    private var frontFacing = false
    private var requestedWidth = 640
    private var requestedHeight = 480
    private var requestedFps = 15
    private var targetFpsRange: android.util.Range<Int>? = null
    private var captureWidth = 640
    private var captureHeight = 480

    private var sensorArray: Rect? = null
    @Volatile
    private var zoomLevel = 1f
    @Volatile
    private var maxDigitalZoom = 1f
    @Volatile
    private var exposureEv = 0
    @Volatile
    private var exposureRangeValue: IntRange? = null
    private var focusMode = CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
    private var defaultFocusMode = CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
    private var focusRegions: Array<MeteringRectangle>? = null
    private var focusTrigger = CaptureRequest.CONTROL_AF_TRIGGER_IDLE
    private var focusResetRunnable: Runnable? = null
    private var applyControlsRunnable: Runnable? = null

    val zoom: Float get() = zoomLevel
    val maxZoom: Float get() = maxDigitalZoom
    val exposure: Int get() = exposureEv
    val exposureRange: IntRange? get() = exposureRangeValue

    @Volatile
    private var preferredCameraId: String? = initialCameraId?.takeIf { it.isNotBlank() }

    @Volatile
    var activeCameraId: String? = null
        private set

    /** Угол поворота кадра для WebRTC (0/90/180/270). */
    fun getRotationForWebRTC(): Int = frameRotation()

    // Запись клипа: отдельный EglRenderer рисует кадры в поверхность MediaRecorder.
    private var mediaRecorder: MediaRecorder? = null
    @Volatile
    private var clipRenderer: EglRenderer? = null
    private var clipRecorderSurface: Surface? = null
    private var clipFile: File? = null
    private var clipOnFinished: ((Boolean) -> Unit)? = null
    private var clipStopRunnable: Runnable? = null

    private val motionDetector = MotionDetector()

    @Volatile
    private var torchOn = false
    @Volatile
    private var capturing = false
    @Volatile
    private var disposed = false

    private var frameRotationLogged = false

    private val displayManager: DisplayManager? by lazy {
        appContext.getSystemService(DisplayManager::class.java)
    }
    private var displayListener: DisplayManager.DisplayListener? = null
    private var lastFrameRotation = 0

    private val videoSink = VideoSink { rawFrame ->
        // Camera2 уже применяет sensorOrientation (и зеркалирование фронталки) к OES-текстуре.
        // Снимаем эту трансформацию матрицей и передаём итоговый поворот в метаданных кадра,
        // как это делает WebRTC Camera2Session: иначе поворот учитывается дважды и
        // предпросмотр/клиент видят повёрнутую картинку.
        val frame = runCatching { transformFrame(rawFrame) }.getOrDefault(rawFrame)
        try {
            runCatching { observer?.onFrameCaptured(frame) }
            if (!frameRotationLogged) {
                frameRotationLogged = true
                Log.d(TAG_VIDEO_ROT, "Frame rotation=${frame.rotation}, " +
                    "buffer=${frame.buffer.width}x${frame.buffer.height}, " +
                    "captureSize=${captureWidth}x${captureHeight}, " +
                    "sensorOrientation=$sensorOrientation, " +
                    "frontFacing=$frontFacing")
            }
            runCatching { previewSinkProvider()?.onFrame(frame) }
            runCatching { clipRenderer?.onFrame(frame) }
            if (motionDetectionEnabled()) {
                val moved = runCatching {
                    motionDetector.onFrame(frame, SystemClock.elapsedRealtime())
                }.getOrDefault(false)
                if (moved) {
                    runCatching { onMotion() }
                }
            }
        } finally {
            if (frame !== rawFrame) runCatching { frame.release() }
        }
    }

    /**
     * Приводит кадр из SurfaceTextureHelper к формату WebRTC Camera2Session:
     * undo sensor orientation/фронтального зеркала в матрице текстуры и итоговый
     * поворот (sensorOrientation + поправка на поворот экрана) в метаданных VideoFrame.
     */
    private fun transformFrame(frame: VideoFrame): VideoFrame {
        val buffer = frame.buffer as? VideoFrame.TextureBuffer ?: return frame
        val matrix = Matrix()
        matrix.preTranslate(0.5f, 0.5f)
        if (frontFacing) matrix.preScale(-1f, 1f)
        matrix.preRotate(-sensorOrientation.toFloat())
        matrix.preTranslate(-0.5f, -0.5f)
        val transformed = buffer.applyTransformMatrix(matrix, buffer.width, buffer.height)
        return VideoFrame(transformed, lastFrameRotation, frame.timestampNs)
    }

    override fun initialize(
        surfaceTextureHelper: SurfaceTextureHelper?,
        context: Context?,
        capturerObserver: CapturerObserver?
    ) {
        helper = surfaceTextureHelper
        observer = capturerObserver
    }

    override fun startCapture(width: Int, height: Int, fps: Int) {
        if (disposed) return
        requestedWidth = width
        requestedHeight = height
        requestedFps = fps.coerceAtLeast(1)
        if (cameraHandler != null) return
        val thread = HandlerThread("ObserverCamera").apply { start() }
        cameraThread = thread
        val handler = Handler(thread.looper)
        cameraHandler = handler
        registerDisplayListener()
        handler.post { openCameraInternal() }
    }

    /**
     * Переключает камеру по её id. Пустой id — выбрать камеру по умолчанию
     * (задняя, если есть). Возвращает true, если захват камеры уже запущен.
     */
    fun switchCamera(id: String?): Boolean {
        preferredCameraId = id?.takeIf { it.isNotBlank() }
        val handler = cameraHandler ?: return false
        if (disposed) return false
        handler.post { reopenCameraInternal() }
        return true
    }

    private fun reopenCameraInternal() {
        if (disposed) return
        stopActiveClip()
        runCatching { session?.close() }
        session = null
        runCatching { device?.close() }
        device = null
        runCatching { previewSurface?.release() }
        previewSurface = null
        openCameraInternal()
    }

    @SuppressLint("MissingPermission")
    private fun openCameraInternal() {
        if (disposed) return
        try {
            val cm = cameraManager ?: error("Служба камеры недоступна")
            val ids = cm.cameraIdList.toList()
            if (ids.isEmpty()) error("Камера не найдена")
            val idsWithChars = ids.map { it to cm.getCameraCharacteristics(it) }
            val preferred = preferredCameraId?.let { wanted ->
                idsWithChars.firstOrNull { it.first == wanted }
            }
            val (id, chars) = preferred
                ?: idsWithChars.firstOrNull {
                    it.second.get(CameraCharacteristics.LENS_FACING) ==
                        CameraCharacteristics.LENS_FACING_BACK
                }
                ?: idsWithChars.first()
            activeCameraId = id

            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            frontFacing = chars.get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_FRONT
            targetFpsRange = pickFpsRange(chars, requestedFps)
            lastFrameRotation = frameRotation()
            sensorArray = chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            maxDigitalZoom = (chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f)
                .coerceIn(1f, MAX_DIGITAL_ZOOM)
            exposureRangeValue = chars.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
                ?.let { it.lower..it.upper }
            zoomLevel = zoomLevel.coerceIn(1f, maxDigitalZoom)
            exposureEv = exposureRangeValue?.let { exposureEv.coerceIn(it.first, it.last) } ?: 0
            focusRegions = null
            focusTrigger = CaptureRequest.CONTROL_AF_TRIGGER_IDLE
            focusMode = if (chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                    ?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true
            ) {
                CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
            } else {
                CaptureRequest.CONTROL_AF_MODE_AUTO
            }
            defaultFocusMode = focusMode

            Log.d(TAG_VIDEO_ROT, "Camera $id: sensorOrientation=$sensorOrientation, " +
                "frontFacing=$frontFacing, displayRotation=${displayRotationDegrees()}, " +
                "frameRotation=$lastFrameRotation, requestedFps=$requestedFps, " +
                "fpsRange=${targetFpsRange ?: "default"}")

            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?: error("Нет данных о размерах кадра")
            val sizes = map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
            val chosen = pickSize(sizes)
            captureWidth = chosen.width
            captureHeight = chosen.height
            motionDetector.reset()
            Log.d(TAG_VIDEO_ROT, "Capture size: ${chosen.width}x${chosen.height} " +
                "(requested ${requestedWidth}x${requestedHeight}), " +
                "rotation=$lastFrameRotation, fpsRange=${targetFpsRange ?: "default"}")
            val textureHelper = helper ?: error("SurfaceTextureHelper не инициализирован")
            textureHelper.setTextureSize(chosen.width, chosen.height)
            textureHelper.setFrameRotation(lastFrameRotation)
            previewSurface = Surface(textureHelper.surfaceTexture)

            cm.openCamera(id, stateCallback, cameraHandler)
        } catch (t: Throwable) {
            reportError("Не удалось открыть камеру: ${t.message}")
        }
    }

    private fun pickSize(sizes: List<Size>): Size {
        if (sizes.isEmpty()) return Size(requestedWidth, requestedHeight)
        val target = requestedWidth.toLong() * requestedHeight
        val limited = sizes.filter { it.width <= 1280 && it.height <= 1280 }.ifEmpty { sizes }
        // Ландшафтный вывод: предпочитаем ширину >= высоты, иначе ближайший по площади.
        val landscape = limited.filter { it.width >= it.height }.ifEmpty { limited }
        return landscape.minByOrNull { abs(it.width.toLong() * it.height - target) }
            ?: Size(requestedWidth, requestedHeight)
    }

    private fun pickFpsRange(chars: CameraCharacteristics, fps: Int): android.util.Range<Int>? {
        val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
            ?.toList().orEmpty()
        if (ranges.isEmpty()) return null
        // Берём диапазон с верхней границей не выше запрошенной; при равенстве — с большей нижней.
        val capped = ranges.filter { it.upper <= fps }
        return capped.maxWithOrNull(
            compareBy<android.util.Range<Int>> { it.upper }.thenBy { it.lower }
        ) ?: ranges.minByOrNull { it.upper }
    }

    private fun displayRotationDegrees(): Int {
        val rotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation
            ?: Surface.ROTATION_0
        return when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
    }

    private fun frameRotation(): Int {
        val device = displayRotationDegrees()
        return if (frontFacing) {
            (sensorOrientation + device) % 360
        } else {
            (sensorOrientation - device + 360) % 360
        }
    }

    private fun registerDisplayListener() {
        if (displayListener != null) return
        val dm = displayManager ?: return
        val handler = cameraHandler ?: return
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY) return
                cameraHandler?.post { updateFrameRotation() }
            }
        }
        runCatching { dm.registerDisplayListener(listener, handler) }
            .onSuccess { displayListener = listener }
            .onFailure { onLog("Не удалось отслеживать поворот экрана: ${it.message}") }
    }

    private fun unregisterDisplayListener() {
        val listener = displayListener ?: return
        displayListener = null
        runCatching { displayManager?.unregisterDisplayListener(listener) }
    }

    private fun updateFrameRotation() {
        if (disposed) return
        val rotation = frameRotation()
        if (rotation == lastFrameRotation) return
        lastFrameRotation = rotation
        helper?.setFrameRotation(rotation)
        Log.d(TAG_VIDEO_ROT, "Display rotation changed: displayRotation=${displayRotationDegrees()}, " +
            "frameRotation=$rotation")
    }

    private val sessionCallback = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(captureSession: CameraCaptureSession) {
            if (disposed || device == null) {
                runCatching { captureSession.close() }
                return
            }
            session = captureSession
            applyRepeatingRequest()
            runCatching { onCameraReady(this@ObserverCameraCapturer) }
            if (!capturing) {
                helper?.startListening(videoSink)
                capturing = true
                observer?.onCapturerStarted(true)
            }
        }

        override fun onConfigureFailed(captureSession: CameraCaptureSession) {
            runCatching { captureSession.close() }
            onLog("Не удалось настроить сеанс камеры")
            if (!capturing) {
                runCatching { observer?.onCapturerStarted(false) }
            }
        }
    }

    private val stateCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            if (disposed) {
                runCatching { camera.close() }
                return
            }
            device = camera
            val surface = previewSurface
            val handler = cameraHandler
            if (surface == null || handler == null) {
                reportError("Камера открыта без поверхности")
                return
            }
            runCatching {
                camera.createCaptureSession(listOf(surface), sessionCallback, handler)
            }.onFailure { reportError("Ошибка сеанса камеры: ${it.message}") }
        }

        override fun onDisconnected(camera: CameraDevice) {
            runCatching { camera.close() }
            reportError("Камера отключена")
        }

        override fun onError(camera: CameraDevice, error: Int) {
            runCatching { camera.close() }
            reportError("Ошибка камеры: $error")
        }
    }

    private fun applyRepeatingRequest() {
        val camera = device ?: return
        val captureSession = session ?: return
        val surface = previewSurface ?: return
        val handler = cameraHandler ?: return
        runCatching {
            val builder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(surface)
            builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
            targetFpsRange?.let { builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            currentCropRect()?.let { builder.set(CaptureRequest.SCALER_CROP_REGION, it) }
            builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposureEv)
            builder.set(CaptureRequest.CONTROL_AF_MODE, focusMode)
            val trigger = focusTrigger
            focusTrigger = CaptureRequest.CONTROL_AF_TRIGGER_IDLE
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, trigger)
            focusRegions?.let { regions ->
                builder.set(CaptureRequest.CONTROL_AF_REGIONS, regions)
                builder.set(CaptureRequest.CONTROL_AE_REGIONS, regions)
            }
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (torchOn) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
            )
            captureSession.setRepeatingRequest(builder.build(), null, handler)
        }.onFailure { onLog("Не удалось применить настройки камеры: ${it.message}") }
    }

    private fun currentCropRect(): Rect? {
        val array = sensorArray ?: return null
        val zoom = zoomLevel.coerceAtLeast(1f)
        val cropWidth = (array.width() / zoom).roundToInt().coerceIn(1, array.width())
        val cropHeight = (array.height() / zoom).roundToInt().coerceIn(1, array.height())
        val left = array.left + (array.width() - cropWidth) / 2
        val top = array.top + (array.height() - cropHeight) / 2
        return Rect(left, top, left + cropWidth, top + cropHeight)
    }

    private fun scheduleApplyControls() {
        val handler = cameraHandler ?: return
        applyControlsRunnable?.let { handler.removeCallbacks(it) }
        val runnable = Runnable { applyRepeatingRequest() }
        applyControlsRunnable = runnable
        handler.post(runnable)
    }

    /** Цифровой зум 1.0..[maxZoom]; изменения применяются к повторяющемуся CaptureRequest. */
    fun setZoom(level: Float) {
        zoomLevel = level.coerceIn(1f, maxDigitalZoom)
        scheduleApplyControls()
    }

    /** Компенсация экспозиции в шагах EV из [exposureRange]. */
    fun setExposureCompensation(ev: Int) {
        exposureEv = exposureRangeValue?.let { ev.coerceIn(it.first, it.last) } ?: 0
        scheduleApplyControls()
    }

    /** Автофокус по центру кадра. */
    fun requestAutoFocus() = focusAt(0.5f, 0.5f)

    /**
     * Фокус по тапу. [normalizedX]/[normalizedY] — координаты 0..1 в отображаемом
     * (уже повёрнутом) кадре, как их видит пользователь в предпросмотре.
     */
    fun focusAt(normalizedX: Float, normalizedY: Float) {
        val handler = cameraHandler ?: return
        handler.post {
            focusAtInternal(normalizedX.coerceIn(0f, 1f), normalizedY.coerceIn(0f, 1f))
        }
    }

    private fun focusAtInternal(normalizedX: Float, normalizedY: Float) {
        if (disposed) return
        val array = sensorArray ?: return
        val crop = currentCropRect() ?: array
        val (sensorX, sensorY) = displayToSensor(normalizedX, normalizedY)
        val centerX = (crop.left + sensorX * crop.width()).roundToInt()
            .coerceIn(crop.left, crop.right - 1)
        val centerY = (crop.top + sensorY * crop.height()).roundToInt()
            .coerceIn(crop.top, crop.bottom - 1)
        val regionSize = (minOf(crop.width(), crop.height()) / 8)
            .coerceAtLeast(20)
            .coerceAtMost(minOf(crop.width(), crop.height()))
        val left = (centerX - regionSize / 2).coerceIn(crop.left, crop.right - regionSize)
        val top = (centerY - regionSize / 2).coerceIn(crop.top, crop.bottom - regionSize)
        val rect = Rect(left, top, left + regionSize, top + regionSize)
        focusRegions = arrayOf(MeteringRectangle(rect, 1000))
        focusMode = CaptureRequest.CONTROL_AF_MODE_AUTO
        focusTrigger = CaptureRequest.CONTROL_AF_TRIGGER_START

        val handler = cameraHandler ?: return
        focusResetRunnable?.let { handler.removeCallbacks(it) }
        val reset = Runnable {
            focusRegions = null
            focusMode = defaultFocusMode
            focusTrigger = CaptureRequest.CONTROL_AF_TRIGGER_IDLE
            applyRepeatingRequest()
        }
        focusResetRunnable = reset
        handler.postDelayed(reset, 2_000)
        applyRepeatingRequest()
    }

    private fun displayToSensor(normalizedX: Float, normalizedY: Float): Pair<Float, Float> =
        when (lastFrameRotation) {
            90 -> normalizedY to (1f - normalizedX)
            180 -> (1f - normalizedX) to (1f - normalizedY)
            270 -> (1f - normalizedY) to normalizedX
            else -> normalizedX to normalizedY
        }

    /**
     * Включает/выключает фонарик в текущем сеансе камеры.
     * true — команда принята (камера уже используется этим захватом).
     */
    fun setTorch(on: Boolean): Boolean {
        torchOn = on
        val handler = cameraHandler
        if (handler == null || disposed) return false
        handler.post { if (session != null) applyRepeatingRequest() }
        return true
    }

    /**
     * Записывает короткий клип в [file]. [onFinished] вызывается с true, если файл записан.
     * Запись идёт через отдельный EglRenderer и не пересоздаёт сеанс камеры,
     * поэтому видео клиенту не прерывается.
     */
    fun recordClip(file: File, durationMs: Long, onFinished: (Boolean) -> Unit) {
        val handler = cameraHandler
        if (handler == null || disposed) {
            onFinished(false)
            return
        }
        handler.post { startClipInternal(file, durationMs, onFinished) }
    }

    private fun startClipInternal(file: File, durationMs: Long, onFinished: (Boolean) -> Unit) {
        val egl = eglContext
        if (disposed || device == null || session == null || mediaRecorder != null || egl == null) {
            onFinished(false)
            return
        }
        var recorder: MediaRecorder? = null
        var renderer: EglRenderer? = null
        try {
            recorder = MediaRecorder(appContext).apply {
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(file.absolutePath)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setVideoSize(captureWidth, captureHeight)
                setVideoFrameRate(15)
                setVideoEncodingBitRate(1_000_000)
                prepare()
            }
            val surface = recorder.surface
            renderer = EglRenderer("ObserverClip").apply {
                init(egl, EglBase.CONFIG_PLAIN, GlRectDrawer(), false)
                createEglSurface(surface)
            }
            mediaRecorder = recorder
            clipRecorderSurface = surface
            clipFile = file
            clipOnFinished = onFinished
            recorder.start()
            clipRenderer = renderer
            scheduleClipStop(durationMs)
        } catch (t: Throwable) {
            onLog("Не удалось начать запись: ${t.message}")
            clipRenderer = null
            runCatching { renderer?.releaseEglSurface(null) }
            runCatching { renderer?.release() }
            runCatching { recorder?.reset() }
            runCatching { recorder?.release() }
            runCatching { clipRecorderSurface?.release() }
            clipRecorderSurface = null
            mediaRecorder = null
            clipFile = null
            clipOnFinished = null
            onFinished(false)
        }
    }

    private fun scheduleClipStop(durationMs: Long) {
        val handler = cameraHandler ?: return
        val runnable = Runnable { finishClip(success = true) }
        clipStopRunnable = runnable
        handler.postDelayed(runnable, durationMs.coerceAtLeast(1_000))
    }

    private fun finishClip(success: Boolean) {
        clipStopRunnable?.let { cameraHandler?.removeCallbacks(it) }
        clipStopRunnable = null
        val recorder = mediaRecorder
        val renderer = clipRenderer
        val file = clipFile
        val callback = clipOnFinished
        mediaRecorder = null
        clipRenderer = null
        clipFile = null
        clipOnFinished = null
        if (recorder == null) {
            callback?.invoke(false)
            return
        }
        val stopped = success && runCatching { recorder.stop() }.isSuccess
        if (!stopped) runCatching { file?.delete() }
        runCatching { renderer?.releaseEglSurface(null) }
        runCatching { renderer?.release() }
        runCatching { clipRecorderSurface?.release() }
        clipRecorderSurface = null
        runCatching { recorder.reset() }
        runCatching { recorder.release() }
        callback?.invoke(stopped)
    }

    private fun reportError(message: String) {
        onLog(message)
        if (!capturing) {
            runCatching { observer?.onCapturerStarted(false) }
        }
    }

    override fun stopCapture() {
        capturing = false
        val handler = cameraHandler
        if (handler == null) {
            stopInternal()
            return
        }
        val done = CountDownLatch(1)
        val posted = handler.post {
            stopInternal()
            done.countDown()
        }
        if (posted) {
            runCatching { done.await(2, TimeUnit.SECONDS) }
        } else {
            stopInternal()
        }
    }

    private fun stopInternal() {
        val wasCapturing = capturing
        capturing = false
        focusResetRunnable?.let { cameraHandler?.removeCallbacks(it) }
        focusResetRunnable = null
        applyControlsRunnable?.let { cameraHandler?.removeCallbacks(it) }
        applyControlsRunnable = null
        stopActiveClip()
        motionDetector.reset()
        runCatching { session?.close() }
        session = null
        runCatching { device?.close() }
        device = null
        runCatching { previewSurface?.release() }
        previewSurface = null
        runCatching { helper?.stopListening() }
        if (wasCapturing) {
            runCatching { observer?.onCapturerStopped() }
        }
    }

    private fun stopActiveClip() {
        clipStopRunnable?.let { cameraHandler?.removeCallbacks(it) }
        clipStopRunnable = null
        val recorder = mediaRecorder
        val renderer = clipRenderer
        val file = clipFile
        val callback = clipOnFinished
        mediaRecorder = null
        clipRenderer = null
        clipFile = null
        clipOnFinished = null
        if (recorder == null) return
        val ok = runCatching { recorder.stop() }.isSuccess
        if (!ok) runCatching { file?.delete() }
        runCatching { renderer?.releaseEglSurface(null) }
        runCatching { renderer?.release() }
        runCatching { clipRecorderSurface?.release() }
        clipRecorderSurface = null
        runCatching { recorder.reset() }
        runCatching { recorder.release() }
        callback?.invoke(ok)
    }

    override fun changeCaptureFormat(width: Int, height: Int, fps: Int) {
        // Разрешение задаётся при старте захвата.
    }

    override fun dispose() {
        if (disposed) return
        disposed = true
        focusResetRunnable?.let { cameraHandler?.removeCallbacks(it) }
        focusResetRunnable = null
        applyControlsRunnable?.let { cameraHandler?.removeCallbacks(it) }
        applyControlsRunnable = null
        stopCapture()
        unregisterDisplayListener()
        clipRenderer?.let { runCatching { it.release() } }
        clipRenderer = null
        cameraThread?.quitSafely()
        cameraThread = null
        cameraHandler = null
        helper = null
        observer = null
    }

    override fun isScreencast(): Boolean = false
}
