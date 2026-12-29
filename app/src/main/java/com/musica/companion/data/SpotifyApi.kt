package com.musica.companion.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Locale
import java.util.TimeZone
import kotlin.random.Random

/**
 * Read-only Spotify Web API client (Authorization Code with PKCE).
 *
 * Only metadata is requested: saved tracks, saved albums and playlist track
 * listings. No audio endpoints are used and no playback is accessed.
 */
object SpotifyApi {
    const val REDIRECT_URI = "musica-companion://callback"
    private const val SCOPES = "user-library-read playlist-read-private playlist-read-collaborative"
    private const val AUTHORIZE_URL = "https://accounts.spotify.com/authorize"
    private const val TOKEN_URL = "https://accounts.spotify.com/api/token"
    private const val API_URL = "https://api.spotify.com/v1"
    private const val MAX_RATE_LIMIT_RETRIES = 5
    private const val DEFAULT_RETRY_MS = 1500L

    fun codeVerifier(): String {
        val bytes = ByteArray(48)
        Random.nextBytes(bytes)
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"
        return bytes.joinToString("") { alphabet[it.toInt() and 0x3F].toString() }
    }

    fun codeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    fun authorizeUrl(clientId: String, verifier: String, state: String): String {
        val params = mapOf(
            "response_type" to "code",
            "client_id" to clientId,
            "scope" to SCOPES,
            "redirect_uri" to REDIRECT_URI,
            "state" to state,
            "code_challenge_method" to "S256",
            "code_challenge" to codeChallenge(verifier),
        )
        return AUTHORIZE_URL + "?" + params.entries.joinToString("&") { (k, v) ->
            "${enc(k)}=${enc(v)}"
        }
    }

