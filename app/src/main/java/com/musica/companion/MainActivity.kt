package com.musica.companion

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.musica.companion.ui.AuditScreen
import com.musica.companion.ui.ImportSheet
import com.musica.companion.ui.theme.MusicaTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private lateinit var vm: MusicaViewModel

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
            contentResolver.openInputStream(uri)?.let { vm.importFile(name, it) }
        }
    }

    private val createDocument = registerForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri != null) {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(vm.checklistText().toByteArray(Charsets.UTF_8))
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        vm = ViewModelProvider(this)[MusicaViewModel::class.java]
        handleRedirect(intent.data)

        setContent {
            MusicaTheme {
                val state by vm.state.collectAsState()
                var showImport by remember { mutableStateOf(false) }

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
                        onClientIdChange = { vm.clientId = it },
                        onConnectSpotify = {
                            showImport = false
                            val url = vm.beginSpotifySignIn()
                            if (url != null) {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                            }
                        },
                        onPickFile = { openDocument.launch(arrayOf("*/*")) },
                        onPasteText = { text ->
                            showImport = false
                            vm.importText(text)
                        },
                        onDismiss = { showImport = false },
                    )
                }
            }
        }

        var permissionRequested = false
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                vm.state.collect { state ->
                    if (state.permissionNeeded && !permissionRequested) {
                        permissionRequested = true
                        requestPermission.launch(audioPermission)
                    }
                }
            }
        }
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
