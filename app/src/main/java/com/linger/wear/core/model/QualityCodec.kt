package com.linger.wear.core.model

object QualityCodec {
    fun encode(quality: QualitySpec): String = "${quality.bitrate.name}|${quality.format.name}"

    fun decode(value: String?): QualitySpec {
        if (value.isNullOrBlank()) return QualitySpec()
        val parts = value.split("|")
        val bitrate = runCatching { BitrateOption.valueOf(parts.getOrNull(0).orEmpty()) }
            .getOrDefault(BitrateOption.ORIGINAL)
        val format = runCatching { FormatOption.valueOf(parts.getOrNull(1).orEmpty()) }
            .getOrDefault(FormatOption.ORIGINAL)
        return QualitySpec(bitrate, format)
    }

    fun levelLabel(level: Int): String = if (level >= Int.MAX_VALUE) "无损" else "$level kbps"
}
