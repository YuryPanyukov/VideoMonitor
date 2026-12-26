package Code_SyS.videomonitor.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI
import java.util.UUID

@Serializable
data class Envelope(
    val type: String,
    val ts: Long = System.currentTimeMillis(),
    val payload: Map<String, String> = emptyMap()
)

object MsgType {
    const val HELLO = "hello"
    const val HELLO_ACK = "hello_ack"
    const val PING = "ping"
    const val PONG = "pong"
    const val ERROR = "error"

    const val OFFER = "webrtc_offer"
    const val ANSWER = "webrtc_answer"
    const val ICE = "webrtc_ice"

    const val ALERT = "alert"
    const val LEVEL = "level"
    const val TORCH = "torch"
    const val TORCH_STATE = "torch_state"
    const val BATTERY = "battery"

    const val MEDIA_STOP = "media_stop"
    const val SET_VIDEO_QUALITY = "set_video_quality"
    const val VIDEO_QUALITY_STATE = "video_quality_state"

    const val CAMERAS = "cameras"
    const val SET_CAMERA = "set_camera"
    const val CAMERA_STATE = "camera_state"
}

/**
 * Режим медиа-сессии, который клиент передаёт в payload OFFER.
 * [AUDIO_ONLY] — «только звук» (ночной дозор): наблюдатель не открывает камеру и не создаёт видеотрек.
 */
enum class SessionMode(val key: String) {
    VIDEO("video"),
    AUDIO_ONLY("audio");

    val audioOnly: Boolean get() = this == AUDIO_ONLY

    companion object {
        /** Неизвестный или пустой ключ трактуется как полный режим (обратная совместимость). */
        fun fromKey(key: String?): SessionMode =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: VIDEO
    }
}

object AlertKind {
    const val VOLUME = "volume"
    const val MOTION = "motion"
}

/** Причины закрытия WebSocket, которые клиент трактует как постоянные (без повтора). */
object CloseReasons {
    const val BUSY = "busy"
    const val BAD_TOKEN = "bad token"
    const val HANDSHAKE_FAILED = "handshake failed"
    const val INCOMPATIBLE_VERSION = "incompatible version"
    const val REJECTED = "rejected"
}

object Protocol {
    const val VERSION = 1

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(
        type: String,
        payload: Map<String, String> = emptyMap(),
        now: Long = System.currentTimeMillis()
    ): String = json.encodeToString(Envelope(type = type, ts = now, payload = payload))

    fun decode(raw: String): Envelope? =
        runCatching { json.decodeFromString<Envelope>(raw) }
            .getOrNull()
            ?.takeIf { it.type.isNotBlank() }
}

data class ConnectionInfo(val host: String, val port: Int, val token: String)

object QrCodec {
    fun encode(info: ConnectionInfo): String =
        "rn://${info.host}:${info.port}/${info.token}"

    fun parse(raw: String): ConnectionInfo? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        if (uri.scheme != "rn") return null
        val host = uri.host ?: return null
        if (!isValidIpv4(host)) return null
        val port = uri.port.takeIf { it in 1..65535 } ?: return null
        val path = uri.path?.trimStart('/') ?: return null
        if (path.isEmpty() || path.contains('/')) return null
        if (!isValidUuid(path)) return null
        return ConnectionInfo(host, port, path)
    }

    fun isValidIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.all { it.isDigit() } &&
                (part.length == 1 || !part.startsWith('0')) &&
                part.toIntOrNull()?.let { it in 0..255 } == true
        }
    }

    private fun isValidUuid(token: String): Boolean {
        val uuid = runCatching { UUID.fromString(token) }.getOrNull() ?: return false
        return uuid.toString().equals(token, ignoreCase = true)
    }
}
