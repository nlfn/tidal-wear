package io.github.nlfn.tidalwear

import android.app.Application
import android.content.ComponentName
import android.media.AudioManager
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

sealed interface UiState {
    data object SignedOut : UiState
    data object WaitingForPhone : UiState
    data object Loading : UiState
    data class Albums(val albums: List<Album>) : UiState
    data class Error(val message: String, val canRetry: Boolean) : UiState
}

sealed interface TracksState {
    data object Loading : TracksState
    data class Loaded(val album: Album, val tracks: List<Track>) : TracksState
    data class Error(val message: String) : TracksState
}

data class NowPlaying(
    val hasMedia: Boolean = false,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val error: String? = null,
    val note: String? = null,
)

data class Volume(val level: Int = 0, val max: Int = 1)

data class PlaybackSettings(
    val backend: PlaybackBackend = PlaybackBackend.OFFICIAL_SDK,
    val quality: StreamQuality = StreamQuality.HIGH,
    val deviceSignedIn: Boolean = false,
    val deviceConfigured: Boolean = false,
)

/** The link.tidal.com code login used by the python-tidal style backend. */
sealed interface DeviceLoginState {
    data object Idle : DeviceLoginState
    data object Starting : DeviceLoginState
    data class ShowCode(val link: DeviceAuth.LinkLogin) : DeviceLoginState
    data object Done : DeviceLoginState
    data class Error(val message: String) : DeviceLoginState
}

