package io.github.nlfn.tidalwear

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

/**
 * TIDAL "limited input device" login, ported from python-tidal's
 * Session.login_oauth / get_link_login / _check_link_login / token_refresh
 * (tidalapi/session.py).
 *
 * The watch asks TIDAL for a short code, shows it, and polls until you have
 * entered it at link.tidal.com on any phone or computer. Unlike the
 * developer-app login in [TidalAuth], this uses a TIDAL device client id and
 * secret, which unlocks the v1 playbackinfo endpoint used by [TidalStreams].
 *
 * The client id and secret are not in the repo. They come from local.properties
 * or CI secrets as TIDAL_DEVICE_CLIENT_ID / TIDAL_DEVICE_CLIENT_SECRET.
 */
class DeviceAuth(context: Context, private val http: OkHttpClient) {

    class DeviceAuthException(message: String) : Exception(message)

    /** What python-tidal calls LinkLogin. */
    data class LinkLogin(
        val deviceCode: String,
        val userCode: String,
        val verificationUri: String,
        val verificationUriComplete: String,
        val expiresInSec: Long,
        val intervalSec: Long,
    )

    private val prefs = context.getSharedPreferences("tidal_device_session", Context.MODE_PRIVATE)
    private val refreshLock = Mutex()

    val isConfigured: Boolean get() = CLIENT_ID.isNotBlank() && CLIENT_SECRET.isNotBlank()
    val isSignedIn: Boolean get() = prefs.getString(KEY_REFRESH, null) != null
    val countryCode: String get() = prefs.getString(KEY_COUNTRY, null) ?: "US"
    val sessionId: String? get() = prefs.getString(KEY_SESSION, null)

    /** POST auth.tidal.com/v1/oauth2/device_authorization */
    suspend fun startLogin(): LinkLogin = withContext(Dispatchers.IO) {
        if (!isConfigured) {
            throw DeviceAuthException("No TIDAL_DEVICE_CLIENT_ID / TIDAL_DEVICE_CLIENT_SECRET was set at build time.")
        }
        val body = FormBody.Builder()
            .add("client_id", CLIENT_ID)
            .add("scope", SCOPE)
            .build()
        val json = post(DEVICE_AUTH_URL, body).let { (code, j) ->
            if (code !in 200..299) throw IOException("Device login failed (HTTP $code): ${j.toString().take(200)}")
            j
        }
        LinkLogin(
            deviceCode = json.getString("deviceCode"),
            userCode = json.getString("userCode"),
            verificationUri = json.optString("verificationUri", "link.tidal.com"),
            verificationUriComplete = json.optString("verificationUriComplete", ""),
            expiresInSec = json.optLong("expiresIn", 300L),
            intervalSec = json.optLong("interval", 2L).coerceAtLeast(1L),
        )
    }

    /** Polls the token endpoint until the user enters the code, or the code expires. */
    suspend fun awaitLogin(link: LinkLogin) {
        val deadline = System.currentTimeMillis() + link.expiresInSec * 1000L
        while (System.currentTimeMillis() < deadline) {
            val body = FormBody.Builder()
                .add("client_id", CLIENT_ID)
                .add("client_secret", CLIENT_SECRET)
                .add("device_code", link.deviceCode)
                .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
                .add("scope", SCOPE)
                .build()
            val (code, json) = withContext(Dispatchers.IO) { post(TOKEN_URL, body) }
            if (code in 200..299) {
                saveTokens(json)
                loadSession()
                return
            }
            when (json.optString("error")) {
                "authorization_pending", "slow_down", "" -> Unit
                "expired_token" -> break
                else -> throw DeviceAuthException(
                    "TIDAL refused the device login: ${json.optString("error")} ${json.optString("error_description")}".trim()
                )
            }
            delay(link.intervalSec * 1000L)
        }
        throw DeviceAuthException("The code expired before it was entered. Try again.")
    }

    /** Returns a valid access token, refreshing it first when it is close to expiry. */
    suspend fun validAccessToken(forceRefresh: Boolean = false): String = refreshLock.withLock {
        val current = prefs.getString(KEY_ACCESS, null)
        if (!forceRefresh && current != null && System.currentTimeMillis() < prefs.getLong(KEY_EXPIRES, 0L) - 60_000) {
            return@withLock current
        }
        val refresh = prefs.getString(KEY_REFRESH, null) ?: throw DeviceAuthException("Not signed in for direct playback.")
        val body = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refresh)
            .add("client_id", CLIENT_ID)
            .add("client_secret", CLIENT_SECRET)
            .build()
        val (code, json) = withContext(Dispatchers.IO) { post(TOKEN_URL, body) }
        if (code !in 200..299) {
            if (code in 400..401) signOut()
            throw DeviceAuthException("Direct playback login expired (HTTP $code). Please sign in again.")
        }
        saveTokens(json)
        prefs.getString(KEY_ACCESS, null) ?: throw DeviceAuthException("Token refresh returned no access token.")
    }

    fun signOut() = prefs.edit().clear().apply()

    /** GET api.tidal.com/v1/sessions: gives the country code used on every v1 call. */
    private suspend fun loadSession() = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url(TidalStreams.API_V1 + "sessions")
            .header("Authorization", "Bearer ${prefs.getString(KEY_ACCESS, null)}")
            .header("User-Agent", TidalStreams.USER_AGENT)
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("Could not read the TIDAL session (HTTP ${resp.code}).")
            val json = JSONObject(text)
            prefs.edit()
                .putString(KEY_SESSION, json.optString("sessionId"))
                .putString(KEY_COUNTRY, json.optString("countryCode", "US"))
                .putString(KEY_USER, json.optString("userId"))
                .apply()
        }
    }

    private fun saveTokens(json: JSONObject) {
        val edit = prefs.edit()
            .putString(KEY_ACCESS, json.getString("access_token"))
            .putLong(KEY_EXPIRES, System.currentTimeMillis() + json.optLong("expires_in", 3600L) * 1000L)
        // TIDAL may rotate refresh tokens; keep the old one when none comes back.
        json.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { edit.putString(KEY_REFRESH, it) }
        edit.commit()
    }

    private fun post(url: String, body: FormBody): Pair<Int, JSONObject> {
        val req = Request.Builder().url(url).post(body).header("User-Agent", TidalStreams.USER_AGENT).build()
        return http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            resp.code to (runCatching { JSONObject(text) }.getOrNull() ?: JSONObject())
        }
    }

    private companion object {
        const val DEVICE_AUTH_URL = "https://auth.tidal.com/v1/oauth2/device_authorization"
        const val TOKEN_URL = "https://auth.tidal.com/v1/oauth2/token"
        const val SCOPE = "r_usr w_usr w_sub"
        val CLIENT_ID: String = BuildConfig.TIDAL_DEVICE_CLIENT_ID
        val CLIENT_SECRET: String = BuildConfig.TIDAL_DEVICE_CLIENT_SECRET

        const val KEY_ACCESS = "access_token"
        const val KEY_REFRESH = "refresh_token"
        const val KEY_EXPIRES = "expires_at"
        const val KEY_SESSION = "session_id"
        const val KEY_COUNTRY = "country_code"
        const val KEY_USER = "user_id"
    }
}
