package io.github.nlfn.tidalwear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CircularProgressIndicator
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                val state by vm.state.collectAsStateWithLifecycle()
                App(
                    state = state,
                    onSignIn = vm::signIn,
                    onRetry = vm::loadAlbums,
                    onSignOut = vm::signOut,
                )
            }
        }
    }
}

@Composable
private fun App(
    state: UiState,
    onSignIn: () -> Unit,
    onRetry: () -> Unit,
    onSignOut: () -> Unit,
) {
    when (state) {
        UiState.SignedOut -> Message(
            title = "Tidal Wear",
            body = "Sign in with TIDAL on your phone.",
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
        is UiState.Albums -> AlbumList(state.albums, onRetry, onSignOut)
    }
}

@Composable
private fun AlbumList(albums: List<Album>, onRefresh: () -> Unit, onSignOut: () -> Unit) {
    val listState = rememberScalingLazyListState()
    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
    ) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = listState,
        ) {
            item { ListHeader { Text("Recent favorites") } }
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
                    onClick = { /* Playback comes in a later milestone */ },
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
                    onClick = onSignOut,
                    label = { Text("Sign out") },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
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
                Text(body, style = MaterialTheme.typography.body2, textAlign = TextAlign.Center, maxLines = 4,
                    overflow = TextOverflow.Ellipsis)
                if (showSpinner) CircularProgressIndicator()
                if (action != null) {
                    Chip(onClick = action.second, label = { Text(action.first) })
                }
            }
        }
    }
}
