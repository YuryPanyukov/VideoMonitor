package Code_SyS.videomonitor.client

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaAutoRestartTest {

    @Test
    fun doesNotRestartBeforeUserStartsMedia() {
        val auto = MediaAutoRestart()
        assertFalse(auto.onState(isConnected = true))
        assertFalse(auto.onState(isConnected = false))
        assertFalse(auto.onState(isConnected = true))
    }

    @Test
    fun restartsOnceAfterReconnectWhenMediaWasStarted() {
        val auto = MediaAutoRestart()
        assertFalse(auto.onState(isConnected = true))
        auto.userStart()
        assertFalse(auto.onState(isConnected = true))
        assertFalse(auto.onState(isConnected = false))
        assertTrue(auto.onState(isConnected = true))
        assertFalse(auto.onState(isConnected = true))
    }

    @Test
    fun doesNotRestartAfterUserStopsMedia() {
        val auto = MediaAutoRestart()
        auto.userStart()
        auto.onState(isConnected = true)
        auto.userStop()
        auto.onState(isConnected = false)
        assertFalse(auto.onState(isConnected = true))
    }

    @Test
    fun newConnectionResetsMediaIntent() {
        val auto = MediaAutoRestart()
        auto.onState(isConnected = true)
        auto.userStart()
        auto.onState(isConnected = false)
        auto.newConnection()
        assertFalse(auto.onState(isConnected = true))
    }
}
