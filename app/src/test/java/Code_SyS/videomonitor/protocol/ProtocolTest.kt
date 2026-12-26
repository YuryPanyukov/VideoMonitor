package Code_SyS.videomonitor.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {

    @Test
    fun encodeDecode_roundTrip() {
        val raw = Protocol.encode(
            type = MsgType.HELLO,
            payload = mapOf("token" to "abc", "version" to "1"),
            now = 1234L
        )
        val env = Protocol.decode(raw)
        assertNotNull(env)
        assertEquals(MsgType.HELLO, env!!.type)
        assertEquals(1234L, env.ts)
        assertEquals(mapOf("token" to "abc", "version" to "1"), env.payload)
    }

    @Test
    fun decode_unknownType_isKeptNotFailing() {
        val env = Protocol.decode("""{"type":"future_msg","ts":5,"payload":{"x":"y"},"extra":1}""")
        assertNotNull(env)
        assertEquals("future_msg", env!!.type)
        assertEquals("y", env.payload["x"])
    }

    @Test
    fun decode_invalidJson_returnsNull() {
        assertNull(Protocol.decode("not-json"))
        assertNull(Protocol.decode("""{"payload":{}}"""))
        assertNull(Protocol.decode(""))
    }

    @Test
    fun decode_missingPayload_usesEmpty() {
        val env = Protocol.decode("""{"type":"pong"}""")
        assertNotNull(env)
        assertTrue(env!!.payload.isEmpty())
    }
}

class SessionModeTest {

    @Test
    fun fromKey_parsesKnownModes() {
        assertEquals(SessionMode.VIDEO, SessionMode.fromKey("video"))
        assertEquals(SessionMode.AUDIO_ONLY, SessionMode.fromKey("audio"))
    }

    @Test
    fun fromKey_isCaseInsensitiveAndTrimmed() {
        assertEquals(SessionMode.AUDIO_ONLY, SessionMode.fromKey(" AUDIO "))
        assertEquals(SessionMode.VIDEO, SessionMode.fromKey("Video"))
    }

    @Test
    fun fromKey_unknownOrMissing_defaultsToVideo() {
        assertEquals(SessionMode.VIDEO, SessionMode.fromKey(null))
        assertEquals(SessionMode.VIDEO, SessionMode.fromKey(""))
        assertEquals(SessionMode.VIDEO, SessionMode.fromKey("garbage"))
    }

    @Test
    fun audioOnly_flagMatchesMode() {
        assertTrue(SessionMode.AUDIO_ONLY.audioOnly)
        assertTrue(!SessionMode.VIDEO.audioOnly)
    }

    @Test
    fun offerPayload_roundTripKeepsMode() {
        val raw = Protocol.encode(
            type = MsgType.OFFER,
            payload = mapOf("sdp" to "v=0", "mode" to SessionMode.AUDIO_ONLY.key)
        )
        val env = Protocol.decode(raw)
        assertNotNull(env)
        assertEquals(SessionMode.AUDIO_ONLY, SessionMode.fromKey(env!!.payload["mode"]))
    }
}

class QrCodecTest {

    private val token = "550e8400-e29b-41d4-a716-446655440000"

    @Test
    fun encode_parse_roundTrip() {
        val info = ConnectionInfo("192.168.1.10", 54721, token)
        val qr = QrCodec.encode(info)
        assertEquals("rn://192.168.1.10:54721/$token", qr)
        assertEquals(info, QrCodec.parse(qr))
    }

    @Test
    fun parse_rejectsForeignScheme() {
        assertNull(QrCodec.parse("http://192.168.1.10:54721/$token"))
        assertNull(QrCodec.parse("https://example.com/$token"))
    }

    @Test
    fun parse_rejectsBadPort() {
        assertNull(QrCodec.parse("rn://192.168.1.10:0/$token"))
        assertNull(QrCodec.parse("rn://192.168.1.10:70000/$token"))
        assertNull(QrCodec.parse("rn://192.168.1.10/$token"))
    }

    @Test
    fun parse_rejectsBadIp() {
        assertNull(QrCodec.parse("rn://999.1.1.1:5000/$token"))
        assertNull(QrCodec.parse("rn://192.168.1:5000/$token"))
        assertNull(QrCodec.parse("rn://example.com:5000/$token"))
        assertNull(QrCodec.parse("rn://192.168.1.10.5:5000/$token"))
    }

    @Test
    fun parse_rejectsBadToken() {
        assertNull(QrCodec.parse("rn://192.168.1.10:5000/"))
        assertNull(QrCodec.parse("rn://192.168.1.10:5000/not-a-token"))
        assertNull(QrCodec.parse("rn://192.168.1.10:5000/550e8400-e29b-41d4-a716-44665544000"))
    }

    @Test
    fun parse_ignoresSurroundingWhitespace() {
        val info = ConnectionInfo("10.0.0.5", 8080, token)
        assertEquals(info, QrCodec.parse("  ${QrCodec.encode(info)}\n"))
    }
}