enum class PlayResult { STARTED, NEED_HEADPHONES, NEED_DEVICE_LOGIN }

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val tidal = app as TidalWearApp
    private val tokens = tidal.tokens
    private val auth = tidal.auth
    private val api = tidal.api
    private val playbackPrefs = tidal.playbackPrefs
    private val deviceAuth = tidal.deviceAuth

    private val _state = MutableStateFlow<UiState>(
        if (tokens.isSignedIn) UiState.Loading else UiState.SignedOut
    )
    val state: StateFlow<UiState> = _state

    private val _tracks = MutableStateFlow<TracksState>(TracksState.Loading)
    val tracks: StateFlow<TracksState> = _tracks
    private var tracksFor: String? = null

    private val _nowPlaying = MutableStateFlow(NowPlaying())
    val nowPlaying: StateFlow<NowPlaying> = _nowPlaying

    private val audio = app.getSystemService(AudioManager::class.java) as AudioManager
    private val _volume = MutableStateFlow(Volume())
    val volume: StateFlow<Volume> = _volume

    private val _settings = MutableStateFlow(currentSettings())
    val settings: StateFlow<PlaybackSettings> = _settings

    private val _deviceLogin = MutableStateFlow<DeviceLoginState>(DeviceLoginState.Idle)
    val deviceLogin: StateFlow<DeviceLoginState> = _deviceLogin
    private var deviceLoginJob: Job? = null

    /** A play request held while we ask the user to connect headphones. */
    private var pendingPlay: (() -> Unit)? = null

    // Connection to PlaybackService's media session.
    private val controllerFuture: ListenableFuture<MediaController> =
        MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java)))
            .buildAsync()
    private var controller: MediaController? = null
    private val controllerActions = mutableListOf<(MediaController) -> Unit>()

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refreshNowPlaying(player)
    }

    init {
        if (tokens.isSignedIn) loadAlbums()
        controllerFuture.addListener({
            val c = runCatching { controllerFuture.get() }.getOrNull() ?: return@addListener
            controller = c
            c.addListener(playerListener)
            refreshNowPlaying(c)
            controllerActions.forEach { it(c) }
            controllerActions.clear()
        }, ContextCompat.getMainExecutor(app))
    }

    // ---- Login and favorites ----

    fun signIn() {
        _state.value = UiState.WaitingForPhone
        viewModelScope.launch {
            try {
                auth.signInOnPhone()
                loadAlbums()
            } catch (e: Exception) {
                _state.value = UiState.Error(e.message ?: "Login failed.", canRetry = false)
            }
        }
    }

    fun loadAlbums() {
        _state.value = UiState.Loading
        viewModelScope.launch {
            _state.value = try {
                UiState.Albums(api.recentFavoriteAlbums(limit = 10))
            } catch (e: TidalApi.UnauthorizedException) {
                auth.signOut()
                UiState.Error("Your TIDAL login expired. Please sign in again.", canRetry = false)
            } catch (e: Exception) {
                if (!tokens.isSignedIn) UiState.Error(e.message ?: "Please sign in again.", canRetry = false)
                else UiState.Error(e.message ?: "Could not load albums.", canRetry = true)
            }
        }
    }

    fun signOut() {
        withController { it.clearMediaItems() }
        auth.signOut()
        _state.value = UiState.SignedOut
    }

    fun album(id: String): Album? = (state.value as? UiState.Albums)?.albums?.firstOrNull { it.id == id }

    // ---- Playback settings and the python-tidal style login ----

    private fun currentSettings() = PlaybackSettings(
        backend = playbackPrefs.backend,
        quality = playbackPrefs.quality,
        deviceSignedIn = deviceAuth.isSignedIn,
        deviceConfigured = deviceAuth.isConfigured,
    )

    /** Switches backend. The playback service swaps its player when this setting changes. */
    fun setBackend(backend: PlaybackBackend) {
        playbackPrefs.backend = backend
        _settings.value = currentSettings()
    }

    fun cycleQuality() {
        val all = StreamQuality.entries
        playbackPrefs.quality = all[(playbackPrefs.quality.ordinal + 1) % all.size]
        _settings.value = currentSettings()
    }

    fun startDeviceLogin() {
        deviceLoginJob?.cancel()
        _deviceLogin.value = DeviceLoginState.Starting
        deviceLoginJob = viewModelScope.launch {
            _deviceLogin.value = try {
                val link = deviceAuth.startLogin()
                _deviceLogin.value = DeviceLoginState.ShowCode(link)
                deviceAuth.awaitLogin(link)
                DeviceLoginState.Done
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DeviceLoginState.Error(e.message ?: "Login failed.")
            }
            _settings.value = currentSettings()
        }
    }

    fun cancelDeviceLogin() {
        deviceLoginJob?.cancel()
        deviceLoginJob = null
        _deviceLogin.value = DeviceLoginState.Idle
    }

    fun deviceSignOut() {
        if (playbackPrefs.backend == PlaybackBackend.DIRECT) withController { it.clearMediaItems() }
        deviceAuth.signOut()
        _settings.value = currentSettings()
    }

    // ---- Album tracks ----

    fun loadTracks(albumId: String, force: Boolean = false) {
        if (!force && tracksFor == albumId && _tracks.value is TracksState.Loaded) return
        tracksFor = albumId
        val album = album(albumId) ?: Album(albumId, "Album", null, null)
        _tracks.value = TracksState.Loading
        viewModelScope.launch {
            _tracks.value = try {
                TracksState.Loaded(album, api.albumTracks(albumId))
            } catch (e: Exception) {
                TracksState.Error(e.message ?: "Could not load tracks.")
            }
        }
    }

    // ---- Playback ----

    /**
     * Starts playing [tracks] from [startIndex]. If no Bluetooth output is
     * connected the request is held until [resumePendingPlay]. The direct backend
     * needs its own login first.
     */
    fun playAlbum(album: Album, tracks: List<Track>, startIndex: Int): PlayResult {
        if (playbackPrefs.backend == PlaybackBackend.DIRECT && !deviceAuth.isSignedIn) {
            return PlayResult.NEED_DEVICE_LOGIN
        }
        val action = {
            val items = tracks.map { t ->
                MediaItem.Builder()
                    .setMediaId(t.id)
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(t.title)
                            .setArtist(album.artist)
                            .setAlbumTitle(album.title)
                            .setTrackNumber(t.trackNumber)
                            .setDurationMs(t.durationMs)
                            .setExtras(bundleOf(TidalSessionPlayer.EXTRA_ALBUM_ID to album.id))
                            .build()
                    )
                    .build()
            }
            withController { c ->
                c.setMediaItems(items, startIndex, 0L)
                c.prepare()
                c.play()
            }
        }
        if (!AudioOutput.hasBluetoothOutput(getApplication())) {
            pendingPlay = action
            return PlayResult.NEED_HEADPHONES
        }
        action()
        return PlayResult.STARTED
    }

    /** Runs the held play request (after headphones connect, or to use the watch speaker). */
    fun resumePendingPlay() {
        pendingPlay?.invoke()
        pendingPlay = null
    }

    fun refreshVolume() {
        _volume.value = Volume(
            audio.getStreamVolume(AudioManager.STREAM_MUSIC),
            audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1),
        )
    }

    /** [direction] +1 louder, -1 quieter. */
    fun changeVolume(direction: Int) {
        audio.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (direction > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
            0,
        )
        refreshVolume()
    }

    fun togglePlayPause() = withController { if (it.isPlaying || it.playWhenReady) it.pause() else it.play() }
    fun next() = withController { it.seekToNext() }
    fun previous() = withController { it.seekToPrevious() }

    private fun withController(action: (MediaController) -> Unit) {
        val c = controller
        if (c != null) action(c) else controllerActions += action
    }

    private fun refreshNowPlaying(p: Player) {
        val md = p.mediaMetadata
        _nowPlaying.value = NowPlaying(
            hasMedia = p.mediaItemCount > 0,
            title = md.title?.toString().orEmpty(),
            artist = md.artist?.toString().orEmpty(),
            album = md.albumTitle?.toString().orEmpty(),
            isPlaying = p.playWhenReady && p.playbackState != Player.STATE_ENDED,
            isBuffering = p.playbackState == Player.STATE_BUFFERING,
            error = p.playerError?.message,
            note = md.subtitle?.toString(),
        )
    }

    override fun onCleared() {
        controller?.removeListener(playerListener)
        MediaController.releaseFuture(controllerFuture)
        super.onCleared()
    }
}
