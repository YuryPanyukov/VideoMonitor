package Code_SyS.videomonitor.session

import Code_SyS.videomonitor.observer.ObserverSessionManager
import Code_SyS.videomonitor.observer.SessionState
import Code_SyS.videomonitor.protocol.ConnectionInfo
import Code_SyS.videomonitor.media.AudioLevelParser
import Code_SyS.videomonitor.observer.BatteryInfo
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackoffPolicyTest {

    @Test
    fun delays_growExponentiallyAndCap() {
        val policy = BackoffPolicy(initialMs = 1000, maxMs = 30000, maxAttempts = 5)
        assertEquals(1000L, policy.delayForFailure(1))
        assertEquals(2000L, policy.delayForFailure(2))
        assertEquals(4000L, policy.delayForFailure(3))
        assertEquals(8000L, policy.delayForFailure(4))
        assertEquals(16000L, policy.delayForFailure(5))
        assertEquals(30000L, policy.delayForFailure(6))
        assertEquals(30000L, policy.delayForFailure(10))
    }

    @Test
    fun retryLimit_fiveFailures() {
        val policy = BackoffPolicy()
        assertTrue(policy.canRetry(0))
        assertTrue(policy.canRetry(4))
        assertFalse(policy.canRetry(5))
        assertFalse(policy.canRetry(6))
    }
}

class PingTrackerTest {

    @Test
    fun twoUnansweredPings_meansDead() {
        val tracker = PingTracker(maxUnanswered = 2)
        assertFalse(tracker.onPingSent())
        assertFalse(tracker.isDead)
        assertTrue(tracker.onPingSent())
        assertTrue(tracker.isDead)
    }

    @Test
    fun pong_resetsUnanswered() {
        val tracker = PingTracker(maxUnanswered = 2)
        tracker.onPingSent()
        tracker.onPong()
        assertFalse(tracker.isDead)
        assertFalse(tracker.onPingSent())
        assertFalse(tracker.isDead)
    }
}

class VolumeAnalyzerTest {

    @Test
    fun smoothing_preventsSingleSpikeAlert() {
        val analyzer = VolumeAnalyzer(windowSize = 3, cooldownMs = 10_000)
        assertFalse(analyzer.sample(0.0, threshold = 0.15, nowMs = 0))
        assertFalse(analyzer.sample(0.0, threshold = 0.15, nowMs = 100))
        // один громкий отсчёт при пустом окне: среднее (0+0+0.9)/3 = 0.3 -> срабатывает,
        // поэтому проверяем окно с уже заполненной тишиной
        val filled = VolumeAnalyzer(windowSize = 5, cooldownMs = 10_000)
        repeat(4) { filled.sample(0.0, threshold = 0.25, nowMs = it * 100L) }
        assertFalse(filled.sample(0.9, threshold = 0.25, nowMs = 400))
    }

    @Test
    fun sustainedLoudSound_triggersAlert() {
        val analyzer = VolumeAnalyzer(windowSize = 3, cooldownMs = 10_000)
        assertFalse(analyzer.sample(0.3, threshold = 0.15, nowMs = 0))
        assertFalse(analyzer.sample(0.3, threshold = 0.15, nowMs = 100))
        assertTrue(analyzer.sample(0.3, threshold = 0.15, nowMs = 200))
        assertFalse(analyzer.sample(0.05, threshold = 0.15, nowMs = 300))
    }

    @Test
    fun cooldown_suppressesRepeatAlerts() {
        val analyzer = VolumeAnalyzer(windowSize = 1, cooldownMs = 10_000)
        assertTrue(analyzer.sample(0.5, threshold = 0.15, nowMs = 1000))
        assertFalse(analyzer.sample(0.5, threshold = 0.15, nowMs = 5000))
        assertFalse(analyzer.sample(0.5, threshold = 0.15, nowMs = 10999))
        assertTrue(analyzer.sample(0.5, threshold = 0.15, nowMs = 11000))
    }

    @Test
    fun belowThreshold_neverAlerts() {
        val analyzer = VolumeAnalyzer(windowSize = 1, cooldownMs = 10_000)
        assertFalse(analyzer.sample(0.1, threshold = 0.15, nowMs = 0))
        assertFalse(analyzer.sample(0.14999, threshold = 0.15, nowMs = 1000))
    }

    @Test
    fun reset_clearsWindowAndCooldown() {
        val analyzer = VolumeAnalyzer(windowSize = 1, cooldownMs = 10_000)
        assertTrue(analyzer.sample(0.5, threshold = 0.15, nowMs = 0))
        analyzer.reset()
        assertTrue(analyzer.sample(0.5, threshold = 0.15, nowMs = 10))
    }
}

class SessionStateTest {

    private val info = ConnectionInfo("192.168.1.2", 5000, "550e8400-e29b-41d4-a716-446655440000")

