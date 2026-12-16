package Code_SyS.videomonitor.media

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import android.view.WindowManager
import org.webrtc.CapturerObserver
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCapturer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Камера наблюдателя на Camera2. В отличие от Camera2Capturer из WebRTC,
 * позволяет включать фонарик в том же сеансе камеры (FLASH_MODE_TORCH),
 * поэтому фонарик работает одновременно с передачей видео.
 */
class ObserverCameraCapturer(
    context: Context,
    private val onLog: (String) -> Unit = {}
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

    @Volatile
    private var torchOn = false
    @Volatile
    private var capturing = false
    @Volatile
    private var disposed = false

    private val videoSink = VideoSink { frame -> observer?.onFrameCaptured(frame) }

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
        if (cameraHandler != null) return
        val thread = HandlerThread("ObserverCamera").apply { start() }
        cameraThread = thread
        val handler = Handler(thread.looper)
        cameraHandler = handler
        handler.post { openCameraInternal() }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraInternal() {
        if (disposed) return
        try {
            val cm = cameraManager ?: error("Служба камеры недоступна")
            val ids = cm.cameraIdList.toList()
            if (ids.isEmpty()) error("Камера не найдена")
            val idsWithChars = ids.map { it to cm.getCameraCharacteristics(it) }
            val (id, chars) = idsWithChars.firstOrNull {
                it.second.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: idsWithChars.first()

            sensorOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            frontFacing = chars.get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_FRONT

            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                ?: error("Нет данных о размерах кадра")
            val sizes = map.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
            val chosen = pickSize(sizes)
            val textureHelper = helper ?: error("SurfaceTextureHelper не инициализирован")
            textureHelper.setTextureSize(chosen.width, chosen.height)
            textureHelper.setFrameRotation(frameRotation())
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
        return limited.minByOrNull { abs(it.width.toLong() * it.height - target) }
            ?: Size(requestedWidth, requestedHeight)
    }

    private fun frameRotation(): Int {
        val displayRotation = runCatching {
            appContext.getSystemService(WindowManager::class.java)?.defaultDisplay?.rotation
        }.getOrNull() ?: Surface.ROTATION_0
        val deviceOrientation = when (displayRotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return if (frontFacing) {
            (sensorOrientation + deviceOrientation) % 360
        } else {
            (sensorOrientation - deviceOrientation + 360) % 360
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
                camera.createCaptureSession(
                    listOf(surface),
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(captureSession: CameraCaptureSession) {
                            if (disposed || device == null) {
                                runCatching { captureSession.close() }
                                return
                            }
                            session = captureSession
                            applyRepeatingRequest()
                            helper?.startListening(videoSink)
                            capturing = true
                            observer?.onCapturerStarted(true)
                        }

                        override fun onConfigureFailed(captureSession: CameraCaptureSession) {
                            reportError("Не удалось настроить сеанс камеры")
                        }
                    },
                    handler
                )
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
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (torchOn) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
            )
            captureSession.setRepeatingRequest(builder.build(), null, handler)
        }.onFailure { onLog("Не удалось применить настройки камеры: ${it.message}") }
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

    override fun changeCaptureFormat(width: Int, height: Int, fps: Int) {
        // Разрешение задаётся при старте захвата.
    }

    override fun dispose() {
        if (disposed) return
        disposed = true
        stopCapture()
        cameraThread?.quitSafely()
        cameraThread = null
        cameraHandler = null
        helper = null
        observer = null
    }

    override fun isScreencast(): Boolean = false
}