    fun exchangeCode(clientId: String, code: String, verifier: String): String {
        val body = mapOf(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to REDIRECT_URI,
            "client_id" to clientId,
            "code_verifier" to verifier,
        ).entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

        val conn = open(TOKEN_URL, "POST") {
            doOutput = true
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                val reason = runCatching {
                    val json = JSONObject(response)
                    json.optString("error_description").takeIf { it.isNotBlank() }
                        ?: json.optString("error").takeIf { it.isNotBlank() }
                }.getOrNull()
                throw IllegalStateException(
                    "Spotify sign-in failed (HTTP $code)${reason?.let { ": $it" }.orEmpty()}",
                )
            }
            return JSONObject(response).getString("access_token")
        } finally {
            conn.disconnect()
        }
    }

    fun fetchLibrary(token: String, onProgress: (String) -> Unit): List<TrackRef> {
        val byId = LinkedHashMap<String, TrackRef>()

        fun add(track: JSONObject?) {
            if (track == null || track.isNull("id")) return
            val id = track.optString("id")
            val name = track.optString("name")
            if (id.isBlank() || name.isBlank()) return
            val artists = artistNames(track.optJSONArray("artists")) ?: "Unknown artist"
            val album = track.optJSONObject("album")?.optString("name").orEmpty()
            byId.putIfAbsent(id, TrackRef("spotify:$id", name, artists, album, ImportSource.SPOTIFY_API))
        }

        onProgress("Loading Liked Songs…")
        getPagedItems(token, "$API_URL/me/tracks?limit=50") { item ->
            add(item.optJSONObject("track"))
        }

        onProgress("Loading saved albums…")
        getPagedItems(token, "$API_URL/me/albums?limit=50") { item ->
            val album = item.optJSONObject("album") ?: return@getPagedItems
            val albumArtists = artistNames(album.optJSONArray("artists")) ?: "Unknown artist"
            val albumName = album.optString("name")
            val tracks = album.optJSONObject("tracks") ?: return@getPagedItems

            // Use each track's own artists (compilations and features differ from album artist).
            val addAlbumTrack: (JSONObject) -> Unit = add@{ t ->
                if (t.isNull("id")) return@add
                val id = t.optString("id")
                val title = t.optString("name")
                if (id.isBlank() || title.isBlank()) return@add
                val trackArtists = artistNames(t.optJSONArray("artists")) ?: albumArtists
                byId.putIfAbsent(
                    id,
                    TrackRef("spotify:$id", title, trackArtists, albumName, ImportSource.SPOTIFY_API),
                )
            }

            // The album object already contains the first page of tracks.
            tracks.optJSONArray("items")?.let { items ->
                for (i in 0 until items.length()) items.optJSONObject(i)?.let(addAlbumTrack)
            }
            tracks.optString("next").takeIf { it != "null" && it.isNotBlank() }?.let { next ->
                getPagedPages(token, next) { page ->
                    for (i in 0 until page.length()) page.optJSONObject(i)?.let(addAlbumTrack)
                }
            }
        }

        onProgress("Loading playlists…")
        getPagedItems(token, "$API_URL/me/playlists?limit=50") { item ->
            val id = item.optString("id")
            if (id.isBlank()) return@getPagedItems
            val name = item.optString("name")
            getPagedPages(
                token,
                "$API_URL/playlists/${enc(id)}/tracks?limit=50&fields=items(track(id,name,artists,album(name))),next",
            ) { page ->
                onProgress("Loading playlist: $name")
                for (i in 0 until page.length()) {
                    add(page.optJSONObject(i)?.optJSONObject("track"))
                }
            }
        }

        return byId.values.toList()
    }

    private fun artistNames(arr: JSONArray?): String? {
        if (arr == null) return null
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("name") }
            .filter { it.isNotBlank() }.joinToString(", ").takeIf { it.isNotBlank() }
    }

    /** Walks a Spotify paging object, calling [onPage] for each page of `items`. */
    private fun getPagedPages(token: String, startUrl: String, onPage: (JSONArray) -> Unit) {
        var next: String? = startUrl
        var retries = 0
        while (next != null) {
            val (status, body, retryAfterMs) = httpGet(token, next)
            if (status == 429) {
                if (retries >= MAX_RATE_LIMIT_RETRIES) {
                    throw IllegalStateException("Spotify rate limit exceeded after $MAX_RATE_LIMIT_RETRIES retries")
                }
                retries++
                Thread.sleep(retryAfterMs ?: DEFAULT_RETRY_MS)
                continue
            }
            if (status !in 200..299) {
                throw IllegalStateException("Spotify API returned HTTP $status: ${body.take(160)}")
            }
            retries = 0
            val page = JSONObject(body)
            page.optJSONArray("items")?.let(onPage)
            next = page.optString("next").takeIf { it != "null" && it.isNotBlank() }
        }
    }

    /** Walks a Spotify paging object, calling [onItem] for each entry in `items`. */
    private fun getPagedItems(token: String, startUrl: String, onItem: (JSONObject) -> Unit) {
        getPagedPages(token, startUrl) { page ->
            for (i in 0 until page.length()) page.optJSONObject(i)?.let(onItem)
        }
    }

    private fun httpGet(token: String, url: String): Triple<Int, String, Long?> {
        val conn = open(url, "GET") {
            setRequestProperty("Authorization", "Bearer $token")
        }
        try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            val retryAfter = if (code == 429) parseRetryAfter(conn.getHeaderField("Retry-After")) else null
            return Triple(code, body, retryAfter)
        } finally {
            conn.disconnect()
        }
    }

    /** Parses `Retry-After` in either delta-seconds or HTTP-date form, capped to 60 s. */
    private fun parseRetryAfter(header: String?): Long? {
        val value = header?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        value.toLongOrNull()?.let { return (it * 1000L).coerceIn(500L, 60_000L) }
        return try {
            val parsed = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("GMT") }
                .parse(value)
            if (parsed != null) (parsed.time - System.currentTimeMillis()).coerceIn(500L, 60_000L) else null
        } catch (_: Exception) {
            null
        }
    }

    private fun open(url: String, method: String, configure: HttpURLConnection.() -> Unit): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.instanceFollowRedirects = true
        conn.configure()
        return conn
    }

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")
}
