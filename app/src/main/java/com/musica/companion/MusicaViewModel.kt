package com.musica.companion

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import com.musica.companion.data.AuditReport
import com.musica.companion.data.LibraryImporter
import com.musica.companion.data.LibraryRepository
import com.musica.companion.data.LibrarySnapshot
import com.musica.companion.data.LocalAudio
import com.musica.companion.data.LocalMusicScanner
import com.musica.companion.data.SpotifyApi
import com.musica.companion.data.TrackRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.InputStream

data class UiState(
    val clientId: String = "",
    val snapshot: LibrarySnapshot? = null,
    val localFiles: List<LocalAudio> = emptyList(),
    val report: AuditReport? = null,
    val status: String? = null,
    val busy: Boolean = false,
    val permissionNeeded: Boolean = false,
)

class MusicaViewModel(app: Application) : AndroidViewModel(app) {

    private val repo = LibraryRepository(app)
    private val prefs = app.getSharedPreferences("musica_companion", Context.MODE_PRIVATE)

    /** Serializes cache reads/writes and audits so overlapping actions cannot produce a stale report. */
    private val workLock = Mutex()

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private var statusClearJob: Job? = null
    private var lastKnownPermission: Boolean? = null

    var clientId: String
        get() = _state.value.clientId
        set(value) {
            prefs.edit().putString("spotify_client_id", value.trim()).apply()
            setState { it.copy(clientId = value) }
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
        lastKnownPermission = LocalMusicScanner.hasPermission(app)
    }

    /** Atomic read-modify-write; safe from both Main and IO threads. Auto-expires idle status messages. */
    private fun setState(transform: (UiState) -> UiState) {
        _state.update(transform)
        val current = _state.value
        if (current.status != null && !current.busy) {
            val message = current.status
            statusClearJob?.cancel()
            statusClearJob = viewModelScope.launch {
                delay(STATUS_VISIBLE_MS)
                _state.update { s ->
                    if (s.status == message && !s.busy) s.copy(status = null) else s
                }
            }
        }
    }

    /** Detects music permission being revoked in Android Settings while the app is away. */
    fun checkPermissionOnForeground() {
        val granted = LocalMusicScanner.hasPermission(getApplication<Application>())
        val previous = lastKnownPermission
        lastKnownPermission = granted
        if (previous == true && !granted) {
            setState {
                it.copy(
                    permissionNeeded = true,
                    status = "Music access was turned off in Settings — allow access to scan local music",
                )
            }
        }
    }

    fun reportStatus(message: String) {
        setState { it.copy(status = message) }
    }

    fun onPermissionResult(granted: Boolean) {
        lastKnownPermission = granted
        if (granted) {
            refreshLocal()
        } else {
            setState {
                it.copy(
                    permissionNeeded = false,
                    status = "Music access denied — enable it in Android Settings to scan local files",
                )
            }
        }
    }

    fun refreshLocal() {
        val app = getApplication<Application>()
        if (!LocalMusicScanner.hasPermission(app)) {
            setState { it.copy(permissionNeeded = true) }
            return
        }
        setState { it.copy(busy = true, status = "Scanning local music…") }
        viewModelScope.launch(Dispatchers.IO) {
            workLock.withLock {
                try {
                    val files = LocalMusicScanner.scan(app)
                    repo.saveLocalCache(files)
                    val snapshot = _state.value.snapshot
                    val report = snapshot?.let { repo.audit(it, files) }
                    setState {
                        it.copy(
                            localFiles = files,
                            report = report,
                            busy = false,
                            status = "Found ${files.size} local audio files",
                            permissionNeeded = false,
                        )
                    }
                } catch (e: Exception) {
                    setState {
                        it.copy(
                            busy = false,
                            status = "Could not scan local music: ${e.message}",
                        )
                    }
                }
            }
        }
    }

    /** Starts the Spotify OAuth PKCE flow and returns the browser URL to open. */
    fun beginSpotifySignIn(): String? {
        val id = clientId.trim()
        if (id.isBlank()) {
            setState { it.copy(status = "Add your Spotify Client ID first") }
            return null
        }
        val verifier = SpotifyApi.codeVerifier()
        val requestState = SpotifyApi.codeVerifier().take(24)
        prefs.edit()
            .putString("pkce_verifier", verifier)
            .putString("pkce_state", requestState)
            .commit()
        return SpotifyApi.authorizeUrl(id, verifier, requestState)
    }

