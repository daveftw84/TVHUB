package com.example.tvhub

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Movies and shows you own that aren't on your Plex server: pick a folder (USB drive, the device's storage,
 * or a network share your file manager can open) and play the videos in it. TV Hub remembers the folders.
 */
object MyFiles {
    private val VIDEO = Regex("(?i)\\.(mkv|mp4|m4v|avi|mov|ts|m2ts|webm|wmv|mpg|mpeg|iso)$")
    data class Video(val name: String, val uri: Uri, val folder: String, val size: Long)

    fun folders(ctx: Context): List<Uri> = ctx.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }

    fun add(ctx: Context, uri: Uri) {
        try { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
    }

    fun remove(ctx: Context, uri: Uri) {
        try { ctx.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
    }

    /** Every video in the folders (and their folders), A to Z. */
    fun videos(ctx: Context): List<Video> {
        val out = ArrayList<Video>()
        fun walk(d: DocumentFile, depth: Int, top: String) {
            if (depth > 5) return
            for (f in d.listFiles()) {
                if (f.isDirectory) walk(f, depth + 1, top)
                else if (VIDEO.containsMatchIn(f.name ?: "")) out += Video(f.name!!.substringBeforeLast('.').replace('.', ' ').replace('_', ' '), f.uri, top, f.length())
            }
        }
        for (u in folders(ctx)) DocumentFile.fromTreeUri(ctx, u)?.let { walk(it, 0, it.name ?: "Folder") }
        return out.sortedBy { it.name.lowercase() }
    }
}

@Composable
fun MyFilesScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    var videos by remember { mutableStateOf<List<MyFiles.Video>?>(null) }
    var playing by remember { mutableStateOf<Uri?>(null) }
    var reload by remember { mutableStateOf(0) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) { MyFiles.add(ctx, uri); reload++ } }
    LaunchedEffect(reload) { videos = withContext(Dispatchers.IO) { runCatching { MyFiles.videos(ctx) }.getOrDefault(emptyList()) } }
    playing?.let { u -> BackHandler { playing = null }; SimplePlayer(u); return }
    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("←") }
            Text("My own files", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Button(onClick = { try { pick.launch(null) } catch (_: Exception) {} }, modifier = Modifier.focusRing(ButtonShape)) { Text("＋ Add a folder") }
        }
        Text("Movies and shows you own that aren't on Plex: pick a folder on a USB drive, this device, or a network share.",
            style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA), modifier = Modifier.padding(vertical = 6.dp))
        val folders = remember(reload) { MyFiles.folders(ctx) }
        folders.forEach { f ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("📁 " + (DocumentFile.fromTreeUri(ctx, f)?.name ?: f.lastPathSegment), modifier = Modifier.weight(1f))
                TextButton(onClick = { MyFiles.remove(ctx, f); reload++ }, modifier = Modifier.focusRing(ButtonShape)) { Text("Remove") }
            }
        }
        when {
            videos == null -> Text("Looking for videos…", modifier = Modifier.padding(top = 12.dp))
            videos!!.isEmpty() -> Text(if (folders.isEmpty()) "No folders yet." else "No videos found in these folders.", modifier = Modifier.padding(top = 12.dp))
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(videos.orEmpty().distinctBy { it.uri.toString() }, key = { it.uri.toString() }) { v ->
                Row(Modifier.fillMaxWidth().focusRing(RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1E1F24))
                    .clickable { if (ExternalPlayer.on) ExternalPlayer.toastIf(ctx, ExternalPlayer.play(ctx, v.uri, v.name)) else playing = v.uri }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("🎬", modifier = Modifier.width(34.dp))
                    Column(Modifier.weight(1f)) {
                        Text(v.name)
                        Text("${v.folder} · ${v.size / 1_000_000} MB", style = MaterialTheme.typography.bodySmall, color = Color(0xFF999999))
                    }
                }
            }
        }
    }
}
