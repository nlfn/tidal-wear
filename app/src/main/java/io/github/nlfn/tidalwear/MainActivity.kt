package io.github.nlfn.tidalwear

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.text.DateFormat
import java.util.Date
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.itemsIndexed
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Lets the playback notification (and the watch's media controls) show up.
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            MaterialTheme {
                AppNavigation(vm)
            }
        }
    }
}

private object Routes {
    const val HOME = "home"
    const val ALBUM = "album/{id}"
    const val PLAYER = "player"
    const val OUTPUT = "output"
    const val SETTINGS = "settings"
    const val DEVICE_LOGIN = "device_login"
    fun album(id: String) = "album/$id"
}

@Composable
private fun AppNavigation(vm: MainViewModel) {
    val nav = rememberSwipeDismissableNavController()
    val state by vm.state.collectAsStateWithLifecycle()
    val nowPlaying by vm.nowPlaying.collectAsStateWithLifecycle()

    SwipeDismissableNavHost(navController = nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(
                state = state,
                nowPlaying = nowPlaying,
                onSignIn = vm::signIn,
                onRetry = vm::loadAlbums,
                onSignOut = vm::signOut,
                onOpenAlbum = { nav.navigate(Routes.album(it.id)) },
                onOpenPlayer = { nav.navigate(Routes.PLAYER) },
                onOpenSettings = { nav.navigate(Routes.SETTINGS) },
            )
        }
        composable(Routes.ALBUM) { entry ->
            val albumId = entry.arguments?.getString("id").orEmpty()
            LaunchedEffect(albumId) { vm.loadTracks(albumId) }
            val tracks by vm.tracks.collectAsStateWithLifecycle()
            AlbumScreen(
                state = tracks,
                onRetry = { vm.loadTracks(albumId, force = true) },
                onPlay = { album, list, index ->
                    when (vm.playAlbum(album, list, index)) {
                        PlayResult.STARTED -> nav.navigate(Routes.PLAYER)
                        PlayResult.NEED_HEADPHONES -> nav.navigate(Routes.OUTPUT)
                        PlayResult.NEED_DEVICE_LOGIN -> nav.navigate(Routes.DEVICE_LOGIN)
                    }
                },
            )
        }
        composable(Routes.PLAYER) {
            val volume by vm.volume.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { vm.refreshVolume() }
            NowPlayingScreen(
                nowPlaying = nowPlaying,
                volume = volume,
                onVolume = vm::changeVolume,
                onPlayPause = vm::togglePlayPause,
                onNext = vm::next,
                onPrevious = vm::previous,
            )
        }
        composable(Routes.SETTINGS) {
            val settings by vm.settings.collectAsStateWithLifecycle()
            SettingsScreen(
                settings = settings,
                onBackend = vm::setBackend,
                onCycleQuality = vm::cycleQuality,
                onDeviceSignIn = { nav.navigate(Routes.DEVICE_LOGIN) },
                onDeviceSignOut = vm::deviceSignOut,
            )
        }
        composable(Routes.DEVICE_LOGIN) {
            val login by vm.deviceLogin.collectAsStateWithLifecycle()
            LaunchedEffect(Unit) { vm.startDeviceLogin() }
            DisposableEffect(Unit) { onDispose { vm.cancelDeviceLogin() } }
            LaunchedEffect(login) { if (login is DeviceLoginState.Done) nav.popBackStack() }
            DeviceLoginScreen(state = login, onRetry = vm::startDeviceLogin)
        }
        composable(Routes.OUTPUT) {
            OutputScreen(
                onContinue = {
                    vm.resumePendingPlay()
                    nav.popBackStack()
                    nav.navigate(Routes.PLAYER)
                },
            )
        }
    }
}

