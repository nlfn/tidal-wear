package io.github.nlfn.tidalwear

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient

/**
 * The "python-tidal style" backend: a plain ExoPlayer fed with stream URLs
 * from [TidalStreams]. The media session talks to [player] directly.
 *
 * Stream URLs expire, so:
 *  - each album is resolved when it is queued ([resolve]),
 *  - the next track is re-resolved on a track change if its URL is old,
 *  - a failed track is re-resolved once and resumed at the same position,
 *    and skipped if it fails again.
 */
@OptIn(UnstableApi::class)
class DirectPlayback(
    context: Context,
    http: OkHttpClient,
    private val streams: TidalStreams,
    private val prefs: PlaybackPrefs,
    private val scope: CoroutineScope,
) {
    val player: ExoPlayer

    private val resolvedAt = mutableMapOf<String, Long>()
    private val retried = mutableSetOf<String>()

    init {
        // DefaultDataSource handles data: URIs (our DASH manifests) and hands
        // http(s) to OkHttp, so it shares the app's connection pool and proxy settings.
        val dataSources = DefaultDataSource.Factory(context, OkHttpDataSource.Factory(http))
        player = ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSources))
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.addListener(listener())
    }

    /** Gives each queued item a stream URI. Used by the media session's onAddMediaItems. */
    fun resolve(items: List<MediaItem>): ListenableFuture<MutableList<MediaItem>> {
        val future = SettableFuture.create<MutableList<MediaItem>>()
        retried.clear()
        scope.launch {
            try {
                val limit = Semaphore(4)
                val resolved = items.map { item -> async { limit.withPermit { resolveOne(item) } } }.awaitAll()
                future.set(resolved.toMutableList())
            } catch (e: Throwable) {
                future.setException(e)
            }
        }
        return future
    }

    fun release() = player.release()

    private suspend fun resolveOne(item: MediaItem): MediaItem {
        val id = item.mediaId
        val baseMetadata = item.mediaMetadata
        return try {
            val s = streams.stream(id, prefs.quality)
            resolvedAt[id] = System.currentTimeMillis()
            Log.i(TAG, "direct: track $id -> ${s.label}, preview=${s.isPreview}")
            val note = if (s.isPreview) "Preview only (30 s): ${s.label}" else s.label
            item.buildUpon()
                .setUri(s.uri)
                .setMimeType(s.mimeType)
                .setMediaMetadata(baseMetadata.buildUpon().setSubtitle(note).build())
                .build()
        } catch (e: Exception) {
            Log.w(TAG, "direct: could not resolve track $id", e)
            // A URI nothing can open: playing it raises an error, which retries once, then skips.
            item.buildUpon()
                .setUri("tidal-unresolved://track/$id")
                .setMimeType(null)
                .setMediaMetadata(baseMetadata.buildUpon().setSubtitle("Unavailable: ${e.message}").build())
                .build()
        }
    }

    private fun listener() = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            val index = player.currentMediaItemIndex
            val item = player.currentMediaItem ?: return
            val position = player.currentPosition
            Log.w(TAG, "direct: playback error on ${item.mediaId}: ${error.errorCodeName}", error)
            if (retried.add(item.mediaId)) {
                // Most often an expired URL: fetch a fresh one and carry on where we were.
                scope.launch {
                    val fresh = resolveOne(item)
                    if (player.getMediaItemAt(index).mediaId != item.mediaId) return@launch
                    player.replaceMediaItem(index, fresh)
                    player.seekTo(index, position)
                    player.prepare()
                    player.play()
                }
            } else if (index < player.mediaItemCount - 1) {
                player.seekTo(index + 1, 0L)
                player.prepare()
                player.play()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val next = player.currentMediaItemIndex + 1
            if (next >= player.mediaItemCount) return
            val item = player.getMediaItemAt(next)
            val age = System.currentTimeMillis() - (resolvedAt[item.mediaId] ?: 0L)
            if (age < STALE_MS) return
            scope.launch {
                val fresh = resolveOne(item)
                if (next < player.mediaItemCount && player.getMediaItemAt(next).mediaId == item.mediaId &&
                    player.currentMediaItemIndex != next
                ) {
                    player.replaceMediaItem(next, fresh)
                }
            }
        }
    }

    private companion object {
        const val TAG = "TidalWear"
        /** Re-fetch a queued track's URL when it is older than this. */
        const val STALE_MS = 20 * 60 * 1000L
    }
}
