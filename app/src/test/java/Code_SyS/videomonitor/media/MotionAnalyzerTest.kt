package Code_SyS.videomonitor.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionAnalyzerTest {

    private fun grid(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    @Test
    fun firstGrid_setsBaselineWithoutAlert() {
        val analyzer = MotionAnalyzer()
        assertFalse(analyzer.onGrid(grid(10, 10, 10, 10), nowMs = 0))
    }

    @Test
    fun identicalGrids_noAlert() {
        val analyzer = MotionAnalyzer()
        val g = grid(10, 20, 30, 40)
        assertFalse(analyzer.onGrid(g, nowMs = 0))
        assertFalse(analyzer.onGrid(g, nowMs = 1_000))
    }

    @Test
    fun largeChange_triggersAlert() {
        val analyzer = MotionAnalyzer(pixelDelta = 25, minChangedFraction = 0.3)
        assertFalse(analyzer.onGrid(grid(10, 10, 10, 10), nowMs = 0))
        // изменение 2 из 4 клеток (50%) > 30%
        assertTrue(analyzer.onGrid(grid(10, 10, 200, 200), nowMs = 1_000))
    }

    @Test
    fun smallChange_doesNotAlert() {
        val analyzer = MotionAnalyzer(pixelDelta = 25, minChangedFraction = 0.3)
        assertFalse(analyzer.onGrid(grid(10, 10, 10, 10), nowMs = 0))
        // изменение 1 из 4 клеток (25%) < 30%
        assertFalse(analyzer.onGrid(grid(200, 10, 10, 10), nowMs = 1_000))
    }

    @Test
    fun cooldown_suppressesRepeatAlerts() {
        val analyzer = MotionAnalyzer(pixelDelta = 25, minChangedFraction = 0.25, cooldownMs = 5_000)
        assertFalse(analyzer.onGrid(grid(10, 10, 10, 10), nowMs = 0))
        assertTrue(analyzer.onGrid(grid(200, 200, 200, 200), nowMs = 1_000))
        assertFalse(analyzer.onGrid(grid(10, 10, 10, 10), nowMs = 2_000))
        assertTrue(analyzer.onGrid(grid(200, 200, 200, 200), nowMs = 6_000))
    }

    @Test
    fun reset_clearsBaseline() {
        val analyzer = MotionAnalyzer(pixelDelta = 25, minChangedFraction = 0.25, cooldownMs = 5_000)
        analyzer.onGrid(grid(10, 10, 10, 10), nowMs = 0)
        analyzer.onGrid(grid(200, 200, 200, 200), nowMs = 1_000)
        analyzer.reset()
        // после сброса первый кадр — только базовый
        assertFalse(analyzer.onGrid(grid(10, 10, 10, 10), nowMs = 1_100))
    }
}
