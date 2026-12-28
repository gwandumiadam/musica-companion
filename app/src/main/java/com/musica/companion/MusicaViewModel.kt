package com.musica.companion

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.musica.companion.data.AuditReport
import com.musica.companion.data.ImportSource
import com.musica.companion.data.LibraryImporter
import com.musica.companion.data.LibraryRepository
import com.musica.companion.data.LocalAudio
import com.musica.companion.data.LocalMusicScanner
import com.musica.companion.data.SpotifyApi
import com.musica.companion.data.TrackRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream

data class UiState(
    val clientId: String = "",
    val snapshot: com.musica.companion.data.LibrarySnapshot? = null,
    val localFiles: List<LocalAudio> = emptyList(),
    val report: AuditReport? = null,
    val status: String? = null,
    val busy: Boolean = false,
    val permissionNeeded: Boolean = false,
)

class MusicaViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = LibraryRepository(app)
    private val prefs = app.getSharedPreferences("musica_companion", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    var clientId: String
        get() = _state.value.clientId
        set(value) {
            prefs.edit().putString("spotify_client_id", value.trim()).apply()
            _state.value = _state.value.copy(clientId = value)
        }

    init {
        val snapshot = repo.loadSnapshot()
        val local = repo.loadLocalCache()
        _state.value = UiState(
            clientId = prefs.getString("spotify_client_id", "").orEmpty(),
            snapshot = snapshot,
            localFiles = local,
            report = snapshot?.let { repo.audit(it, local) },
            permissionNeeded = !LocalMusicScanner.hasPermission(app),
        )
    }

    fun onPermissionResult(granted: Boolean) {
        if (granted) {
            refreshLocal()
        } else {
            _state.value = _state.value.copy(
                permissionNeeded = false,
                status = "Music access denied — enable it in Android Settings to scan local files",
            )
        }
    }

    fun refreshLocal() {
        val app = getApplication<Application>()
        if (!LocalMusicScanner.hasPermission(app)) {
            _state.value = _state.value.copy(permissionNeeded = true)
            return
        }
        _state.value = _state.value.copy(busy = true, status = "Scanning local music…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val files = LocalMusicScanner.scan(app)
                repo.saveLocalCache(files)
                val snapshot = _state.value.snapshot
                val report = snapshot?.let { repo.audit(it, files) }
                withContext(Dispatchers.Main) {
                    _state.value = _state.value.copy(
                        localFiles = files,
                        report = report,
                        busy = false,
                        status = "Found ${files.size} local audio files",
                        permissionNeeded = false,
                    )
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    _state.value = _state.value.copy(
                        busy = false,
                        status = "Could not scan local music: ${e.message}",
                    )
                }
            }
        }
    }

    /** Starts the Spotify OAuth PKCE flow and returns the browser URL to open. */
    fun beginSpotifySignIn(): String? {
        val id = clientId.trim()
        if (id.isBlank()) {
            _state.value = _state.value.copy(status = "Add your Spotify Client ID first")
            return null
        }
        val verifier = SpotifyApi.codeVerifier()
        val requestState = SpotifyApi.codeVerifier().take(24)
        prefs.edit()
            .putString("pkce_verifier", verifier)
            .putString("pkce_state", requestState)
            .apply()
        return SpotifyApi.authorizeUrl(id, verifier, requestState)
    }

    fun handleRedirectUri(uri: Uri?) {
        if (uri == null || uri.scheme != "musica-companion") return
        val code = uri.getQueryParameter("code")
        val returnedState = uri.getQueryParameter("state")
        val expectedState = prefs.getString("pkce_state", "")
        val verifier = prefs.getString("pkce_verifier", "")
        if (code == null || returnedState != expectedState || verifier == null) {
            _state.value = _state.value.copy(status = "Spotify sign-in was cancelled or did not match")
            return
        }
        prefs.edit().remove("pkce_verifier").remove("pkce_state").apply()
        _state.value = _state.value.copy(busy = true, status = "Reading your Spotify library…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val token = SpotifyApi.exchangeCode(clientId.trim(), code, verifier)
                val tracks = SpotifyApi.fetchLibrary(token) { progress ->
                    viewModelScope.launch(Dispatchers.Main) {
                        _state.value = _state.value.copy(status = progress)
                    }
                }
                applyImport(tracks, "Spotify library (read-only)")
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    _state.value = _state.value.copy(
                        busy = false,
                        status = "Spotify import failed: ${e.message}",
                    )
                }
            }
        }
    }

    fun importText(text: String) {
        val tracks = LibraryImporter.importFromText(text)
        if (tracks.isEmpty()) {
            _state.value = _state.value.copy(status = "No tracks found in that text")
            return
        }
        applyImport(tracks, "Imported list")
    }

    fun importFile(fileName: String, stream: InputStream) {
        _state.value = _state.value.copy(busy = true, status = "Reading $fileName…")
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val tracks = when {
                    fileName.endsWith(".zip", true) -> LibraryImporter.importFromZip(stream)
                    fileName.endsWith(".json", true) -> LibraryImporter.importFromJson(stream.bufferedReader().use { it.readText() })
                    else -> LibraryImporter.importFromText(stream.bufferedReader().use { it.readText() })
                }
                if (tracks.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        _state.value = _state.value.copy(busy = false, status = "No tracks found in $fileName")
                    }
                } else {
                    applyImport(tracks, fileName)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    _state.value = _state.value.copy(busy = false, status = "Could not read file: ${e.message}")
                }
            } finally {
                stream.close()
            }
        }
    }

    fun mergeImportedTracks(tracks: List<TrackRef>, label: String) = applyImport(tracks, label)

    private fun applyImport(tracks: List<TrackRef>, label: String) {
        val existing = _state.value.snapshot?.spotifyTracks.orEmpty()
        val merged = (existing + tracks).distinctBy { it.id }
        val snapshot = com.musica.companion.data.LibrarySnapshot(
            spotifyTracks = merged,
            importedAt = System.currentTimeMillis(),
            sourceLabel = label,
        )
        val local = _state.value.localFiles
        repo.saveSnapshot(snapshot)
        val report = repo.audit(snapshot, local)
        viewModelScope.launch(Dispatchers.Main) {
            _state.value = _state.value.copy(
                snapshot = snapshot,
                report = report,
                busy = false,
                status = "Imported ${tracks.size} tracks · ${merged.size} total in your library",
            )
        }
    }

    fun clearLibrary() {
        repo.clearSnapshot()
        val local = _state.value.localFiles
        _state.value = UiState(
            clientId = clientId,
            localFiles = local,
            permissionNeeded = !LocalMusicScanner.hasPermission(getApplication()),
            status = "Spotify library cleared",
        )
    }

    fun checklistText(): String = repo.exportChecklist(_state.value.report?.results.orEmpty())
}
