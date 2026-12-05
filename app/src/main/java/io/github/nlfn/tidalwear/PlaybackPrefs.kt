package io.github.nlfn.tidalwear

import android.content.Context
import android.content.SharedPreferences

/** Which code path plays the music. */
enum class PlaybackBackend(val label: String) {
    /** TIDAL's official Player SDK with the developer-app login (the original behaviour). */
    OFFICIAL_SDK("TIDAL SDK"),

    /** Our Kotlin port of python-tidal: device login, playbackinfo, plain ExoPlayer. */
    DIRECT("python-tidal style"),
}

/** Quality names as TIDAL's v1 API (and python-tidal's Quality enum) spell them. */
enum class StreamQuality(val apiValue: String, val label: String) {
    LOW("LOW", "AAC 96"),
    HIGH("HIGH", "AAC 320"),
    LOSSLESS("LOSSLESS", "FLAC 16/44"),
}

class PlaybackPrefs(context: Context) {
    val prefs: SharedPreferences = context.getSharedPreferences("playback_prefs", Context.MODE_PRIVATE)

    var backend: PlaybackBackend
        get() = prefs.getString(KEY_BACKEND, null)
            ?.let { runCatching { PlaybackBackend.valueOf(it) }.getOrNull() }
            ?: PlaybackBackend.OFFICIAL_SDK
        set(v) = prefs.edit().putString(KEY_BACKEND, v.name).apply()

    var quality: StreamQuality
        get() = prefs.getString(KEY_QUALITY, null)
            ?.let { runCatching { StreamQuality.valueOf(it) }.getOrNull() }
            ?: StreamQuality.HIGH
        set(v) = prefs.edit().putString(KEY_QUALITY, v.name).apply()

    companion object {
        const val KEY_BACKEND = "backend"
        const val KEY_QUALITY = "quality"
    }
}
