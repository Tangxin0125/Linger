package com.linger.wear.playback

import android.net.Uri
import androidx.media3.session.SessionCommand

object PlaybackCommands {
    const val ACTION_SET_SHUFFLE_ORDER = "com.linger.wear.SET_SHUFFLE_ORDER"
    const val KEY_SHUFFLE_CSV = "shuffle_csv"
    const val ACTION_STOP_AND_CLEAR = "com.linger.wear.STOP_AND_CLEAR"
    const val ACTION_ENQUEUE = "com.linger.wear.ENQUEUE"
    const val ACTION_SET_AUDIO_EFFECTS = "com.linger.wear.SET_AUDIO_EFFECTS"
    const val KEY_ITEMS = "items"
    const val KEY_PLAY_NEXT = "play_next"
    const val KEY_SOFT_LISTENING = "soft_listening"
    const val KEY_FADE_START_MS = "fade_start_ms"
    const val KEY_FADE_END_MS = "fade_end_ms"

    val enqueue = SessionCommand(ACTION_ENQUEUE, android.os.Bundle.EMPTY)
    val setShuffleOrder = SessionCommand(ACTION_SET_SHUFFLE_ORDER, android.os.Bundle.EMPTY)
    val setAudioEffects = SessionCommand(ACTION_SET_AUDIO_EFFECTS, android.os.Bundle.EMPTY)
    val stopAndClear = SessionCommand(ACTION_STOP_AND_CLEAR, android.os.Bundle.EMPTY)

    fun streamUri(
        fingerprint: String,
        songId: String,
        qualityEncoded: String,
        originalBitrate: Int?,
        originalLossless: Boolean,
        origin: PlaybackOrigin,
        itemToken: String,
        networkOnly: Boolean,
    ): Uri = Uri.Builder()
        .scheme("linger")
        .authority("play")
        .appendQueryParameter("fp", fingerprint)
        .appendQueryParameter("sid", songId)
        .appendQueryParameter("q", qualityEncoded)
        .appendQueryParameter("ob", (originalBitrate ?: 0).toString())
        .appendQueryParameter("ol", if (originalLossless) "1" else "0")
        .appendQueryParameter("origin", origin.name)
        .appendQueryParameter("token", itemToken)
        .appendQueryParameter("direct", if (networkOnly) "1" else "0")
        .appendQueryParameter("ck", cacheKey(fingerprint, qualityEncoded))
        .build()

    fun cacheKey(fingerprint: String, qualityEncoded: String): String =
        "$fingerprint|$qualityEncoded"
}
