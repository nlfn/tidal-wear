package io.github.nlfn.tidalwear

import android.app.PendingIntent
import android.content.Intent
import android.content.SharedPreferences
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.tidal.sdk.eventproducer.EventProducer
import com.tidal.sdk.eventproducer.model.EventsConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import com.tidal.sdk.player.Player as TidalPlayer

/**
 * Runs playback in the background with a media notification, so music keeps
 * playing when the screen turns off and the watch's media controls work.
 *
 * Two backends can sit behind the one media session (see [PlaybackBackend]):
 * TIDAL's Player SDK, or [DirectPlayback] (the python-tidal port). Switching
 * the setting swaps the session's player on the fly.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var app: TidalWearApp
    private var session: MediaSession? = null

    private var tidalPlayer: TidalPlayer? = null
    private var sdkPlayer: TidalSessionPlayer? = null
    private var direct: DirectPlayback? = null
    private var activeBackend: PlaybackBackend? = null

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == PlaybackPrefs.KEY_BACKEND) switchTo(app.playbackPrefs.backend)
    }

    override fun onCreate() {
        super.onCreate()
        app = application as TidalWearApp
        val backend = app.playbackPrefs.backend

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, playerFor(backend))
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                // Our items carry a TIDAL track id instead of a URL. The SDK takes them
                // as they are; the direct backend looks up a stream URL for each.
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> {
                    val d = direct
                    return if (activeBackend == PlaybackBackend.DIRECT && d != null) d.resolve(mediaItems)
                    else Futures.immediateFuture(mediaItems)
                }
            })
            .build()
        activeBackend = backend
        app.playbackPrefs.prefs.registerOnSharedPreferenceChangeListener(prefsListener)
    }

    private fun playerFor(backend: PlaybackBackend): Player = when (backend) {
        PlaybackBackend.OFFICIAL_SDK -> sdkPlayer ?: createSdkPlayer()
        PlaybackBackend.DIRECT -> (direct ?: DirectPlayback(app, app.http, app.streams, app.playbackPrefs, scope)
            .also { direct = it }).player
    }

    private fun createSdkPlayer(): TidalSessionPlayer {
        val version = "tidal-wear-${BuildConfig.VERSION_NAME}"
        // Play reporting goes to TIDAL so plays count (and artists get paid).
        val eventSender = EventProducer.getInstance(
            app.credentials,
            EventsConfig(
                maxDiskUsageBytes = 5 * 1024 * 1024,
                blockedConsentCategories = emptySet(),
                appVersion = version,
            ),
            app,
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
        ).eventSender

        val player = TidalPlayer(
            application = app,
            credentialsProvider = app.credentials,
            eventSender = eventSender,
            okHttpClient = app.http,
            isDebuggable = true, // verbose SDK logs while we get playback working
            version = version,
        )
        tidalPlayer = player
        return TidalSessionPlayer(player.playbackEngine, scope).also { sdkPlayer = it }
    }

    private fun switchTo(backend: PlaybackBackend) {
        val s = session ?: return
        if (backend == activeBackend) return
        Log.i(TAG, "switching playback backend $activeBackend -> $backend")
        val old = s.player
        old.stop()
        old.clearMediaItems()
        s.player = playerFor(backend)
        activeBackend = backend
        releaseUnused()
    }

    /** Frees the backend that is not in use (the SDK player in particular holds a lot). */
    private fun releaseUnused() {
        if (activeBackend != PlaybackBackend.OFFICIAL_SDK) {
            sdkPlayer?.release()
            sdkPlayer = null
            tidalPlayer?.release()
            tidalPlayer = null
        }
        if (activeBackend != PlaybackBackend.DIRECT) {
            direct?.release()
            direct = null
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        app.playbackPrefs.prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        session?.release()
        session = null
        sdkPlayer?.release()
        sdkPlayer = null
        tidalPlayer?.release()
        tidalPlayer = null
        direct?.release()
        direct = null
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "TidalWear"
    }
}
