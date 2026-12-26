package Code_SyS.videomonitor.media

/**
 * Чистая математика ориентации кадров камеры наблюдателя (Android-free, покрыта тестами).
 *
 * Camera2/SurfaceTexture уже применяет SENSOR_ORIENTATION и зеркалирование фронтальной
 * камеры к OES-текстуре. Поэтому [ObserverCameraCapturer] в `transformFrame()`:
 *  1) отменяет в матрице текстуры OS-поворот ([textureUndoRotation]) и зеркало ([undoFrontMirror]);
 *  2) передаёт итоговый поворот ([frameRotation]) в метаданных `VideoFrame.rotation`.
 *
 * Если повторить sensorOrientation ещё и в `VideoFrame.rotation` без отмены в матрице,
 * поворот применится дважды и картинка перестанет совпадать с положением телефона.
 *
 * Контракт закреплён тестами `CameraOrientationTest` и правилом в AGENTS.md
 * «Камера и ориентация кадров».
 */
object CameraFrameTransform {

    /** Приводит угол к диапазону 0..359. */
    fun normalizeRotation(degrees: Int): Int {
        val normalized = degrees % 360
        return if (normalized < 0) normalized + 360 else normalized
    }

    /**
     * Итоговый поворот кадра для `VideoFrame.rotation`.
     * Для задней камеры поправка на поворот экрана вычитается, для фронтальной — прибавляется
     * (как в WebRTC `Camera2Session.getFrameOrientation()`).
     */
    fun frameRotation(
        sensorOrientation: Int,
        frontFacing: Boolean,
        displayRotationDegrees: Int
    ): Int {
        val sensor = normalizeRotation(sensorOrientation)
        val display = normalizeRotation(displayRotationDegrees)
        val displayDelta = if (frontFacing) display else (360 - display) % 360
        return (sensor + displayDelta) % 360
    }

    /** Поворот, который нужно снять с матрицы текстуры (Camera2 уже применил sensorOrientation). */
    fun textureUndoRotation(sensorOrientation: Int): Float =
        -normalizeRotation(sensorOrientation).toFloat()

    /** Нужно ли отменить зеркалирование фронтальной камеры в матрице текстуры. */
    fun undoFrontMirror(frontFacing: Boolean): Boolean = frontFacing

    /**
     * Перевод нормализованных координат тапа (0..1 в отображаемом кадре) в координаты
     * сенсора с учётом итогового поворота [frameRotation].
     */
    fun displayToSensor(
        normalizedX: Float,
        normalizedY: Float,
        frameRotation: Int
    ): Pair<Float, Float> = when (normalizeRotation(frameRotation)) {
        90 -> normalizedY to (1f - normalizedX)
        180 -> (1f - normalizedX) to (1f - normalizedY)
        270 -> (1f - normalizedY) to normalizedX
        else -> normalizedX to normalizedY
    }

    /**
     * Пропорции кадра для контейнера предпросмотра с учётом поворота.
     * Для поворотов 90/270 ширина и высота меняются местами.
     */
    fun aspectRatio(width: Int, height: Int, frameRotation: Int): Float {
        if (width <= 0 || height <= 0) return 0f
        val rotation = normalizeRotation(frameRotation)
        return if (rotation == 90 || rotation == 270) {
            height.toFloat() / width.toFloat()
        } else {
            width.toFloat() / height.toFloat()
        }
    }
}
