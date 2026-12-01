package io.github.nlfn.tidalwear

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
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
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var tidalPlayer: TidalPlayer? = null
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as TidalWearApp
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

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, TidalSessionPlayer(player.playbackEngine, scope))
            .setSessionActivity(openApp)
            .setCallback(object : MediaSession.Callback {
                // Our items carry a TIDAL track id instead of a URL; accept them as they are.
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(mediaItems)
            })
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        tidalPlayer?.release()
        tidalPlayer = null
        scope.cancel()
        super.onDestroy()
    }
}
