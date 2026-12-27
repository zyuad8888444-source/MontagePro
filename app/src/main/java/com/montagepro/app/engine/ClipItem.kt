package com.montagepro.app.engine

import android.net.Uri

enum class VideoFilter(val label: String) {
    NONE("بدون"),
    BW("أبيض وأسود"),
    BRIGHT("ساطع"),
    DARK("داكن"),
    CONTRAST("تباين عالي"),
    WARM("دافئ")
}

enum class AspectRatioOption(val label: String, val ratio: Float?) {
    ORIGINAL("أصلي", null),
    R16_9("16:9", 16f / 9f),
    R9_16("9:16", 9f / 16f),
    R1_1("1:1", 1f),
    R4_5("4:5", 4f / 5f)
}

enum class ExportQuality(val label: String, val height: Int, val bitrate: Int) {
    HIGH("عالية 1080p", 1080, 8_000_000),
    MEDIUM("متوسطة 720p", 720, 4_000_000),
    LOW("منخفضة 480p", 480, 2_000_000)
}

data class ClipItem(
    val id: Long = System.nanoTime(),
    val uri: Uri,
    val name: String,
    val durationMs: Long,
    var trimStartMs: Long = 0L,
    var trimEndMs: Long = durationMs,
    var speed: Float = 1.0f,
    var volume: Float = 1.0f,
    var filter: VideoFilter = VideoFilter.NONE
) {
    fun effectiveDurationMs(): Long {
        val trimmed = (trimEndMs - trimStartMs).coerceAtLeast(0L)
        val s = if (speed <= 0f) 1f else speed
        return (trimmed / s).toLong()
    }
}

data class ProjectSettings(
    var aspectRatio: AspectRatioOption = AspectRatioOption.ORIGINAL,
    var quality: ExportQuality = ExportQuality.MEDIUM,
    var overlayText: String = ""
)
