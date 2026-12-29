package com.musica.companion

import com.musica.companion.data.SpotifyApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class SpotifyApiTest {

    @Test
    fun pkceChallengeMatchesRfc7636Vector() {
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            SpotifyApi.codeChallenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
    }

    @Test
    fun authorizeUrlEncodesParametersAndUsesReadOnlyScopes() {
        val url = SpotifyApi.authorizeUrl("client123", "verifier-value", "state-value")
        assertTrue(url.startsWith("https://accounts.spotify.com/authorize?"))
        val query = url.substringAfter('?').split('&').associate { part ->
            val (k, v) = part.split('=', limit = 2)
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }
        assertEquals("client123", query["client_id"])
        assertEquals("musica-companion://callback", query["redirect_uri"])
        assertEquals("S256", query["code_challenge_method"])
        assertEquals("state-value", query["state"])
        assertEquals("user-library-read playlist-read-private playlist-read-collaborative", query["scope"])
    }
}
