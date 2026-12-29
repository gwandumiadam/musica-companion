package com.musica.companion.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.musica.companion.data.AuditReport
import com.musica.companion.data.MatchResult
import com.musica.companion.data.MatchStatus

private enum class Filter { ALL, OWNED, MAYBE, MISSING, ALBUMS }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuditScreen(
    report: AuditReport?,
    statusMessage: String?,
    busy: Boolean,
    onImport: () -> Unit,
    onRescan: () -> Unit,
    onExport: () -> Unit,
    onClear: () -> Unit,
) {
    var filter by remember { mutableStateOf(Filter.ALL) }
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<MatchResult?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Musica Companion") },
                actions = {
                    IconButton(onClick = onRescan, enabled = !busy) {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Rescan local music")
                    }
                    IconButton(onClick = onExport, enabled = report != null) {
                        Icon(Icons.Outlined.Download, contentDescription = "Export checklist")
                    }
                    IconButton(onClick = onImport, enabled = !busy) {
                        Icon(Icons.Outlined.CloudDownload, contentDescription = "Import Spotify library")
                    }
                    IconButton(onClick = { showClearConfirm = true }, enabled = report != null && !busy) {
                        Icon(Icons.Outlined.Delete, contentDescription = "Clear library")
                    }
                },
            )
        },
    ) { padding ->
        if (report == null) {
            EmptyState(
                modifier = Modifier.padding(padding).fillMaxSize(),
                statusMessage = statusMessage,
                onImport = onImport,
            )
            return@Scaffold
        }

        Column(modifier = Modifier.padding(padding).fillMaxSize()) {
            SummaryCard(report)
            if (!statusMessage.isNullOrBlank()) {
                Text(
                    statusMessage,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.typography.labelMedium.color.copy(alpha = 0.7f),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text("Search artist, title or album") },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )

            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Filter.entries.forEach { item ->
                    FilterChip(
                        selected = filter == item,
                        onClick = { filter = item },
                        label = { Text(item.name.lowercase().replaceFirstChar { it.uppercase() }) },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            if (filter == Filter.ALBUMS) {
                val q = query.trim().lowercase()
                val albums = report.albums.filter {
                    q.isEmpty() || it.album.lowercase().contains(q) || it.artist.lowercase().contains(q)
                }
                LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(albums, key = { it.artist + "::" + it.album }) { album ->
                        AlbumRow(album.artist, album.album, album.ownedTracks, album.totalTracks, album.status)
                        HorizontalDivider()
                    }
                }
            } else {
                val q = query.trim().lowercase()
                val rows = report.results.filter { result ->
                    val matchesFilter = when (filter) {
                        Filter.OWNED -> result.status == MatchStatus.OWNED
                        Filter.MAYBE -> result.status == MatchStatus.MAYBE
                        Filter.MISSING -> result.status == MatchStatus.MISSING
                        else -> true
                    }
                    matchesFilter && (q.isEmpty() || listOf(
                        result.track.title, result.track.artist, result.track.album,
                    ).any { it.lowercase().contains(q) })
                }.sortedWith(compareBy({ it.track.artist }, { it.track.title }))

                LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                    items(rows, key = { it.track.id }) { result ->
                        TrackRow(result, onClick = { selected = result })
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Clear Spotify library?") },
            text = {
                Text(
                    "Removes your imported Spotify song list from this phone. " +
                        "Local music files on your device are not touched.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        onClear()
                    },
                ) {
                    Text("Clear", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) { Text("Cancel") }
            },
        )
    }

    selected?.let { result ->
        ModalBottomSheet(
            onDismissRequest = { selected = null },
            sheetState = sheetState,
        ) {
            TrackDetailSheet(result, onDismiss = { selected = null })
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier, statusMessage: String?, onImport: () -> Unit) {
    Column(
        modifier = modifier.padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            Icons.Outlined.MusicNote,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            "Audit your music library",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Import your Spotify song & album list (read-only), then compare it against the music already on your Pixel. See exactly what you own and what's left to buy DRM-free.",
            style = MaterialTheme.typography.bodyMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))
        androidx.compose.material3.Button(onClick = onImport) {
            Icon(Icons.Outlined.CloudDownload, null)
            Spacer(Modifier.width(8.dp))
            Text("Import Spotify library")
        }
        if (!statusMessage.isNullOrBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(
                statusMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "No Spotify audio is ever downloaded or extracted.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SummaryCard(report: AuditReport) {
    val ownedPct = (report.coverage * 100).toInt()
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 2.dp,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                StatBox("Owned", report.owned.toString(), MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                StatBox("Unsure", report.maybe.toString(), MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
                StatBox("Missing", report.missing.toString(), MaterialTheme.colorScheme.error, Modifier.weight(1f))
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "$ownedPct% of ${report.results.size} Spotify tracks owned · ${report.localCount} local files scanned",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { report.coverage },
                modifier = Modifier.fillMaxWidth().height(8.dp),
            )
        }
    }
}

@Composable
private fun StatBox(label: String, value: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier) {
    Column(modifier = modifier) {
        Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = color)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TrackRow(result: MatchResult, onClick: () -> Unit) {
    val (label, color) = when (result.status) {
        MatchStatus.OWNED -> "OWNED" to MaterialTheme.colorScheme.primary
        MatchStatus.MAYBE -> "UNSURE" to MaterialTheme.colorScheme.tertiary
        MatchStatus.MISSING -> "MISSING" to MaterialTheme.colorScheme.error
    }
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(result.track.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(result.track.artist, result.track.album).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(label, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = color)
            Text(
                "${(result.confidence * 100).toInt()}%",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun AlbumRow(artist: String, album: String, owned: Int, total: Int, status: MatchStatus) {
    val color = when (status) {
        MatchStatus.OWNED -> MaterialTheme.colorScheme.primary
        MatchStatus.MAYBE -> MaterialTheme.colorScheme.tertiary
        MatchStatus.MISSING -> MaterialTheme.colorScheme.error
    }
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Column(modifier = Modifier.weight(1f)) {
            Text(album, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(artist, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            "$owned/$total tracks",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = color,
        )
    }
}

@Composable
private fun TrackDetailSheet(result: MatchResult, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val query = "${result.track.artist} ${result.track.title}".trim()
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(result.track.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text(result.track.artist, style = MaterialTheme.typography.bodyMedium)
        if (result.track.album.isNotBlank()) {
            Text(result.track.album, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(12.dp))
        Text(
            "Match confidence: ${(result.confidence * 100).toInt()}% (${result.status.name.lowercase()})",
            style = MaterialTheme.typography.labelLarge,
        )
        result.matchedLocal?.let { local ->
            Spacer(Modifier.height(8.dp))
            Text("Local file: ${local.path}", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { openInMusicPlayer(context, local.id) }) {
                Icon(Icons.Outlined.MusicNote, null)
                Spacer(Modifier.width(6.dp))
                Text("Play in Music Player / Poweramp")
            }
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider()
        Spacer(Modifier.height(8.dp))
        Text("Find a DRM-free copy:", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
            StoreButton("Bandcamp", "https://bandcamp.com/search?q=", query, context, Modifier.weight(1f))
            StoreButton("Amazon", "https://www.amazon.com/s?k=", "$query mp3", context, Modifier.weight(1f))
            StoreButton("Qobuz", "https://www.qobuz.com/us-en/search?query=", query, context, Modifier.weight(1f))
        }
        TextButton(onClick = {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("track", query))
        }) {
            Icon(Icons.Outlined.ContentCopy, null)
            Spacer(Modifier.width(6.dp))
            Text("Copy search text")
        }
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text("Close") }
    }
}

@Composable
private fun StoreButton(
    label: String,
    baseUrl: String,
    query: String,
    context: Context,
    modifier: Modifier,
) {
    TextButton(
        onClick = {
            val url = baseUrl + Uri.encode(query)
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: ActivityNotFoundException) {
                // No browser available
            }
        },
        modifier = modifier,
    ) { Text(label, maxLines = 1) }
}

private fun openInMusicPlayer(context: Context, mediaId: Long) {
    if (mediaId <= 0L) return
    val uri = android.content.ContentUris.withAppendedId(
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        mediaId,
    )
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "audio/*")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    try {
        context.startActivity(Intent.createChooser(intent, "Open with"))
    } catch (_: ActivityNotFoundException) {
        // No audio player installed
    }
}
