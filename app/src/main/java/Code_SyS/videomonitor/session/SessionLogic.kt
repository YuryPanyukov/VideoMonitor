package Code_SyS.videomonitor.session

/**
 * Политика автопереподключения клиента:
 * 1s, 2s, 4s, 8s, 16s ... с потолком maxMs; после maxAttempts неудач — сдаёмся.
 */
class BackoffPolicy(
    private val initialMs: Long = 1_000,
    private val maxMs: Long = 30_000,
    private val maxAttempts: Int = 5
) {
    fun delayForFailure(failures: Int): Long {
        if (failures <= 0) return 0
        val shift = (failures - 1).coerceAtMost(20)
        val raw = initialMs shl shift
        return if (raw <= 0) maxMs else raw.coerceAtMost(maxMs)
    }

    fun canRetry(failures: Int): Boolean = failures < maxAttempts

    val attemptLimit: Int get() = maxAttempts
}

/**
 * Считает Ping без Pong. Начиная с maxUnanswered подряд — соединение мёртвое.
 */
class PingTracker(private val maxUnanswered: Int = 2) {
    private var unanswered = 0

    val isDead: Boolean get() = unanswered >= maxUnanswered

    /** Возвращает true, если после этого Ping соединение считается мёртвым. */
    fun onPingSent(): Boolean {
        unanswered++
        return isDead
    }

    fun onPong() {
        unanswered = 0
    }

    fun reset() {
        unanswered = 0
    }
}

/**
 * Сглаживает уровень громкости скользящим средним и решает, нужно ли отправить ALERT.
 * Уровень — линейная амплитуда 0..1 (как audioLevel из WebRTC stats).
 */
class VolumeAnalyzer(
    private val windowSize: Int = 5,
    private val cooldownMs: Long = 10_000
) {
    private val window = ArrayDeque<Double>()
    private var lastAlertAt: Long? = null

    @Synchronized
    fun sample(level: Double, threshold: Double, nowMs: Long): Boolean {
        val clamped = level.coerceIn(0.0, 1.0)
        window.addLast(clamped)
        while (window.size > windowSize) window.removeFirst()
        if (window.size < windowSize) return false
        val smoothed = window.average()
        if (smoothed <= threshold) return false
        val last = lastAlertAt
        if (last != null && nowMs - last < cooldownMs) return false
        lastAlertAt = nowMs
        return true
    }

    @Synchronized
    fun reset() {
        window.clear()
        lastAlertAt = null
    }
}
