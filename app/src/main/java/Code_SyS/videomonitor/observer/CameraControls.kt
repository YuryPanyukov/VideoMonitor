package Code_SyS.videomonitor.observer

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Общее состояние и команды управления камерой наблюдателя.
 *
 * Экран наблюдателя управляет зумом, экспозицией и фокусом, а сервис применяет
 * команды к активному захвату — предпросмотру или медиа-сессии. Поэтому изменения
 * сразу попадают и в локальный предпросмотр, и в поток клиента.
 */
object CameraControls {
    private val _zoom = MutableStateFlow(1f)
    val zoom: StateFlow<Float> = _zoom.asStateFlow()

    private val _maxZoom = MutableStateFlow(1f)
    val maxZoom: StateFlow<Float> = _maxZoom.asStateFlow()

    private val _exposure = MutableStateFlow(0)
    val exposure: StateFlow<Int> = _exposure.asStateFlow()

    private val _exposureRange = MutableStateFlow<IntRange?>(null)
    val exposureRange: StateFlow<IntRange?> = _exposureRange.asStateFlow()

    /** Нормализованная точка последнего тапа по кадру — для отрисовки кольца фокуса. */
    private val _focusPoint = MutableStateFlow<Pair<Float, Float>?>(null)
    val focusPoint: StateFlow<Pair<Float, Float>?> = _focusPoint.asStateFlow()

    private val _focusRequests = MutableSharedFlow<Pair<Float, Float>>(extraBufferCapacity = 8)
    val focusRequests: SharedFlow<Pair<Float, Float>> = _focusRequests.asSharedFlow()

    fun setZoom(value: Float) {
        _zoom.value = value.coerceIn(1f, _maxZoom.value.coerceAtLeast(1f))
    }

    fun setExposure(value: Int) {
        _exposure.value = _exposureRange.value?.let { value.coerceIn(it.first, it.last) } ?: 0
    }

    fun requestFocus(normalizedX: Float, normalizedY: Float) {
        val point = normalizedX.coerceIn(0f, 1f) to normalizedY.coerceIn(0f, 1f)
        _focusPoint.value = point
        _focusRequests.tryEmit(point)
    }

    fun clearFocusPoint() {
        _focusPoint.value = null
    }

    /** Обновляет пределы после открытия камеры; текущие значения зажимаются в новые границы. */
    fun updateLimits(maxZoom: Float, exposureRange: IntRange?) {
        _maxZoom.value = maxZoom.coerceAtLeast(1f)
        _exposureRange.value = exposureRange
        _zoom.value = _zoom.value.coerceIn(1f, _maxZoom.value)
        _exposure.value = exposureRange?.let { _exposure.value.coerceIn(it.first, it.last) } ?: 0
    }

    /** При смене камеры сбрасываем зум и экспозицию: у разных модулей разные диапазоны. */
    fun resetForCameraChange() {
        _zoom.value = 1f
        _exposure.value = 0
        _focusPoint.value = null
    }
}
