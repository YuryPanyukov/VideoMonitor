package Code_SyS.videomonitor.network

import Code_SyS.videomonitor.protocol.MsgType
import Code_SyS.videomonitor.protocol.Protocol
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.origin
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

sealed interface ServerEvent {
    data class ClientConnected(val remote: String) : ServerEvent
    data object ClientDisconnected : ServerEvent
    data class MessageReceived(val type: String, val payload: Map<String, String>) : ServerEvent
}

/**
 * Встроенный сервер наблюдателя: WebSocket /ws (с проверкой токена и handshake)
 * и HTTP /health для проверки доступности.
 */
class SignalingServer(
    private val expectedToken: String,
    private val host: String = "0.0.0.0",
    private val deviceName: String = "Android",
    private val bindPort: Int = 0
) {
    private var server: EmbeddedServer<*, *>? = null
    @Volatile
    private var activeSession: DefaultWebSocketServerSession? = null

    var port: Int = 0
        private set

    private val _events = MutableSharedFlow<ServerEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<ServerEvent> = _events.asSharedFlow()

    private val _messages = MutableSharedFlow<Code_SyS.videomonitor.protocol.Envelope>(extraBufferCapacity = 64)
    val messages: SharedFlow<Code_SyS.videomonitor.protocol.Envelope> = _messages.asSharedFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    suspend fun start(): Int {
        val embedded = embeddedServer(CIO, port = bindPort, host = host) {
            install(WebSockets) {
                pingPeriodMillis = 20.seconds.inWholeMilliseconds
                timeoutMillis = 30.seconds.inWholeMilliseconds
                maxFrameSize = Long.MAX_VALUE
                masking = false
            }
            routing {
                get("/health") {
                    call.respondText("ok")
                }
                webSocket("/ws") {
                    val queryToken = call.request.queryParameters["token"]
                    if (queryToken != expectedToken) {
                        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "bad token"))
                        return@webSocket
                    }
                    if (activeSession != null) {
                        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "busy"))
                        return@webSocket
                    }
                    activeSession = this
                    val remote = call.request.origin.remoteHost
                    var connectedEmitted = false
                    try {
                        val first = withTimeoutOrNull(5_000) { incoming.receive() }
                        val hello = (first as? Frame.Text)?.let { Protocol.decode(it.readText()) }
                        if (hello == null || hello.type != MsgType.HELLO ||
                            hello.payload["token"] != expectedToken
                        ) {
                            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "handshake failed"))
                            return@webSocket
                        }
                        send(
                            Frame.Text(
                                Protocol.encode(
                                    MsgType.HELLO_ACK,
                                    mapOf(
                                        "version" to Protocol.VERSION.toString(),
                                        "device_name" to deviceName
                                    )
                                )
                            )
                        )
                        _connected.value = true
                        connectedEmitted = true
                        _events.emit(ServerEvent.ClientConnected(remote))

                        for (frame in incoming) {
                            if (frame !is Frame.Text) continue
                            val env = Protocol.decode(frame.readText()) ?: continue
                            when (env.type) {
                                MsgType.PING -> {
                                    send(
                                        Frame.Text(
                                            Protocol.encode(
                                                MsgType.PONG,
                                                mapOf("ts" to (env.payload["ts"] ?: env.ts.toString()))
                                            )
                                        )
                                    )
                                }
                                MsgType.PONG -> Unit
                                MsgType.HELLO -> Unit
                            }
                            _messages.emit(env)
                            _events.emit(ServerEvent.MessageReceived(env.type, env.payload))
                        }
                    } catch (_: Throwable) {
                        // обрыв соединения — обработаем в finally
                    } finally {
                        if (activeSession === this) {
                            activeSession = null
                            _connected.value = false
                            if (connectedEmitted) {
                                _events.emit(ServerEvent.ClientDisconnected)
                            }
                        }
                        runCatching {
                            close(CloseReason(CloseReason.Codes.NORMAL, "bye"))
                        }
                    }
                }
            }
        }
        embedded.start(wait = false)
        server = embedded
        port = embedded.engine.resolvedConnectors().first().port
        return port
    }

    /** Отправить сообщение подключённому клиенту. false — если клиента нет. */
    suspend fun send(type: String, payload: Map<String, String> = emptyMap()): Boolean {
        val session = activeSession ?: return false
        return runCatching {
            session.send(Frame.Text(Protocol.encode(type, payload)))
            true
        }.getOrDefault(false)
    }

    fun stop() {
        activeSession = null
        _connected.value = false
        runCatching { server?.stop(500, 1000) }
        server = null
    }
}
