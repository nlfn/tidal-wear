package io.github.nlfn.tidalwear

import android.content.Context

/**
 * Stores OAuth tokens in app-private SharedPreferences.
 * Good enough for a first milestone; a later step can move this to
 * an encrypted DataStore backed by the Android Keystore.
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

    val isSignedIn: Boolean get() = refreshToken != null || accessToken != null

    fun clear() = prefs.edit().clear().apply()

    private companion object {
        const val KEY_ACCESS = "access_token"
        const val KEY_REFRESH = "refresh_token"
        const val KEY_EXPIRES = "expires_at"
    }
}
