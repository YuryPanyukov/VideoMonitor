package Code_SyS.videomonitor.network

import Code_SyS.videomonitor.protocol.CloseReasons
import Code_SyS.videomonitor.protocol.ConnectionInfo
import Code_SyS.videomonitor.protocol.Envelope
import Code_SyS.videomonitor.protocol.MsgType
import Code_SyS.videomonitor.protocol.Protocol
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readReason
import io.ktor.websocket.readText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

class SignalingException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Сервер осознанно отклонил подключение; повторять попытки бессмысленно. */
class SignalingRejectedException(
    val reason: String,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

/** Установленная сессия с наблюдателем. */
class ClientSession internal constructor(
    private val ws: DefaultClientWebSocketSession,
    val serverVersion: String,
    val deviceName: String
) {
    val messages: Flow<Envelope> = flow {
        for (frame in ws.incoming) {
            if (frame is Frame.Text) {
                val env = Protocol.decode(frame.readText()) ?: continue
                emit(env)
            }
        }
    }

    suspend fun send(type: String, payload: Map<String, String> = emptyMap()) {
        ws.send(Frame.Text(Protocol.encode(type, payload)))
    }

    suspend fun close() {
        runCatching { ws.close(CloseReason(CloseReason.Codes.NORMAL, "bye")) }
    }
}

class SignalingClient {
    private val http = HttpClient(CIO) {
        install(WebSockets)
    }
    private var current: ClientSession? = null

    suspend fun connect(info: ConnectionInfo, clientId: String = ""): ClientSession {
        val ws = try {
            http.webSocketSession(
                urlString = "ws://${info.host}:${info.port}/ws"
            )
        } catch (t: Throwable) {
            throw SignalingException("Не удалось подключиться к ${info.host}:${info.port}", t)
        }

        try {
            ws.send(
                Frame.Text(
                    Protocol.encode(
                        MsgType.HELLO,
                        buildMap {
                            put("token", info.token)
                            put("version", Protocol.VERSION.toString())
                            if (clientId.isNotBlank()) put("client_id", clientId)
                        }
                    )
                )
            )
            val ack = try {
                withTimeout(HELLO_ACK_TIMEOUT_MS) { awaitHelloAck(ws) }
            } catch (t: SignalingRejectedException) {
                throw t
            } catch (t: Throwable) {
                throw SignalingException("Сервер не подтвердил подключение", t)
            }
            val serverVersion = ack.payload["version"] ?: "?"
            if (serverVersion != Protocol.VERSION.toString()) {
                throw SignalingRejectedException(
                    CloseReasons.INCOMPATIBLE_VERSION,
                    "Версии приложений несовместимы (наблюдатель: $serverVersion, клиент: ${Protocol.VERSION})"
                )
            }
            val session = ClientSession(
                ws = ws,
                serverVersion = serverVersion,
                deviceName = ack.payload["device_name"] ?: "Android"
            )
            current = session
            return session
        } catch (t: Throwable) {
            runCatching { ws.close(CloseReason(CloseReason.Codes.NORMAL, "handshake failed")) }
            throw when (t) {
                is SignalingRejectedException -> t
                is SignalingException -> t
                else -> SignalingException(t.message ?: "Ошибка подключения", t)
            }
        }
    }

    private suspend fun awaitHelloAck(ws: DefaultClientWebSocketSession): Envelope {
        while (true) {
            val frame = ws.incoming.receiveCatching().getOrNull()
                ?: throw SignalingException("Соединение закрыто сервером")
            if (frame is Frame.Close) {
                val reason = frame.readReason()?.message ?: "соединение закрыто"
                throw SignalingRejectedException(reason, "Отклонено сервером: $reason")
            }
            if (frame !is Frame.Text) continue
            val env = Protocol.decode(frame.readText()) ?: continue
            when (env.type) {
                MsgType.HELLO_ACK -> return env
                MsgType.ERROR -> {
                    val code = env.payload["code"] ?: env.payload["reason"] ?: "server_error"
                    val message = env.payload["message"] ?: "Ошибка сервера"
                    throw SignalingRejectedException(code, message)
                }
                else -> Unit
            }
        }
    }

    suspend fun close() {
        runCatching { current?.close() }
        current = null
        runCatching { http.close() }
    }

    private companion object {
        // Пользователь-наблюдатель может подтверждать подключение до 60 с.
        const val HELLO_ACK_TIMEOUT_MS = 75_000L
    }
}
