package Code_SyS.videomonitor.media

import org.webrtc.VideoFrame

/**
 * Детектор движения по кадрам WebRTC: берёт яркость (Y) из кадра,
 * усредняет её по небольшой сетке и сравнивает с предыдущим кадром.
 */
class MotionDetector(
    private val gridWidth: Int = 32,
    private val gridHeight: Int = 24,
    private val minSampleIntervalMs: Long = 120,
    private val analyzer: MotionAnalyzer = MotionAnalyzer()
) {
    private var lastSampleAt = Long.MIN_VALUE

    @Synchronized
    fun onFrame(frame: VideoFrame, nowMs: Long): Boolean {
        if (lastSampleAt != Long.MIN_VALUE && nowMs - lastSampleAt < minSampleIntervalMs) return false
        lastSampleAt = nowMs
        val buffer = frame.buffer
        val i420 = if (buffer is VideoFrame.I420Buffer) {
            buffer
        } else {
            runCatching { buffer.toI420() }.getOrNull() ?: return false
        }
        return try {
            analyzer.onGrid(sampleGrid(i420), nowMs)
        } catch (_: Throwable) {
            false
        } finally {
            if (i420 !== buffer) runCatching { i420.release() }
        }
    }

    fun reset() {
        lastSampleAt = Long.MIN_VALUE
        analyzer.reset()
    }

    private fun sampleGrid(buffer: VideoFrame.I420Buffer): ByteArray {
        val width = buffer.width
        val height = buffer.height
        if (width <= 0 || height <= 0) return ByteArray(0)
        val stride = buffer.strideY
        val data = buffer.dataY
        val grid = ByteArray(gridWidth * gridHeight)
        for (gy in 0 until gridHeight) {
            val y0 = gy * height / gridHeight
            val y1 = ((gy + 1) * height / gridHeight).coerceAtLeast(y0 + 1).coerceAtMost(height)
            for (gx in 0 until gridWidth) {
                val x0 = gx * width / gridWidth
                val x1 = ((gx + 1) * width / gridWidth).coerceAtLeast(x0 + 1).coerceAtMost(width)
                var sum = 0
                var count = 0
                var y = y0
                while (y < y1) {
                    var x = x0
                    while (x < x1) {
                        sum += data.get(y * stride + x).toInt() and 0xFF
                        count++
                        x++
                    }
                    y++
                }
                grid[gy * gridWidth + gx] = (sum / count.coerceAtLeast(1)).toByte()
            }
        }
        return grid
    }
}
