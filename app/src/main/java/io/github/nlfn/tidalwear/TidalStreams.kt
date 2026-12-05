package io.github.nlfn.tidalwear

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.Base64

/**
 * Gets a playable stream for a track, ported from python-tidal's
 * Track.get_stream, Stream and StreamManifest (tidalapi/media.py).
 *
 * GET api.tidal.com/v1/tracks/{id}/playbackinfopostpaywall returns a base64
 * manifest in one of two formats:
 *  - BTS (application/vnd.tidal.bts): JSON with direct file URLs. Usual for
 *    LOW, HIGH and LOSSLESS. ExoPlayer plays the first URL as a plain file.
 *  - MPD (application/dash+xml): an MPEG-DASH manifest. ExoPlayer plays it
 *    directly from a data: URI, so no segment stitching is needed (python-tidal
 *    builds segment lists itself because it has no DASH player).
 *
 * Encrypted streams are refused, like python-tidal, which does not decrypt.
 */
class TidalStreams(private val auth: DeviceAuth, private val http: OkHttpClient) {

    class StreamException(message: String) : IOException(message)

    data class Stream(
        /** A file URL (BTS) or a data: URI holding the DASH manifest (MPD). */
        val uri: String,
        /** Set for DASH so ExoPlayer picks its DASH source; null for plain files. */
        val mimeType: String?,
        /** For example "LOSSLESS FLAC 16-bit 44.1 kHz". */
        val label: String,
        val isPreview: Boolean,
    )

    suspend fun stream(trackId: String, quality: StreamQuality): Stream = withContext(Dispatchers.IO) {
        val json = try {
            playbackInfo(trackId, quality, auth.validAccessToken())
        } catch (e: UnauthorizedException) {
            playbackInfo(trackId, quality, auth.validAccessToken(forceRefresh = true))
        }
        parse(json)
    }

    private class UnauthorizedException : IOException()

    private fun playbackInfo(trackId: String, quality: StreamQuality, token: String): JSONObject {
        val url = (API_V1 + "tracks/$trackId/playbackinfopostpaywall").toHttpUrl().newBuilder()
            .addQueryParameter("playbackmode", "STREAM")
            .addQueryParameter("audioquality", quality.apiValue)
            .addQueryParameter("assetpresentation", "FULL")
            .addQueryParameter("countryCode", auth.countryCode)
            .apply { auth.sessionId?.takeIf { it.isNotEmpty() }?.let { addQueryParameter("sessionId", it) } }
            .build()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("User-Agent", USER_AGENT)
            .header("x-tidal-client-version", CLIENT_VERSION)
            .build()
        return http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            when {
                resp.code == 401 -> throw UnauthorizedException()
                resp.code == 404 -> throw StreamException("TIDAL has no stream for this track.")
                resp.code == 429 -> throw StreamException("TIDAL rate limit, try again in a minute.")
                !resp.isSuccessful -> throw StreamException("playbackinfo failed (HTTP ${resp.code}): ${text.take(160)}")
            }
            JSONObject(text)
        }
    }

    companion object {
        const val API_V1 = "https://api.tidal.com/v1/"

        // Same values python-tidal sends (tidalapi/request.py).
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 12; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/91.0.4472.114 Safari/537.36"
        const val CLIENT_VERSION = "2025.7.16"

        const val MIME_BTS = "application/vnd.tidal.bts"
        const val MIME_MPD = "application/dash+xml"

        /** Turns a playbackinfo response into something ExoPlayer can play. */
        fun parse(json: JSONObject): Stream {
            val manifestMime = json.optString("manifestMimeType")
            val manifest = json.optString("manifest")
            if (manifest.isEmpty()) throw StreamException("TIDAL returned no manifest.")
            val quality = json.optString("audioQuality")
            val preview = json.optString("assetPresentation") == "PREVIEW"
            val resolution = if (json.has("bitDepth") && json.has("sampleRate")) {
                " ${json.optInt("bitDepth")}-bit ${json.optInt("sampleRate") / 1000.0} kHz"
            } else {
                ""
            }

            return when {
                manifestMime.contains(MIME_MPD) -> {
                    val xml = String(Base64.getDecoder().decode(manifest), Charsets.UTF_8)
                    if (xml.contains("ContentProtection")) throw StreamException("This stream is encrypted (DRM).")
                    val codec = Regex("codecs=\"([^\"]+)\"").find(xml)?.groupValues?.get(1).orEmpty()
                    Stream(
                        uri = "data:$MIME_MPD;base64,$manifest",
                        mimeType = MIME_MPD,
                        label = "$quality ${codecName(codec)}$resolution (DASH)".trim(),
                        isPreview = preview,
                    )
                }
                manifestMime.contains(MIME_BTS) -> {
                    val bts = JSONObject(String(Base64.getDecoder().decode(manifest), Charsets.UTF_8))
                    val encryption = bts.optString("encryptionType", "NONE")
                    if (encryption.isNotEmpty() && encryption != "NONE") {
                        throw StreamException("This stream is encrypted ($encryption).")
                    }
                    val url = bts.optJSONArray("urls")?.optString(0).orEmpty()
                    if (url.isEmpty()) throw StreamException("The stream manifest has no URL.")
                    Stream(
                        uri = url,
                        mimeType = null,
                        label = "$quality ${codecName(bts.optString("codecs"))}$resolution".trim(),
                        isPreview = preview,
                    )
                }
                else -> throw StreamException("Unknown manifest type: $manifestMime")
            }
        }

        private fun codecName(codecs: String): String = when {
            codecs.contains("flac", ignoreCase = true) -> "FLAC"
            codecs.contains("mp4a", ignoreCase = true) -> "AAC"
            codecs.contains("mp3", ignoreCase = true) -> "MP3"
            else -> codecs.uppercase().substringBefore('.')
        }
    }
}
