package io.github.nlfn.tidalwear

import android.content.Context
import android.net.Uri
import androidx.wear.phone.interactions.authentication.CodeChallenge
import androidx.wear.phone.interactions.authentication.CodeVerifier
import androidx.wear.phone.interactions.authentication.OAuthRequest
import androidx.wear.phone.interactions.authentication.OAuthResponse
import androidx.wear.phone.interactions.authentication.RemoteAuthClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * TIDAL login using OAuth 2.1 Authorization Code + PKCE.
 *
 * The watch cannot comfortably show a login page, so we use Wear OS
 * RemoteAuthClient: it opens TIDAL's login page on the paired phone, and
 * the phone hands the redirect (with the auth code) back to the watch.
 *
 * RemoteAuthClient always uses this redirect URI, which must be registered
 * in the TIDAL developer dashboard:
 *   https://wear.googleapis.com/3p_auth/io.github.nlfn.tidalwear
 *
 * Only the client ID is used. There is no client secret in the app.
 */
class TidalAuth(
    private val context: Context,
    private val tokens: TokenStore,
    private val http: OkHttpClient,
) {
    class AuthException(message: String) : Exception(message)

    private val refreshLock = Mutex()

    /** Opens login on the phone, waits for the result, then exchanges the code for tokens. */
    suspend fun signInOnPhone() {
        val clientId = BuildConfig.TIDAL_CLIENT_ID
        if (clientId.isBlank()) throw AuthException("No TIDAL_CLIENT_ID was set at build time.")

        val verifier = CodeVerifier()
        val state = UUID.randomUUID().toString()
        val authUrl = Uri.parse(AUTHORIZE_URL).buildUpon()
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("state", state)
            .build()

        // The builder adds client_id, redirect_uri, response_type=code,
        // code_challenge and code_challenge_method=S256.
        val request = OAuthRequest.Builder(context)
            .setAuthProviderUrl(authUrl)
            .setClientId(clientId)
            .setCodeChallenge(CodeChallenge(verifier))
            .build()

        // Use exactly the redirect_uri RemoteAuthClient put in the request.
        val redirectUri = request.requestUrl.getQueryParameter("redirect_uri")
            ?: "https://wear.googleapis.com/3p_auth/${context.packageName}"

        val responseUrl = requestOnPhone(request)
        val error = responseUrl.getQueryParameter("error")
        if (error != null) {
            val desc = responseUrl.getQueryParameter("error_description") ?: ""
            throw AuthException("TIDAL refused login: $error $desc".trim())
        }
        if (responseUrl.getQueryParameter("state") != state) {
            throw AuthException("Login response did not match the request (state mismatch).")
        }
        val code = responseUrl.getQueryParameter("code")
            ?: throw AuthException("Login finished without an authorization code.")

        exchange(
            FormBody.Builder()
                .add("grant_type", "authorization_code")
                .add("client_id", clientId)
                .add("code", code)
                .add("redirect_uri", redirectUri)
                .add("code_verifier", verifier.value)
                .build()
        )
    }

    /**
     * Returns a valid access token, refreshing it if it is about to expire
     * (or always, when [forceRefresh] is true). Safe to call from several
     * coroutines at once: only one refresh runs at a time.
     */
    suspend fun validAccessToken(forceRefresh: Boolean = false): String = refreshLock.withLock {
        val current = tokens.accessToken
        if (!forceRefresh && current != null && System.currentTimeMillis() < tokens.expiresAt - 60_000) {
            return@withLock current
        }
        val refresh = tokens.refreshToken ?: throw AuthException("Not signed in.")
        exchange(
            FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("client_id", BuildConfig.TIDAL_CLIENT_ID)
                .add("refresh_token", refresh)
                .build()
        )
        tokens.accessToken ?: throw AuthException("Token refresh returned no access token.")
    }

    fun signOut() = tokens.clear()

    private suspend fun requestOnPhone(request: OAuthRequest): Uri =
        suspendCancellableCoroutine { cont ->
            val client = RemoteAuthClient.create(context)
            val executor = Executors.newSingleThreadExecutor()
            cont.invokeOnCancellation {
                client.close()
                executor.shutdown()
            }
            client.sendAuthorizationRequest(
                request,
                executor,
                object : RemoteAuthClient.Callback() {
                    override fun onAuthorizationResponse(request: OAuthRequest, response: OAuthResponse) {
                        client.close()
                        executor.shutdown()
                        val url = response.responseUrl
                        if (url == null) {
                            cont.resumeWithException(AuthException("The phone returned an empty login response."))
                        } else {
                            cont.resume(url)
                        }
                    }

                    override fun onAuthorizationError(request: OAuthRequest, errorCode: Int) {
                        client.close()
                        executor.shutdown()
                        val reason = when (errorCode) {
                            RemoteAuthClient.ERROR_UNSUPPORTED -> "this watch or phone does not support remote login"
                            RemoteAuthClient.ERROR_PHONE_UNAVAILABLE -> "the phone is not connected"
                            else -> "error code $errorCode"
                        }
                        cont.resumeWithException(AuthException("Phone login failed: $reason."))
                    }
                }
            )
        }

    private suspend fun exchange(body: FormBody) = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(TOKEN_URL).post(body).build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                if (resp.code in 400..401) tokens.clear()
                throw IOException("Token request failed (HTTP ${resp.code}): ${text.take(200)}")
            }
            val json = JSONObject(text)
            tokens.accessToken = json.getString("access_token")
            json.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { tokens.refreshToken = it }
            tokens.expiresAt = System.currentTimeMillis() + json.optLong("expires_in", 3600L) * 1000L
            json.optString("user_id").takeIf { it.isNotEmpty() }?.let { tokens.userId = it }
            json.optString("scope").takeIf { it.isNotEmpty() }?.let { tokens.grantedScopes = it }
            if (body.size > 0 && body.value(0) == "authorization_code") tokens.requestedScopes = SCOPES
        }
    }

    companion object {
        const val AUTHORIZE_URL = "https://login.tidal.com/authorize"
        const val TOKEN_URL = "https://auth.tidal.com/v1/oauth2/token"

        /**
         * Must match scopes enabled for the app in the TIDAL developer dashboard.
         * "playback" is needed for full-length streaming. Changing this string makes
         * the app ask the user to sign in again.
         */
        const val SCOPES = "user.read collection.read playback"
    }
}
