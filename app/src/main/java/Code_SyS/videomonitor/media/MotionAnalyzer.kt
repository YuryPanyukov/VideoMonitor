package Code_SyS.videomonitor.media

import kotlin.math.abs

/**
 * Сравнивает сетку яркости кадров и сообщает, когда изменилась заметная часть кадра.
 * Не зависит от Android, поэтому логику легко проверить тестами.
 */
class MotionAnalyzer(
    private val pixelDelta: Int = 25,
    private val minChangedFraction: Double = 0.08,
    private val cooldownMs: Long = 15_000
) {
    private var previous: ByteArray? = null
    private var lastAlertAt: Long? = null

    @Synchronized
    fun onGrid(grid: ByteArray, nowMs: Long): Boolean {
        val prev = previous
        previous = grid.copyOf()
        if (grid.isEmpty() || prev == null || prev.size != grid.size) return false
        var changed = 0
        for (i in grid.indices) {
            if (abs((grid[i].toInt() and 0xFF) - (prev[i].toInt() and 0xFF)) > pixelDelta) {
                changed++
            }
        }
        if (changed.toDouble() / grid.size < minChangedFraction) return false
        val last = lastAlertAt
        if (last != null && nowMs - last < cooldownMs) return false
        lastAlertAt = nowMs
        return true
    }

    @Synchronized
    fun reset() {
        previous = null
        lastAlertAt = null
    }
}
