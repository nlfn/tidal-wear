package io.github.nlfn.tidalwear

import android.content.Context

/**
 * Stores OAuth tokens in app-private SharedPreferences.
 * Good enough for now; a later step can move this to an encrypted
 * DataStore backed by the Android Keystore.
 */
class TokenStore(context: Context) {
    private val prefs = context.getSharedPreferences("tidal_tokens", Context.MODE_PRIVATE)

    var accessToken: String?
        get() = prefs.getString(KEY_ACCESS, null)
        set(v) = prefs.edit().putString(KEY_ACCESS, v).apply()

    var refreshToken: String?
        get() = prefs.getString(KEY_REFRESH, null)
        set(v) = prefs.edit().putString(KEY_REFRESH, v).apply()

    /** Epoch millis when the access token expires. */
    var expiresAt: Long
        get() = prefs.getLong(KEY_EXPIRES, 0L)
        set(v) = prefs.edit().putLong(KEY_EXPIRES, v).apply()

    /** TIDAL user id from the token response (needed by the Player SDK). */
    var userId: String?
        get() = prefs.getString(KEY_USER, null)
        set(v) = prefs.edit().putString(KEY_USER, v).apply()

    /** Scopes TIDAL says it granted. */
    var grantedScopes: String?
        get() = prefs.getString(KEY_GRANTED, null)
        set(v) = prefs.edit().putString(KEY_GRANTED, v).apply()

    /** The scope string we asked for at sign-in. Used to force a new login when it changes. */
    var requestedScopes: String?
        get() = prefs.getString(KEY_REQUESTED, null)
        set(v) = prefs.edit().putString(KEY_REQUESTED, v).apply()

    val hasTokens: Boolean get() = refreshToken != null || accessToken != null

    val isSignedIn: Boolean get() = hasTokens && requestedScopes == TidalAuth.SCOPES

    fun clear() = prefs.edit().clear().apply()

    private companion object {
        const val KEY_ACCESS = "access_token"
        const val KEY_REFRESH = "refresh_token"
        const val KEY_EXPIRES = "expires_at"
        const val KEY_USER = "user_id"
        const val KEY_GRANTED = "granted_scopes"
        const val KEY_REQUESTED = "requested_scopes"
    }
}