    fun handleRedirectUri(uri: Uri?) {
        if (uri == null || uri.scheme != "musica-companion") return
        val code = uri.getQueryParameter("code")
        val returnedState = uri.getQueryParameter("state")
        val expectedState = prefs.getString("pkce_state", "")
        val verifier = prefs.getString("pkce_verifier", "")
        if (code == null || returnedState != expectedState || verifier == null) {
            setState { it.copy(status = "Spotify sign-in was cancelled or did not match") }
            return
        }
        prefs.edit().remove("pkce_verifier").remove("pkce_state").apply()
        setState { it.copy(busy = true, status = "Reading your Spotify library…") }
        viewModelScope.launch(Dispatchers.IO) {
            workLock.withLock {
                try {
                    val token = SpotifyApi.exchangeCode(clientId.trim(), code, verifier)
                    val tracks = SpotifyApi.fetchLibrary(token) { progress ->
                        setState { it.copy(status = progress) }
                    }
                    applyImport(tracks, "Spotify library (read-only)")
                } catch (e: Exception) {
                    setState {
                        it.copy(
                            busy = false,
                            status = "Spotify import failed: ${e.message}",
                        )
                    }
                }
            }
        }
    }

    fun importText(text: String) {
        setState { it.copy(busy = true, status = "Reading pasted list…") }
        viewModelScope.launch(Dispatchers.IO) {
            workLock.withLock {
                try {
                    val tracks = LibraryImporter.importFromText(text)
                    if (tracks.isEmpty()) {
                        setState { it.copy(busy = false, status = "No tracks found in that text") }
                    } else {
                        applyImport(tracks, "Imported list")
                    }
                } catch (e: Exception) {
                    setState {
                        it.copy(busy = false, status = "Could not read pasted list: ${e.message}")
                    }
                }
            }
        }
    }

    fun importFile(fileName: String, stream: InputStream) {
        setState { it.copy(busy = true, status = "Reading $fileName…") }
        viewModelScope.launch(Dispatchers.IO) {
            workLock.withLock {
                try {
                    val tracks = when {
                        fileName.endsWith(".zip", true) -> LibraryImporter.importFromZip(stream)
                        fileName.endsWith(".json", true) -> LibraryImporter.importFromJson(
                            stream.bufferedReader().use { it.readText() },
                        )
                        else -> LibraryImporter.importFromText(stream.bufferedReader().use { it.readText() })
                    }
                    if (tracks.isEmpty()) {
                        setState { it.copy(busy = false, status = "No tracks found in $fileName") }
                    } else {
                        applyImport(tracks, fileName)
                    }
                } catch (e: Exception) {
                    setState {
                        it.copy(busy = false, status = "Could not read file: ${e.message}")
                    }
                } finally {
                    stream.close()
                }
            }
        }
    }

    /** Must be called while holding [workLock] on an IO thread. */
    private suspend fun applyImport(tracks: List<TrackRef>, label: String) {
        val current = _state.value
        val merged = (current.snapshot?.spotifyTracks.orEmpty() + tracks).distinctBy { it.id }
        val snapshot = LibrarySnapshot(
            spotifyTracks = merged,
            importedAt = System.currentTimeMillis(),
            sourceLabel = label,
        )
        val local = current.localFiles
        repo.saveSnapshot(snapshot)
        val report = repo.audit(snapshot, local)
        setState {
            it.copy(
                snapshot = snapshot,
                report = report,
                busy = false,
                status = "Imported ${tracks.size} tracks · ${merged.size} total in your library",
            )
        }
    }

    fun clearLibrary() {
        setState { it.copy(busy = true) }
        viewModelScope.launch(Dispatchers.IO) {
            workLock.withLock {
                repo.clearSnapshot()
                val permissionNeeded = !LocalMusicScanner.hasPermission(getApplication<Application>())
                setState { current ->
                    UiState(
                        clientId = current.clientId,
                        localFiles = current.localFiles,
                        busy = false,
                        permissionNeeded = permissionNeeded,
                        status = "Spotify library cleared",
                    )
                }
            }
        }
    }

    fun checklistText(): String = repo.exportChecklist(_state.value.report?.results.orEmpty())

    companion object {
        private const val STATUS_VISIBLE_MS = 10_000L
    }
}
