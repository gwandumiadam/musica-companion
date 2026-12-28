package com.musica.companion.data

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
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
        return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            .getString("access_token")
    }

    fun fetchLibrary(token: String, onProgress: (String) -> Unit): List<TrackRef> {
        val byId = LinkedHashMap<String, TrackRef>()

        fun add(track: JSONObject?) {
            if (track == null || track.isNull("id")) return
            val id = track.optString("id")
            val name = track.optString("name")
            if (id.isBlank() || name.isBlank()) return
            val artists = track.optJSONArray("artists")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("name") }
                    .filter { it.isNotBlank() }.joinToString(", ")
            } ?: "Unknown artist"
            val album = track.optJSONObject("album")?.optString("name").orEmpty()
            byId.putIfAbsent(id, TrackRef("spotify:$id", name, artists, album, ImportSource.SPOTIFY_API))
        }

        onProgress("Loading Liked Songs…")
        getPaged(token, "$API_URL/me/tracks?limit=50") { item ->
            add(item.optJSONObject("track"))
        }

        onProgress("Loading saved albums…")
        getPaged(token, "$API_URL/me/albums?limit=50") { item ->
            val album = item.optJSONObject("album") ?: return@getPaged
            val albumArtists = album.optJSONArray("artists")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("name") }
                    .joinToString(", ")
            } ?: "Unknown artist"
            val albumName = album.optString("name")
            val tracks = album.optJSONObject("tracks")
            if (tracks != null) {
                fun addAlbumTrack(t: JSONObject) {
                    if (t.isNull("id")) return
                    val id = t.optString("id")
                    val title = t.optString("name")
                    if (id.isBlank() || title.isBlank()) return
                    byId.putIfAbsent(
                        id,
                        TrackRef("spotify:$id", title, albumArtists, albumName, ImportSource.SPOTIFY_API),
                    )
                }

                // The album object already contains the first page of tracks.
                tracks.optJSONArray("items")?.let { items ->
                    for (i in 0 until items.length()) {
                        items.optJSONObject(i)?.let { addAlbumTrack(it) }
                    }
                }
                var next: String? = tracks.optString("next").takeIf { it != "null" && it.isNotBlank() }
                while (next != null) {
                    val (status, body) = httpGet(token, next)
                    if (status == 429) {
                        Thread.sleep(1500)
                        continue
                    }
                    if (status !in 200..299) {
                        throw IllegalStateException("Spotify API returned HTTP $status")
                    }
                    val page = JSONObject(body)
                    page.optJSONArray("items")?.let { items ->
                        for (i in 0 until items.length()) {
                            items.optJSONObject(i)?.let { addAlbumTrack(it) }
                        }
                    }
                    next = page.optString("next").takeIf { it != "null" && it.isNotBlank() }
                }
            }
        }

        onProgress("Loading playlists…")
        getPaged(token, "$API_URL/me/playlists?limit=50") { item ->
            val id = item.optString("id")
            if (id.isBlank()) return@getPaged
            val name = item.optString("name")
            var next: String? = "$API_URL/playlists/$id/tracks?limit=50&fields=items(track(id,name,artists,album(name))),next"
            while (next != null) {
                val page = JSONObject(httpGet(token, next).second)
                val items = page.optJSONArray("items")
                if (items != null) {
                    onProgress("Loading playlist: $name")
                    for (i in 0 until items.length()) {
                        add(items.optJSONObject(i)?.optJSONObject("track"))
                    }
                }
                next = page.optString("next").takeIf { it != "null" && it.isNotBlank() }
            }
        }

        return byId.values.toList()
    }

    /** Walks a Spotify paging object, calling [onItem] for each entry in `items`. */
    private fun getPaged(token: String, startUrl: String, onItem: (JSONObject) -> Unit) {
        var next: String? = startUrl
        while (next != null) {
            val (status, body) = httpGet(token, next)
            if (status == 429) {
                Thread.sleep(1500)
                continue
            }
            if (status !in 200..299) {
                throw IllegalStateException("Spotify API returned HTTP $status")
            }
            val page = JSONObject(body)
            val items = page.optJSONArray("items")
            if (items != null) {
                for (i in 0 until items.length()) {
                    items.optJSONObject(i)?.let(onItem)
                }
            }
            next = page.optString("next").takeIf { it != "null" && it.isNotBlank() }
        }
    }

    private fun httpGet(token: String, url: String): Pair<Int, String> {
        val conn = open(url, "GET") {
            setRequestProperty("Authorization", "Bearer $token")
        }
        val body = when (val code = conn.responseCode) {
            in 200..299 -> conn.inputStream.bufferedReader().use { it.readText() }
            else -> conn.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
        }
        return conn.responseCode to body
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
