package io.github.nlfn.tidalwear

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

data class Album(
    val id: String,
    val title: String,
    val artist: String?,
    val addedAt: String?,
)

data class Track(
    val id: String,
    val title: String,
    val durationMs: Long?,
    val volumeNumber: Int,
    val trackNumber: Int,
)

/** Minimal client for TIDAL's official JSON:API at openapi.tidal.com/v2. */
class TidalApi(
    private val auth: TidalAuth,
    private val http: OkHttpClient,
) {
    class UnauthorizedException : IOException("TIDAL says the login is no longer valid.")

    /**
     * The user's most recently favorited albums, newest first.
     * GET /userCollectionAlbums/me/relationships/items?sort=-addedAt&include=items
     */
    suspend fun recentFavoriteAlbums(limit: Int = 10): List<Album> {
        val url = BASE.toHttpUrl().newBuilder()
            .addPathSegments("userCollectionAlbums/me/relationships/items")
            .addQueryParameter("sort", "-addedAt")
            .addQueryParameter("include", "items")
            .build()
        val doc = get(url)

        val ids = mutableListOf<Pair<String, String?>>()
        val data = doc.optJSONArray("data") ?: JSONArray()
        for (i in 0 until minOf(limit, data.length())) {
            val item = data.getJSONObject(i)
            val addedAt = item.optJSONObject("meta")?.optString("addedAt")?.takeIf { it.isNotEmpty() }
            ids += item.getString("id") to addedAt
        }
        if (ids.isEmpty()) return emptyList()

        val titles = mutableMapOf<String, String>()
        doc.optJSONArray("included")?.forEachObject { res ->
            if (res.optString("type") == "albums") {
                val attrs = res.optJSONObject("attributes")
                titles[res.getString("id")] = attrs?.optString("title").orEmpty()
            }
        }

        // Artist names need a second call; if it fails we still show titles.
        val artists = runCatching { artistNames(ids.map { it.first }) }.getOrDefault(emptyMap())

        return ids.map { (id, addedAt) ->
            Album(
                id = id,
                title = titles[id]?.takeIf { it.isNotBlank() } ?: "Album $id",
                artist = artists[id],
                addedAt = addedAt,
            )
        }
    }

    /**
     * All playable tracks on an album, in album order.
     * GET /albums/{id}/relationships/items?include=items (follows links.next for long albums)
     */
    suspend fun albumTracks(albumId: String): List<Track> {
        val tracks = mutableListOf<Track>()
        var url: HttpUrl? = BASE.toHttpUrl().newBuilder()
            .addPathSegment("albums")
            .addPathSegment(albumId)
            .addPathSegments("relationships/items")
            .addQueryParameter("include", "items")
            .build()
        var pages = 0
        while (url != null && pages < MAX_PAGES) {
            val doc = get(url)
            pages++

            val attrsById = mutableMapOf<String, JSONObject>()
            doc.optJSONArray("included")?.forEachObject { res ->
                if (res.optString("type") == "tracks") {
                    res.optJSONObject("attributes")?.let { attrsById[res.getString("id")] = it }
                }
            }
            doc.optJSONArray("data")?.forEachObject { ref ->
                if (ref.optString("type") != "tracks") return@forEachObject // skip videos
                val id = ref.getString("id")
                val attrs = attrsById[id]
                val meta = ref.optJSONObject("meta")
                tracks += Track(
                    id = id,
                    title = attrs?.optString("title")?.takeIf { it.isNotBlank() } ?: "Track $id",
                    durationMs = attrs?.optString("duration")?.let { iso ->
                        runCatching { java.time.Duration.parse(iso).toMillis() }.getOrNull()
                    },
                    volumeNumber = meta?.optInt("volumeNumber", 1) ?: 1,
                    trackNumber = meta?.optInt("trackNumber", tracks.size + 1) ?: (tracks.size + 1),
                )
            }

            val next = doc.optJSONObject("links")?.optString("next")?.takeIf { it.isNotEmpty() }
            url = next?.let { (if (it.startsWith("http")) it else BASE + it).toHttpUrlOrNull() }
        }
        return tracks
    }

    /** GET /albums?filter[id]=...&include=artists, returns albumId to "Artist A, Artist B". */
    private suspend fun artistNames(albumIds: List<String>): Map<String, String> {
        val b = BASE.toHttpUrl().newBuilder().addPathSegment("albums").addQueryParameter("include", "artists")
        albumIds.forEach { b.addQueryParameter("filter[id]", it) }
        val doc = get(b.build())

        val artistById = mutableMapOf<String, String>()
        doc.optJSONArray("included")?.forEachObject { res ->
            if (res.optString("type") == "artists") {
                artistById[res.getString("id")] = res.optJSONObject("attributes")?.optString("name").orEmpty()
            }
        }
        val result = mutableMapOf<String, String>()
        doc.optJSONArray("data")?.forEachObject { album ->
            val rel = album.optJSONObject("relationships")?.optJSONObject("artists")?.optJSONArray("data")
            val names = mutableListOf<String>()
            rel?.forEachObject { ref -> artistById[ref.optString("id")]?.takeIf { it.isNotBlank() }?.let(names::add) }
            if (names.isNotEmpty()) result[album.getString("id")] = names.joinToString(", ")
        }
        return result
    }

    private suspend fun get(url: HttpUrl): JSONObject = withContext(Dispatchers.IO) {
        val token = auth.validAccessToken()
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.api+json")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (resp.code == 401) throw UnauthorizedException()
            if (!resp.isSuccessful) throw IOException("TIDAL API error (HTTP ${resp.code}): ${text.take(200)}")
            JSONObject(text)
        }
    }

    private inline fun JSONArray.forEachObject(block: (JSONObject) -> Unit) {
        for (i in 0 until length()) optJSONObject(i)?.let(block)
    }

    private companion object {
        const val BASE = "https://openapi.tidal.com/v2"
        const val MAX_PAGES = 10
    }
}
