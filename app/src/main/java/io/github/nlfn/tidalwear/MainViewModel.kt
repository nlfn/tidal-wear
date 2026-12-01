package io.github.nlfn.tidalwear

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

sealed interface UiState {
    data object SignedOut : UiState
    data object WaitingForPhone : UiState
    data object Loading : UiState
    data class Albums(val albums: List<Album>) : UiState
    data class Error(val message: String, val canRetry: Boolean) : UiState
}

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val tokens = TokenStore(app)
    private val auth = TidalAuth(app, tokens, http)
    private val api = TidalApi(auth, http)

    private val _state = MutableStateFlow<UiState>(
        if (tokens.isSignedIn) UiState.Loading else UiState.SignedOut
    )
    val state: StateFlow<UiState> = _state

    init {
        if (tokens.isSignedIn) loadAlbums()
    }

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
        auth.signOut()
        _state.value = UiState.SignedOut
    }
}