@Composable
private fun HomeScreen(
    state: UiState,
    nowPlaying: NowPlaying,
    onSignIn: () -> Unit,
    onRetry: () -> Unit,
    onSignOut: () -> Unit,
    onOpenAlbum: (Album) -> Unit,
    onOpenPlayer: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    when (state) {
        UiState.SignedOut -> Message(
            title = "Tidal Wear",
            body = "Sign in with TIDAL on your phone.\n$VERSION_LABEL",
            action = "Sign in" to onSignIn,
        )
        UiState.WaitingForPhone -> Message(
            title = "Check your phone",
            body = "Finish signing in to TIDAL on your phone, then come back.",
            showSpinner = true,
        )
        UiState.Loading -> Message(title = "Loading", body = "Fetching your albums...", showSpinner = true)
        is UiState.Error -> Message(
            title = "Something went wrong",
            body = state.message,
            action = if (state.canRetry) "Retry" to onRetry else "Sign in" to onSignIn,
        )
        is UiState.Albums -> AlbumList(state.albums, nowPlaying, onOpenAlbum, onOpenPlayer, onRetry, onSignOut, onOpenSettings)
    }
}

@Composable
private fun AlbumList(
    albums: List<Album>,
    nowPlaying: NowPlaying,
    onOpenAlbum: (Album) -> Unit,
    onOpenPlayer: () -> Unit,
    onRefresh: () -> Unit,
    onSignOut: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
    ) {
        ScalingLazyColumn(modifier = Modifier.fillMaxSize(), state = listState) {
            item { ListHeader { Text("Recent favorites") } }
            if (nowPlaying.hasMedia) {
                item {
                    Chip(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onOpenPlayer,
                        icon = {
                            Icon(
                                if (nowPlaying.isPlaying) PlayerIcons.Pause else PlayerIcons.Play,
                                contentDescription = null,
                            )
                        },
                        label = { Text("Now playing", maxLines = 1) },
                        secondaryLabel = { Text(nowPlaying.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
            if (albums.isEmpty()) {
                item {
                    Text(
                        "No favorite albums yet.",
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                    )
                }
            }
            items(albums, key = { it.id }) { album ->
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onOpenAlbum(album) },
                    colors = ChipDefaults.secondaryChipColors(),
                    label = { Text(album.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    secondaryLabel = album.artist?.let {
                        { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    },
                )
            }
            item { CompactChip(onClick = onRefresh, label = { Text("Refresh") }) }
            item {
                CompactChip(
                    onClick = onOpenSettings,
                    label = { Text("Playback settings") },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
            item {
                CompactChip(
                    onClick = onSignOut,
                    label = { Text("Sign out") },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
            item {
                Text(
                    VERSION_LABEL,
                    style = MaterialTheme.typography.caption3,
                    color = MaterialTheme.colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun AlbumScreen(
    state: TracksState,
    onRetry: () -> Unit,
    onPlay: (Album, List<Track>, Int) -> Unit,
) {
    when (state) {
        TracksState.Loading -> Message(title = "Loading", body = "Fetching tracks...", showSpinner = true)
        is TracksState.Error -> Message(title = "Could not load album", body = state.message, action = "Retry" to onRetry)
        is TracksState.Loaded -> {
            val listState = rememberScalingLazyListState()
            Scaffold(
                timeText = { TimeText() },
                positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
            ) {
                ScalingLazyColumn(modifier = Modifier.fillMaxSize(), state = listState) {
                    item {
                        ListHeader {
                            Text(state.album.title, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        }
                    }
                    if (state.tracks.isEmpty()) {
                        item { Text("No playable tracks.", textAlign = TextAlign.Center) }
                    } else {
                        item {
                            Chip(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { onPlay(state.album, state.tracks, 0) },
                                icon = { Icon(PlayerIcons.Play, contentDescription = null) },
                                label = { Text("Play album") },
                            )
                        }
                    }
                    itemsIndexed(state.tracks) { i, track ->
                        Chip(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { onPlay(state.album, state.tracks, i) },
                            colors = ChipDefaults.secondaryChipColors(),
                            label = { Text("${track.trackNumber}. ${track.title}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            secondaryLabel = track.durationMs?.let { ms -> { Text(formatDuration(ms)) } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NowPlayingScreen(
    nowPlaying: NowPlaying,
    volume: Volume,
    onVolume: (Int) -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
) {
    // Turning the crown changes the volume on this screen.
    val focus = remember { FocusRequester() }
    val crown = remember { floatArrayOf(0f) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Scaffold(timeText = { TimeText() }) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
                .onRotaryScrollEvent { e ->
                    crown[0] += e.verticalScrollPixels
                    if (crown[0] > CROWN_STEP_PX) { onVolume(+1); crown[0] = 0f }
                    if (crown[0] < -CROWN_STEP_PX) { onVolume(-1); crown[0] = 0f }
                    true
                }
                .focusRequester(focus)
                .focusable(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                nowPlaying.title.ifEmpty { "Nothing playing" },
                style = MaterialTheme.typography.title3,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                nowPlaying.error ?: nowPlaying.artist,
                style = MaterialTheme.typography.body2,
                color = if (nowPlaying.error != null) MaterialTheme.colors.error else MaterialTheme.colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (nowPlaying.note != null && nowPlaying.error == null) {
                Text(
                    nowPlaying.note,
                    style = MaterialTheme.typography.caption3,
                    color = Color(0xFFFFB74D),
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                )
            }
            Row(
                modifier = Modifier.padding(top = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onPrevious,
                    modifier = Modifier.size(ButtonDefaults.SmallButtonSize),
                    colors = ButtonDefaults.secondaryButtonColors(),
                ) { Icon(PlayerIcons.Previous, contentDescription = "Previous") }
                Box(contentAlignment = Alignment.Center) {
                    Button(onClick = onPlayPause, modifier = Modifier.size(ButtonDefaults.LargeButtonSize)) {
                        Icon(
                            if (nowPlaying.isPlaying) PlayerIcons.Pause else PlayerIcons.Play,
                            contentDescription = if (nowPlaying.isPlaying) "Pause" else "Play",
                        )
                    }
                    if (nowPlaying.isBuffering) {
                        CircularProgressIndicator(modifier = Modifier.size(ButtonDefaults.LargeButtonSize))
                    }
                }
                Button(
                    onClick = onNext,
                    modifier = Modifier.size(ButtonDefaults.SmallButtonSize),
                    colors = ButtonDefaults.secondaryButtonColors(),
                ) { Icon(PlayerIcons.Next, contentDescription = "Next") }
            }
            Row(
                modifier = Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = { onVolume(-1) },
                    modifier = Modifier.size(ButtonDefaults.ExtraSmallButtonSize),
                    colors = ButtonDefaults.secondaryButtonColors(),
                ) { Text("-") }
                Text(
                    "Vol ${volume.level * 100 / volume.max}%",
                    style = MaterialTheme.typography.caption2,
                )
                Button(
                    onClick = { onVolume(+1) },
                    modifier = Modifier.size(ButtonDefaults.ExtraSmallButtonSize),
                    colors = ButtonDefaults.secondaryButtonColors(),
                ) { Text("+") }
            }
        }
    }
}

private const val CROWN_STEP_PX = 40f

@Composable
private fun SettingsScreen(
    settings: PlaybackSettings,
    onBackend: (PlaybackBackend) -> Unit,
    onCycleQuality: () -> Unit,
    onDeviceSignIn: () -> Unit,
    onDeviceSignOut: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    val direct = settings.backend == PlaybackBackend.DIRECT
    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
    ) {
        ScalingLazyColumn(modifier = Modifier.fillMaxSize(), state = listState) {
            item { ListHeader { Text("Playback") } }
            item {
                Chip(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        onBackend(if (direct) PlaybackBackend.OFFICIAL_SDK else PlaybackBackend.DIRECT)
                    },
                    label = { Text("Engine") },
                    secondaryLabel = { Text(settings.backend.label, maxLines = 1) },
                )
            }
            if (direct) {
                item {
                    Chip(
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onCycleQuality,
                        colors = ChipDefaults.secondaryChipColors(),
                        label = { Text("Quality") },
                        secondaryLabel = { Text(settings.quality.label, maxLines = 1) },
                    )
                }
                item {
                    if (!settings.deviceConfigured) {
                        Text(
                            "This build has no device client id. See the README.",
                            style = MaterialTheme.typography.caption2,
                            color = MaterialTheme.colors.error,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth().padding(8.dp),
                        )
                    } else if (settings.deviceSignedIn) {
                        Chip(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = onDeviceSignOut,
                            colors = ChipDefaults.secondaryChipColors(),
                            label = { Text("Direct login") },
                            secondaryLabel = { Text("Signed in. Tap to sign out", maxLines = 1) },
                        )
                    } else {
                        Chip(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = onDeviceSignIn,
                            label = { Text("Direct login") },
                            secondaryLabel = { Text("Sign in with a code", maxLines = 1) },
                        )
                    }
                }
                item {
                    Text(
                        "Unofficial TIDAL API, as used by python-tidal. Plays are not reported to TIDAL.",
                        style = MaterialTheme.typography.caption3,
                        color = MaterialTheme.colors.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceLoginScreen(state: DeviceLoginState, onRetry: () -> Unit) {
    val context = LocalContext.current
    when (state) {
        DeviceLoginState.Idle, DeviceLoginState.Starting, DeviceLoginState.Done ->
            Message(title = "Direct login", body = "Asking TIDAL for a code...", showSpinner = true)
        is DeviceLoginState.Error -> Message(title = "Login failed", body = state.message, action = "Try again" to onRetry)
        is DeviceLoginState.ShowCode -> Scaffold(timeText = { TimeText() }) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
            ) {
                Text(
                    "On your phone, go to ${state.link.verificationUri}",
                    style = MaterialTheme.typography.caption2,
                    textAlign = TextAlign.Center,
                )
                Text(state.link.userCode, style = MaterialTheme.typography.title1, textAlign = TextAlign.Center)
                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                if (state.link.verificationUriComplete.isNotEmpty()) {
                    CompactChip(
                        onClick = { RemoteLink.openOnPhone(context, state.link.verificationUriComplete) },
                        label = { Text("Open on phone") },
                    )
                }
            }
        }
    }
}

@Composable
private fun OutputScreen(onContinue: () -> Unit) {
    val context = LocalContext.current
    Scaffold(timeText = { TimeText() }) {
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        ) {
            Text("No headphones", style = MaterialTheme.typography.title3, textAlign = TextAlign.Center)
            Text(
                "Connect Bluetooth headphones, then tap Play.",
                style = MaterialTheme.typography.body2,
                textAlign = TextAlign.Center,
            )
            CompactChip(onClick = { AudioOutput.openBluetoothSettings(context) }, label = { Text("Bluetooth") })
            CompactChip(
                onClick = onContinue,
                label = { Text("Play") },
                colors = ChipDefaults.secondaryChipColors(),
            )
        }
    }
}

@Composable
private fun Message(
    title: String,
    body: String,
    action: Pair<String, () -> Unit>? = null,
    showSpinner: Boolean = false,
) {
    Scaffold(timeText = { TimeText() }) {
        Box(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(title, style = MaterialTheme.typography.title3, textAlign = TextAlign.Center)
                Text(
                    body,
                    style = MaterialTheme.typography.body2,
                    textAlign = TextAlign.Center,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
                if (showSpinner) CircularProgressIndicator()
                if (action != null) {
                    Chip(onClick = action.second, label = { Text(action.first) })
                }
            }
        }
    }
}

/** For example "v0.2.2, build 14, 12/1/26 5:40 PM" (build time in the watch's time zone). */
private val VERSION_LABEL: String by lazy {
    val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        .format(Date(BuildConfig.BUILD_TIME_MS))
    "v${BuildConfig.VERSION_NAME}, build ${BuildConfig.BUILD_NUMBER}, $time"
}

private fun formatDuration(ms: Long): String {
    val total = ms / 1000
    return "%d:%02d".format(total / 60, total % 60)
}
