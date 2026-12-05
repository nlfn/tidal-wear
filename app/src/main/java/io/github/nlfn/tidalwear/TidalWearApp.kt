package io.github.nlfn.tidalwear

import android.app.Application
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** Holds the app-wide singletons shared by the UI and the playback service. */
class TidalWearApp : Application() {
    val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
    val tokens: TokenStore by lazy { TokenStore(this) }
    val auth: TidalAuth by lazy { TidalAuth(this, tokens, http) }
    val api: TidalApi by lazy { TidalApi(auth, http) }
    val credentials: TidalCredentialsProvider by lazy { TidalCredentialsProvider(auth, tokens) }

    // python-tidal style playback (see DeviceAuth, TidalStreams, DirectPlayback)
    val playbackPrefs: PlaybackPrefs by lazy { PlaybackPrefs(this) }
    val deviceAuth: DeviceAuth by lazy { DeviceAuth(this, http) }
    val streams: TidalStreams by lazy { TidalStreams(deviceAuth, http) }

    override fun onCreate() {
        super.onCreate()
        // Logins from an older version lack newer scopes (like "playback"): ask for a fresh login.
        if (tokens.hasTokens && !tokens.isSignedIn) tokens.clear()
    }
}
