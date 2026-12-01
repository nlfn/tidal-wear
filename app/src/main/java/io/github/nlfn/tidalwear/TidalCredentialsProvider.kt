package io.github.nlfn.tidalwear

import android.util.Log
import com.tidal.sdk.auth.CredentialsProvider
import com.tidal.sdk.auth.model.AuthResult
import com.tidal.sdk.auth.model.Credentials
import com.tidal.sdk.common.RetryableError
import com.tidal.sdk.common.TidalMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow

/**
 * Bridges our own OAuth tokens (from the phone login) to the TIDAL Player SDK,
 * which expects a CredentialsProvider from TIDAL's Auth SDK.
 */
class TidalCredentialsProvider(
    private val auth: TidalAuth,
    private val tokens: TokenStore,
) : CredentialsProvider {

    private val messages = MutableSharedFlow<TidalMessage>()
    override val bus: Flow<TidalMessage> = messages

    override suspend fun getCredentials(apiErrorSubStatus: String?): AuthResult<Credentials> =
        try {
            // A sub-status means the API rejected the current token: get a fresh one.
            if (apiErrorSubStatus != null) Log.w(TAG, "player asked for new token, subStatus=$apiErrorSubStatus")
            val token = auth.validAccessToken(forceRefresh = apiErrorSubStatus != null)
            Log.i(TAG, "credentials: user=${tokens.userId != null}, scopes=${tokens.grantedScopes}")
            AuthResult.Success(
                Credentials(
                    clientId = BuildConfig.TIDAL_CLIENT_ID,
                    requestedScopes = scopeSet(TidalAuth.SCOPES),
                    clientUniqueKey = null,
                    grantedScopes = scopeSet(tokens.grantedScopes ?: TidalAuth.SCOPES),
                    userId = tokens.userId,
                    expires = tokens.expiresAt / 1000L,
                    token = token,
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "credentials failed", e)
            AuthResult.Failure(RetryableError(code = "tidal-wear-auth", throwable = e))
        }

    override fun isUserLoggedIn(): Boolean = tokens.isSignedIn

    private companion object {
        const val TAG = "TidalWear"
    }

    private fun scopeSet(scopes: String): Set<String> =
        scopes.split(' ', ',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
}
