package Code_SyS.videomonitor.network

import Code_SyS.videomonitor.protocol.CloseReasons
import Code_SyS.videomonitor.protocol.ConnectionInfo
import Code_SyS.videomonitor.protocol.Envelope
import Code_SyS.videomonitor.protocol.MsgType
import Code_SyS.videomonitor.protocol.Protocol
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.url
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readReason
import io.ktor.websocket.readText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class SignalingTest {

    private val token = "550e8400-e29b-41d4-a716-446655440000"
    private lateinit var server: SignalingServer
    private var port: Int = 0

    @Before
    fun setUp() {
        runBlocking {
            server = SignalingServer(expectedToken = token, host = "127.0.0.1")
            port = server.start()
        }
    }

    @After
    fun tearDown() {
        server.stop()
    }

    private fun info(t: String = token) = ConnectionInfo("127.0.0.1", port, t)

    @Test
    fun server_startsOnRandomPort_andAnswersHealthCheck() = runBlocking {
        assertTrue(port in 1..65535)
        val body = java.net.URL("http://127.0.0.1:$port/health").readText()
        assertEquals("ok", body)
    }

    @Test
    fun validClient_connects_andReceivesHelloAck() = runBlocking {
        val serverEvents = async { withTimeout(5000) { server.events.first { it is ServerEvent.ClientConnected } } }
        val client = SignalingClient()
        try {
            val session = client.connect(info())
            val ack = withTimeout(5000) {
                server.send(MsgType.BATTERY, mapOf("percent" to "77"))
                session.messages.first()
            }
            assertEquals(MsgType.BATTERY, ack.type)
            assertEquals("77", ack.payload["percent"])
            val connected = serverEvents.await() as ServerEvent.ClientConnected
            assertEquals("127.0.0.1", connected.remote)
            assertTrue(server.connected.value)
        } finally {
            client.close()
        }
    }

    @Test
    fun wrongToken_rejected_withBadTokenReason() = runBlocking {
        val client = SignalingClient()
        try {
            try {
                client.connect(info(t = "00000000-0000-0000-0000-000000000000"))
                fail("Ожидалось исключение при неверном токене")
            } catch (e: SignalingRejectedException) {
                assertEquals(CloseReasons.BAD_TOKEN, e.reason)
            }
        } finally {
            client.close()
        }
    }

    @Test
    fun incompatibleVersion_rejected_withReason() = runBlocking {
        val http = HttpClient(CIO) { install(WebSockets) }
        try {
            val ws = http.webSocketSession { url("ws://127.0.0.1:$port/ws?token=$token") }
            try {
                ws.send(
                    Frame.Text(
                        Protocol.encode(
                            MsgType.HELLO,
                            mapOf("token" to token, "version" to "999")
                        )
                    )
                )
                val reason = withTimeout(5000) {
                    var reason: String? = null
                    for (frame in ws.incoming) {
                        if (frame is Frame.Text) {
                            val env = Protocol.decode(frame.readText())
                            if (env?.type == MsgType.ERROR) {
                                reason = env.payload["code"]
                                break
                            }
                        } else if (frame is Frame.Close) {
                            reason = frame.readReason()?.message
                            break
                        }
                    }
                    reason
                }
                assertEquals(CloseReasons.INCOMPATIBLE_VERSION, reason)
            } finally {
                ws.close()
            }
        } finally {
            http.close()
        }
    }

    @Test
    fun ping_getsPong_andTraceIsExchanged() = runBlocking {
        val client = SignalingClient()
        try {
            val session = client.connect(info())
            session.send(MsgType.PING, mapOf("ts" to "12345"))
            val pong = withTimeout(5000) {
                session.messages.first { it.type == MsgType.PONG }
            }
            assertEquals("12345", pong.payload["ts"])
        } finally {
            client.close()
        }
    }

    @Test
    fun clientMessages_areDeliveredToServer() = runBlocking {
        val client = SignalingClient()
        try {
            val session = client.connect(info())
            val received = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                withTimeout(5000) {
                    server.messages.first { it.type == MsgType.TORCH }
                }
            }
            session.send(MsgType.TORCH, mapOf("on" to "true"))
            val msg: Envelope = received.await()
            assertEquals("true", msg.payload["on"])
        } finally {
            client.close()
        }
    }

    @Test
    fun serverEvents_reportDisconnect() = runBlocking {
        val client = SignalingClient()
        val disconnected = async {
            withTimeout(5000) { server.events.first { it is ServerEvent.ClientDisconnected } }
        }
        val session = client.connect(info())
        session.close()
        disconnected.await()
        client.close()
        // ждём, пока состояние сервера обновится
        withTimeout(3000) {
            server.connected.first { !it }
        }
        Unit
    }

    @Test
    fun secondClient_rejectedWhileBusy() = runBlocking {
        val first = SignalingClient()
        val second = SignalingClient()
        try {
            first.connect(info())
            try {
                second.connect(info())
                fail("Ожидалось отклонение второго клиента")
            } catch (e: SignalingRejectedException) {
                assertEquals(CloseReasons.BUSY, e.reason)
            }
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun clientWaitsForApproval_beforeConnected() = runBlocking {
        val decision = CompletableDeferred<Boolean>()
        val gated = SignalingServer(
            expectedToken = token,
            host = "127.0.0.1",
            approveClient = { _, _ -> decision.await() }
        )
        val gatedPort = gated.start()
        val client = SignalingClient()
        try {
            val connecting = async {
                client.connect(ConnectionInfo("127.0.0.1", gatedPort, token))
            }
            delay(300)
            assertFalse(gated.connected.value)
            decision.complete(true)
            val session = withTimeout(5_000) { connecting.await() }
            assertTrue(gated.connected.value)
            session.close()
        } finally {
            client.close()
            gated.stop()
        }
    }

    @Test
    fun clientId_isPassedToApproval() = runBlocking {
        val keys = mutableListOf<String>()
        val gated = SignalingServer(
            expectedToken = token,
            host = "127.0.0.1",
            approveClient = { _, key -> keys += key; true }
        )
        val gatedPort = gated.start()
        val client = SignalingClient()
        try {
            val session = client.connect(
                ConnectionInfo("127.0.0.1", gatedPort, token),
                clientId = "client-42"
            )
            assertEquals(listOf("client-42"), keys)
            session.close()
        } finally {
            client.close()
            gated.stop()
        }
    }

    @Test
    fun missingClientId_usesRemoteAddressAsApprovalKey() = runBlocking {
        val keys = mutableListOf<String>()
        val gated = SignalingServer(
            expectedToken = token,
            host = "127.0.0.1",
            approveClient = { _, key -> keys += key; true }
        )
        val gatedPort = gated.start()
        val client = SignalingClient()
        try {
            val session = client.connect(ConnectionInfo("127.0.0.1", gatedPort, token))
            assertEquals(listOf("127.0.0.1"), keys)
            session.close()
        } finally {
            client.close()
            gated.stop()
        }
    }

    @Test
    fun approvalRejected_clientGetsRejectedReason() = runBlocking {
        val gated = SignalingServer(
            expectedToken = token,
            host = "127.0.0.1",
            approveClient = { _, _ -> false }
        )
        val gatedPort = gated.start()
        val client = SignalingClient()
        try {
            try {
                client.connect(ConnectionInfo("127.0.0.1", gatedPort, token))
                fail("Ожидалось отклонение подключения")
            } catch (e: SignalingRejectedException) {
                assertEquals(CloseReasons.REJECTED, e.reason)
            }
            assertFalse(gated.connected.value)
        } finally {
            client.close()
            gated.stop()
        }
    }
}
