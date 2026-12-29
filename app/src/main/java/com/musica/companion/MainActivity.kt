package com.musica.companion

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.musica.companion.data.LocalMusicScanner
import com.musica.companion.ui.AuditScreen
import com.musica.companion.ui.ImportSheet
import com.musica.companion.ui.theme.MusicaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private lateinit var vm: MusicaViewModel
    private var permissionRequested = false

    private val audioPermission = if (Build.VERSION.SDK_INT >= 33) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    private val requestPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> vm.onPermissionResult(granted) }

    private val openDocument = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val name = displayName(uri) ?: "import.txt"
            val stream = runCatching { contentResolver.openInputStream(uri) }.getOrNull()
            if (stream != null) {
                vm.importFile(name, stream)
            } else {
                vm.reportStatus("Could not open $name")
            }
        }
    }

    private val createDocument = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val error = withContext(Dispatchers.IO) {
                    try {
                        contentResolver.openOutputStream(uri)?.use { out ->
                            out.write(vm.checklistText().toByteArray(Charsets.UTF_8))
                            out.flush()
                        } ?: throw java.io.IOException("Could not open destination file")
                        null
                    } catch (e: Exception) {
                        e.message ?: e.javaClass.simpleName
                    }
                }
                if (error == null) {
                    Toast.makeText(this@MainActivity, "Checklist saved", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(
                        this@MainActivity,
                        "Could not save checklist: $error",
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        permissionRequested = savedInstanceState?.getBoolean("permission_requested") ?: false
        vm = ViewModelProvider(this)[MusicaViewModel::class.java]
        handleRedirect(intent.data)

        setContent {
            MusicaTheme {
                val state by vm.state.collectAsState()
                var showImport by rememberSaveable { mutableStateOf(false) }

                AuditScreen(
                    report = state.report,
                    statusMessage = state.status,
                    busy = state.busy,
                    onImport = { showImport = true },
                    onRescan = { vm.refreshLocal() },
                    onExport = {
                        createDocument.launch("musica-missing-tracks.txt")
                    },
                    onClear = { vm.clearLibrary() },
                )

                if (showImport) {
                    ImportSheet(
                        clientId = state.clientId,
                        busy = state.busy,
                        statusMessage = state.status,
                        onClientIdChange = { vm.clientId = it },
                        onConnectSpotify = {
                            showImport = false
                            val url = vm.beginSpotifySignIn()
                            if (url != null) {
                                try {
                                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                                } catch (_: ActivityNotFoundException) {
                                    vm.reportStatus("No browser app found to open Spotify sign-in")
                                }
                            }
                        },
                        onPickFile = { openDocument.launch(arrayOf("*/*")) },
                        onPasteText = { text ->
                            vm.importText(text)
                        },
                        onDismiss = { showImport = false },
                    )
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.state.collect { state ->
                    if (LocalMusicScanner.hasPermission(this@MainActivity)) {
                        permissionRequested = false
                    }
                    if (state.permissionNeeded && !permissionRequested) {
                        permissionRequested = true
                        requestPermission.launch(audioPermission)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::vm.isInitialized) vm.checkPermissionOnForeground()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("permission_requested", permissionRequested)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleRedirect(intent.data)
    }

    private fun handleRedirect(uri: Uri?) = vm.handleRedirectUri(uri)

    private fun displayName(uri: Uri): String? {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) return cursor.getString(idx)
        }
        return uri.lastPathSegment
    }
}
