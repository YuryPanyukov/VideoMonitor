package Code_SyS.videomonitor.observer

import Code_SyS.videomonitor.media.CameraOption
import kotlinx.coroutines.flow.MutableStateFlow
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

    @Volatile
    var sink: VideoSink? = null
}
