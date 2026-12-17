package Code_SyS.videomonitor.data

/**
 * Пресеты качества видео для передачи с наблюдателя.
 * Масштабирование делается на уровне кодера (scaleResolutionDownBy),
 * чтобы не менять формат захвата камеры.
 */
enum class VideoQuality(
    val key: String,
    val title: String,
    val description: String,
    val maxBitrateBps: Int,
    val scaleResolutionDownBy: Double
) {
    LOW(
        key = "low",
        title = "Низкое",
        description = "300 кбит/с, разрешение уменьшено в 4 раза",
        maxBitrateBps = 300_000,
        scaleResolutionDownBy = 4.0
    ),
    MEDIUM(
        key = "medium",
        title = "Среднее",
        description = "800 кбит/с, разрешение уменьшено в 2 раза",
        maxBitrateBps = 800_000,
        scaleResolutionDownBy = 2.0
    ),
    HIGH(
        key = "high",
        title = "Высокое",
        description = "2,5 Мбит/с, исходное разрешение",
        maxBitrateBps = 2_500_000,
        scaleResolutionDownBy = 1.0
    );

    companion object {
        fun fromKey(key: String?): VideoQuality? =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) }
    }
}
