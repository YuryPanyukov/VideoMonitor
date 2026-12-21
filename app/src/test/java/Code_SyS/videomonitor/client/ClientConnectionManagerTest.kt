package Code_SyS.videomonitor.client

import Code_SyS.videomonitor.network.SignalingClient
import Code_SyS.videomonitor.network.SignalingServer
import Code_SyS.videomonitor.protocol.ConnectionInfo
import Code_SyS.videomonitor.protocol.MsgType
import Code_SyS.videomonitor.session.BackoffPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ClientConnectionManagerTest {

    private val token = "550e8400-e29b-41d4-a716-446655440000"
    private lateinit var server: SignalingServer
    private var port: Int = 0
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        runBlocking {
            server = SignalingServer(expectedToken = token, host = "127.0.0.1")
            port = server.start()
        }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.stop()
    }

    private fun info() = ConnectionInfo("127.0.0.1", port, token)

    private fun fastPolicy() = BackoffPolicy(initialMs = 20, maxMs = 40, maxAttempts = 3)

    @Test
    fun connect_reachesConnected_andForwardsServerMessages() = runBlocking {
        val manager = ClientConnectionManager(scope, ::fastPolicy, pingIntervalMs = 50)
        try {
            manager.connect(info())
            val connected = withTimeout(5_000) {
                manager.state.first { it is ClientState.Connected }
            } as ClientState.Connected
            assertEquals("1", connected.serverVersion)
            assertTrue(connected.deviceName.isNotBlank())

            val deferred = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeout(5_000) {
                    manager.messages.first { it.type == MsgType.BATTERY }
                }
            }
            withTimeout(5_000) {
                server.send(MsgType.BATTERY, mapOf("percent" to "88", "charging" to "true"))
            }
            val msg = deferred.await()
            assertEquals("88", msg.payload["percent"])
        } finally {
            manager.disconnect()
        }
    }

    @Test
    fun disconnect_movesToIdle() = runBlocking {
        val manager = ClientConnectionManager(scope, ::fastPolicy, pingIntervalMs = 50)
        manager.connect(info())
        withTimeout(5_000) { manager.state.first { it is ClientState.Connected } }
        manager.disconnect()
        withTimeout(5_000) { manager.state.first { it is ClientState.Idle } }
        assertEquals(ClientState.Idle, manager.state.value)
    }

    @Test
    fun connectFailure_retriesAndEndsInError() = runBlocking {
        val deadInfo = ConnectionInfo("127.0.0.1", 1, token)
        val manager = ClientConnectionManager(scope, ::fastPolicy, pingIntervalMs = 50)
        try {
            manager.connect(deadInfo)
            val error = withTimeout(10_000) {
                manager.state.first { it is ClientState.Error }
            } as ClientState.Error
            assertEquals(deadInfo, error.info)
            assertTrue(error.message.isNotBlank())
        } finally {
            manager.disconnect()
        }
    }

    @Test
    fun wrongToken_stopsWithPermanentError() = runBlocking {
        val badInfo = ConnectionInfo("127.0.0.1", port, "00000000-0000-0000-0000-000000000000")
        val manager = ClientConnectionManager(scope, ::fastPolicy, pingIntervalMs = 50)
        try {
            manager.connect(badInfo)
            val error = withTimeout(5_000) {
                manager.state.first { it is ClientState.Error }
            } as ClientState.Error
            assertTrue(error.message.contains("QR", ignoreCase = true))
            assertEquals(badInfo, error.info)
        } finally {
            manager.disconnect()
        }
    }

    @Test
    fun busy_stopsWithPermanentError() = runBlocking {
        val first = SignalingClient()
        val manager = ClientConnectionManager(scope, ::fastPolicy, pingIntervalMs = 50)
        try {
            first.connect(info())
            manager.connect(info())
            val error = withTimeout(5_000) {
                manager.state.first { it is ClientState.Error }
            } as ClientState.Error
            assertTrue(error.message.contains("занят", ignoreCase = true))
        } finally {
            manager.disconnect()
            first.close()
        }
    }

    @Test
    fun serverDrop_triggersAutomaticReconnect() = runBlocking {
        val manager = ClientConnectionManager(scope, ::fastPolicy, pingIntervalMs = 50)
        try {
            manager.connect(info())
            withTimeout(5_000) { manager.state.first { it is ClientState.Connected } }
            server.stop()
            // после обрыва состояние должно уйти в переподключение (или ошибку, если не успело)
            val state = withTimeout(5_000) {
                manager.state.first { it is ClientState.Reconnecting || it is ClientState.Error }
            }
            assertTrue(state is ClientState.Reconnecting || state is ClientState.Error)
        } finally {
            manager.disconnect()
        }
    }
}
