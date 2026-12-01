package io.github.nlfn.tidalwear

import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.tidal.sdk.player.common.model.AudioQuality
import com.tidal.sdk.player.common.model.MediaProduct
import com.tidal.sdk.player.common.model.PreviewReason
import com.tidal.sdk.player.common.model.ProductType
import com.tidal.sdk.player.playbackengine.PlaybackEngine
import com.tidal.sdk.player.playbackengine.model.Event
import com.tidal.sdk.player.playbackengine.model.PlaybackContext
import com.tidal.sdk.player.playbackengine.model.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Presents the TIDAL PlaybackEngine as a regular media3 Player holding a queue
 * (one album). A MediaSession wraps this, which gives us the watch's media
 * controls, headphone buttons and a MediaController for our own UI.
 *
 * The TIDAL engine only knows "current" and "next", so this class keeps the
 * queue and feeds the engine the next track as each one starts.
 */
@OptIn(UnstableApi::class)
class TidalSessionPlayer(
    private val engine: PlaybackEngine,
    scope: CoroutineScope,
) : SimpleBasePlayer(Looper.getMainLooper()) {

    private var queue: List<MediaItem> = emptyList()
    private var index = 0
    private var playWhenReady = false
    private var engineState = PlaybackState.IDLE
    private var ended = false
    private var error: PlaybackException? = null
    private var nextQueuedId: String? = null
    /** Shown under the artist when TIDAL serves a 30 second preview instead of the full track. */
    private var previewNote: String? = null

    init {
        // AAC 320 is plenty for a watch and much lighter on Wi-Fi/LTE and battery than FLAC.
        engine.streamingWifiAudioQuality = AudioQuality.HIGH
        engine.streamingCellularAudioQuality = AudioQuality.HIGH
        scope.launch(Dispatchers.Main) {
            engine.events.collect {
                Log.i(TAG, "engine event: $it")
                onEngineEvent(it)
            }
        }
    }

    override fun getState(): State {
        val commands = Player.Commands.Builder()
            .addAll(
                COMMAND_PLAY_PAUSE,
                COMMAND_PREPARE,
                COMMAND_SET_MEDIA_ITEM,
                COMMAND_CHANGE_MEDIA_ITEMS,
                COMMAND_GET_CURRENT_MEDIA_ITEM,
                COMMAND_GET_TIMELINE,
                COMMAND_GET_METADATA,
                COMMAND_SEEK_TO_MEDIA_ITEM,
                COMMAND_SEEK_TO_NEXT,
                COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                COMMAND_SEEK_TO_PREVIOUS,
                COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                COMMAND_RELEASE,
            )
            .build()

        val builder = State.Builder()
            .setAvailableCommands(commands)
            .setPlayWhenReady(playWhenReady, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlayerError(error)

        if (queue.isEmpty()) {
            return builder.setPlaybackState(STATE_IDLE).build()
        }

        val playlist = queue.mapIndexed { i, item ->
            val metadata = if (i == index && previewNote != null) {
                item.mediaMetadata.buildUpon().setSubtitle(previewNote).build()
            } else {
                item.mediaMetadata
            }
            MediaItemData.Builder("${item.mediaId}#$i")
                .setMediaItem(item)
                .setMediaMetadata(metadata)
                .setDurationUs(item.mediaMetadata.durationMs?.let { it * 1000 } ?: C.TIME_UNSET)
                .setIsSeekable(true)
                .build()
        }
        val state = when {
            error != null -> STATE_IDLE
            ended -> STATE_ENDED
            engineState == PlaybackState.STALLED || engineState == PlaybackState.IDLE -> STATE_BUFFERING
            else -> STATE_READY
        }
        return builder
            .setPlaylist(playlist)
            .setCurrentMediaItemIndex(index)
            .setPlaybackState(state)
            .setContentPositionMs { (engine.assetPosition * 1000f).toLong().coerceAtLeast(0L) }
            .build()
    }

    override fun handleSetMediaItems(
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        Log.i(TAG, "setMediaItems: ${mediaItems.size} items, start=$startIndex")
        queue = mediaItems.toList()
        index = if (startIndex == C.INDEX_UNSET) 0 else startIndex.coerceIn(0, maxOf(0, queue.lastIndex))
        if (queue.isEmpty()) {
            engine.reset()
            engineState = PlaybackState.IDLE
        } else {
            loadCurrent()
        }
        return Futures.immediateVoidFuture()
    }

    // Loading happens as soon as items are set, so there is nothing extra to prepare.
    override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        Log.i(TAG, "setPlayWhenReady($playWhenReady), engine=${engine.playbackState}")
        this.playWhenReady = playWhenReady
        if (queue.isNotEmpty()) {
            if (playWhenReady) {
                if (ended || error != null) loadCurrent()
                engine.play()
            } else if (engine.playbackState != PlaybackState.IDLE) {
                engine.pause()
            }
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        Log.i(TAG, "seek(index=$mediaItemIndex, pos=$positionMs)")
        if (queue.isEmpty()) return Futures.immediateVoidFuture()
        val target = if (mediaItemIndex == C.INDEX_UNSET) index else mediaItemIndex.coerceIn(0, queue.lastIndex)
        when {
            target == index && !ended && error == null -> {
                if (engine.playbackState != PlaybackState.IDLE) engine.seek(maxOf(0L, positionMs).toFloat())
            }
            target == index + 1 && !ended && error == null && nextQueuedId == queue[target].mediaId &&
                engine.playbackState != PlaybackState.IDLE -> {
                index = target
                engine.skipToNext()
            }
            else -> {
                index = target
                loadCurrent()
                if (playWhenReady) engine.play()
            }
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()

    private fun loadCurrent() {
        previewNote = null
        ended = false
        error = null
        engineState = PlaybackState.STALLED
        Log.i(TAG, "load track ${queue[index].mediaId} (index $index)")
        engine.load(product(index))
        queueNext()
    }

    private fun queueNext() {
        val next = queue.getOrNull(index + 1)
        if (next?.mediaId != nextQueuedId) {
            engine.setNext(next?.let { product(index + 1) })
            nextQueuedId = next?.mediaId
        }
    }

    private fun product(i: Int): MediaProduct {
        val item = queue[i]
        return MediaProduct(
            productType = ProductType.TRACK,
            productId = item.mediaId,
            sourceType = "ALBUM",
            sourceId = item.mediaMetadata.extras?.getString(EXTRA_ALBUM_ID),
        )
    }

    private fun onEngineEvent(event: Event) {
        when (event) {
            is Event.PlaybackStateChange -> {
                engineState = event.playbackState
                when (event.playbackState) {
                    PlaybackState.PLAYING -> playWhenReady = true
                    PlaybackState.NOT_PLAYING -> if (!ended) playWhenReady = false
                    else -> Unit
                }
            }
            is Event.MediaProductTransition -> {
                val id = event.mediaProduct.productId
                val found = when {
                    queue.getOrNull(index)?.mediaId == id -> index
                    queue.getOrNull(index + 1)?.mediaId == id -> index + 1
                    else -> queue.indexOfFirst { it.mediaId == id }
                }
                if (found >= 0) index = found
                ended = false
                val ctx = event.playbackContext as? PlaybackContext.Track
                Log.i(TAG, "now playing ${ctx?.productId}: ${ctx?.assetPresentation}, preview=${ctx?.previewReason}, ${ctx?.audioQuality} ${ctx?.audioCodec}")
                previewNote = when (ctx?.previewReason) {
                    null -> null
                    PreviewReason.HIGHER_ACCESS_TIER -> "Preview only: TIDAL limits third-party apps"
                    PreviewReason.SUBSCRIPTION -> "Preview only: needs a TIDAL subscription"
                    PreviewReason.PURCHASE -> "Preview only: needs purchase"
                }
                // The engine has moved its "next" into "current": queue the one after.
                nextQueuedId = null
                queueNext()
            }
            is Event.MediaProductEnded -> {
                if (queue.getOrNull(index)?.mediaId == event.mediaProduct.productId && index == queue.lastIndex) {
                    ended = true
                    playWhenReady = false
                }
            }
            is Event.Error -> {
                Log.e(TAG, "playback error ${event.errorCode}", event)
                playWhenReady = false
                error = PlaybackException(describe(event), event, PlaybackException.ERROR_CODE_REMOTE_ERROR)
            }
            else -> Unit
        }
        invalidateState()
    }

    private fun describe(e: Event.Error): String = when (e) {
        is Event.Error.ContentNotAvailableForSubscription ->
            "Your TIDAL subscription does not allow playing this track."
        is Event.Error.ContentNotAvailableInLocation -> "This track is not available in your country."
        is Event.Error.NotAllowed -> "TIDAL did not allow playback (${e.errorCode})."
        is Event.Error.MonthlyStreamQuotaExceeded -> "Monthly streaming limit reached."
        is Event.Error.Network -> "Network problem. Check the watch's Wi-Fi or LTE."
        is Event.Error.Retryable -> "Playback failed, try again (${e.errorCode})."
        else -> "Playback error (${e.errorCode})."
    }

    companion object {
        const val EXTRA_ALBUM_ID = "albumId"
        const val TAG = "TidalWear"
    }
}
