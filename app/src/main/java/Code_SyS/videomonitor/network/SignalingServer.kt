package Code_SyS.videomonitor.network

import Code_SyS.videomonitor.protocol.CloseReasons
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    private val bindPort: Int = 0,
    // Подтверждение нового клиента пользователем (по умолчанию — разрешать).
    // Второй аргумент — стабильный ключ клиента: client_id или адрес для старых клиентов.
    private val approveClient: suspend (remote: String, clientKey: String) -> Boolean = { _, _ -> true }
) {
    private var server: EmbeddedServer<*, *>? = null
    @Volatile
    private var activeSession: DefaultWebSocketServerSession? = null
    private val sessionLock = Mutex()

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
                maxFrameSize = MAX_FRAME_SIZE
                masking = false
            }
            routing {
                get("/health") {
                    call.respondText("ok")
                }
                webSocket("/ws") {
                    val remote = call.request.origin.remoteHost
                    var connectedEmitted = false
                    var rejected = false
                    try {
                        // Сначала handshake, чтобы клиент получил причину отказа
                        // (bad token / версия / busy), а не обрыв до отправки HELLO.
                        val first = withTimeoutOrNull(5_000) { incoming.receive() }
                        val hello = (first as? Frame.Text)?.let { Protocol.decode(it.readText()) }
                        if (hello == null || hello.type != MsgType.HELLO) {
                            rejected = true
                            reject(CloseReasons.HANDSHAKE_FAILED)
                            return@webSocket
                        }
                        if (hello.payload["token"] != expectedToken) {
                            rejected = true
                            reject(CloseReasons.BAD_TOKEN)
                            return@webSocket
                        }
                        if (hello.payload["version"] != Protocol.VERSION.toString()) {
                            rejected = true
                            reject(CloseReasons.INCOMPATIBLE_VERSION)
                            return@webSocket
                        }
                        val busy = sessionLock.withLock { activeSession != null }
                        if (busy) {
                            rejected = true
                            reject(CloseReasons.BUSY)
                            return@webSocket
                        }
                        val clientKey = hello.payload["client_id"]?.trim().orEmpty().ifBlank { remote }
                        val approved = try {
                            approveClient(remote, clientKey)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            false
                        }
                        if (!approved) {
                            rejected = true
                            reject(CloseReasons.REJECTED)
                            return@webSocket
                        }
                        val acquired = sessionLock.withLock {
                            if (activeSession != null) {
                                false
                            } else {
                                activeSession = this@webSocket
                                true
                            }
                        }
                        if (!acquired) {
                            rejected = true
                            reject(CloseReasons.BUSY)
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
                        var disconnected = false
                        sessionLock.withLock {
                            if (activeSession === this@webSocket) {
                                activeSession = null
                                _connected.value = false
                                disconnected = connectedEmitted
                            }
                        }
                        if (disconnected) _events.emit(ServerEvent.ClientDisconnected)
                        if (!rejected) {
                            runCatching {
                                close(CloseReason(CloseReason.Codes.NORMAL, "bye"))
                            }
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

    /** Отправляет причину отказа текстом (надёжнее, чем reason в Close-фрейме), затем закрывает. */
    private suspend fun DefaultWebSocketServerSession.reject(reason: String) {
        runCatching {
            send(
                Frame.Text(
                    Protocol.encode(MsgType.ERROR, mapOf("code" to reason, "message" to reason))
                )
            )
        }
        runCatching {
            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, reason))
        }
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

    private companion object {
        // 64 КБ достаточно для SDP/ICE; защищает от OOM при гигантских кадрах.
        const val MAX_FRAME_SIZE = 65536L
    }
}