    @Test
    fun stateTransitions_lifecycle() {
        ObserverSessionManager.resetForTest()
        assertEquals(SessionState.Idle, ObserverSessionManager.state.value)

        ObserverSessionManager.onSessionStarted(info)
        assertEquals(SessionState.Waiting(info), ObserverSessionManager.state.value)

        ObserverSessionManager.onClientConnected("192.168.1.5")
        assertEquals(
            SessionState.ClientConnected(info, "192.168.1.5"),
            ObserverSessionManager.state.value
        )

        ObserverSessionManager.onClientDisconnected()
        assertEquals(SessionState.Waiting(info), ObserverSessionManager.state.value)

        ObserverSessionManager.onSessionStopped()
        assertEquals(SessionState.Idle, ObserverSessionManager.state.value)
    }

    @Test
    fun clientConnected_ignoredWhenIdle() {
        ObserverSessionManager.resetForTest()
        ObserverSessionManager.onClientConnected("1.2.3.4")
        assertEquals(SessionState.Idle, ObserverSessionManager.state.value)
    }

    @Test
    fun errorState_thenStopped() {
        ObserverSessionManager.resetForTest()
        ObserverSessionManager.onError("Нет Wi-Fi")
        assertEquals(SessionState.Error("Нет Wi-Fi"), ObserverSessionManager.state.value)
        ObserverSessionManager.onSessionStopped()
        assertEquals(SessionState.Idle, ObserverSessionManager.state.value)
    }

    @Test
    fun clientApproval_approvedByUser() = runBlocking {
        ObserverSessionManager.resetForTest()
        val result = async {
            ObserverSessionManager.requestClientApproval("192.168.1.7", timeoutMs = 5_000)
        }
        withTimeout(2_000) {
            ObserverSessionManager.pendingClient.first { it == "192.168.1.7" }
        }
        ObserverSessionManager.approvePendingClient()
        assertTrue(result.await())
        assertNull(ObserverSessionManager.pendingClient.value)
    }

    @Test
    fun clientApproval_rejectedByUser() = runBlocking {
        ObserverSessionManager.resetForTest()
        val result = async {
            ObserverSessionManager.requestClientApproval("192.168.1.8", timeoutMs = 5_000)
        }
        withTimeout(2_000) {
            ObserverSessionManager.pendingClient.first { it == "192.168.1.8" }
        }
        ObserverSessionManager.rejectPendingClient()
        assertFalse(result.await())
        assertNull(ObserverSessionManager.pendingClient.value)
    }

    @Test
    fun clientApproval_timesOutWithoutDecision() = runBlocking {
        ObserverSessionManager.resetForTest()
        assertFalse(ObserverSessionManager.requestClientApproval("192.168.1.9", timeoutMs = 50))
        assertNull(ObserverSessionManager.pendingClient.value)
    }
}

class AudioLevelParserTest {

    @Test
    fun extractsAudioLevelFromAudioMediaSource() {
        val level = AudioLevelParser.extract(
            type = "media-source",
            members = mapOf("kind" to "audio", "audioLevel" to 0.42)
        )
        assertEquals(0.42, level!!, 1e-9)
    }

    @Test
    fun ignoresVideoAndNonSourceTypes() {
        assertNull(AudioLevelParser.extract("media-source", mapOf("kind" to "video", "audioLevel" to 0.4)))
        assertNull(AudioLevelParser.extract("outbound-rtp", mapOf("kind" to "audio", "audioLevel" to 0.4)))
        assertNull(AudioLevelParser.extract("media-source", mapOf("kind" to "audio")))
    }

    @Test
    fun acceptsNumericTypesAndClamps() {
        assertEquals(0.5, AudioLevelParser.extract("media-source", mapOf("kind" to "audio", "audioLevel" to 0.5f))!!, 1e-9)
        assertEquals(1.0, AudioLevelParser.extract("media-source", mapOf("kind" to "audio", "audioLevel" to 3.0))!!, 1e-9)
        assertEquals(0.0, AudioLevelParser.extract("media-source", mapOf("kind" to "audio", "audioLevel" to -1.0))!!, 1e-9)
    }
}

class BatteryInfoTest {

    @Test
    fun percentCalculation() {
        assertEquals(50, BatteryInfo.percent(50, 100))
        assertEquals(0, BatteryInfo.percent(0, 100))
        assertEquals(100, BatteryInfo.percent(100, 100))
        assertNull(BatteryInfo.percent(50, 0))
        assertNull(BatteryInfo.percent(-1, 100))
        assertEquals(42, BatteryInfo.percent(42, 100))
        assertEquals(100, BatteryInfo.percent(200, 100))
    }

    @Test
    fun chargingStatus() {
        assertTrue(BatteryInfo.isCharging(android.os.BatteryManager.BATTERY_STATUS_CHARGING))
        assertTrue(BatteryInfo.isCharging(android.os.BatteryManager.BATTERY_STATUS_FULL))
        assertFalse(BatteryInfo.isCharging(android.os.BatteryManager.BATTERY_STATUS_DISCHARGING))
        assertFalse(BatteryInfo.isCharging(android.os.BatteryManager.BATTERY_STATUS_NOT_CHARGING))
    }
}
