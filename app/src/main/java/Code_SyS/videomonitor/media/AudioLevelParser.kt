package Code_SyS.videomonitor.media

/** Извлечение уровня микрофона из RTCStatsReport (media-source). */
object AudioLevelParser {
    fun extract(type: String, members: Map<String, Any?>): Double? {
        if (type != "media-source") return null
        val kind = members["kind"] as? String
        if (kind != null && kind != "audio") return null
        val level = (members["audioLevel"] as? Number)?.toDouble() ?: return null
        return level.coerceIn(0.0, 1.0)
    }
}
