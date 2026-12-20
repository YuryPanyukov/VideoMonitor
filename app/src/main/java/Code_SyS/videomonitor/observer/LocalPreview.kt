package Code_SyS.videomonitor.observer

import Code_SyS.videomonitor.media.CameraOption
import kotlinx.coroutines.flow.MutableStateFlow
import org.webrtc.EglBase
import org.webrtc.VideoSink

/**
 * Связь экрана наблюдателя с сервисом для локального просмотра камеры.
 * Сервис отдаёт кадры в [sink], когда [visible] = true,
 * а экран показывает список камер и выбранную камеру.
 */
object LocalPreview {
    val visible = MutableStateFlow(false)
    val cameras = MutableStateFlow<List<CameraOption>>(emptyList())
    val selectedCameraId = MutableStateFlow("")

    /** Фонарик во время локального предпросмотра (управляется с экрана наблюдателя). */
    val torchOn = MutableStateFlow(false)

    @Volatile
    var sink: VideoSink? = null

    private val eglLock = Any()
    @Volatile
    private var sharedEgl: EglBase? = null

    /**
     * Общий корневой EGL-контекст для локального предпросмотра.
     * Кадры камеры приходят как OES-текстуры из SurfaceTextureHelper. Рендерер
     * может нарисовать такую текстуру, только если его EGL-контекст находится в
     * той же группе sharing, что и контекст SurfaceTextureHelper (и кодировщика).
     * Поэтому и сервис, и экран наблюдателя берут контекст отсюда.
     * Живёт до конца процесса и не освобождается при остановке предпросмотра.
     */
    fun sharedEglBase(): EglBase {
        sharedEgl?.let { return it }
        synchronized(eglLock) {
            sharedEgl?.let { return it }
            val created = EglBase.create()
            sharedEgl = created
            return created
        }
    }
}
