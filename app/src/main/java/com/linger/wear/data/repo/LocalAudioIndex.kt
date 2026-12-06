package com.linger.wear.data.repo

import com.linger.wear.core.model.LocalAudio
import com.linger.wear.core.model.LocalKind

internal class LocalAudioIndex private constructor(
    val all: List<LocalAudio>,
    val downloadRows: List<LocalAudio>,
    val downloads: Map<String, LocalAudio>,
    val caches: Map<String, LocalAudio>,
) {
    companion object {
        val Empty = from(emptyList())

        fun from(values: List<LocalAudio>): LocalAudioIndex {
            val downloadRows = mutableListOf<LocalAudio>()
            val downloads = mutableMapOf<String, LocalAudio>()
            val caches = mutableMapOf<String, LocalAudio>()
            for (value in values) {
                when (value.kind) {
                    LocalKind.DOWNLOAD -> {
                        downloadRows += value
                        downloads[value.fingerprint] = value
                    }
                    LocalKind.CACHE -> caches[value.fingerprint] = value
                }
            }
            return LocalAudioIndex(values, downloadRows, downloads, caches)
        }
    }
}
