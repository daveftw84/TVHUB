package com.example.tvhub

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * File management: TV Hub's own recordings and downloads plus any folder you add (USB drive, the device's storage,
 * a network share your file manager can open). Browse, play (TV Hub's player or VLC/Nova/Just Player), open with
 * another app, rename, delete, see free space.
 */
object FileManager {
    private val VIDEO = Regex("(?i)\\.(mkv|mp4|m4v|avi|mov|ts|m2ts|webm|wmv|mpg|mpeg|iso|flv|3gp)$")
    private val AUDIO = Regex("(?i)\\.(mp3|m4a|aac|flac|ogg|opus|wav)$")
    private val IMAGE = Regex("(?i)\\.(jpg|jpeg|png|gif|webp|bmp)$")
    data class Root(val name: String, val dir: DocumentFile, val removable: Uri? = null)

    fun roots(ctx: Context): List<Root> {
        val own = listOfNotNull(
            Root("Recordings", DocumentFile.fromFile(Recorder.dir(ctx))),
            ctx.getExternalFilesDir(Environment.DIRECTORY_MOVIES)?.let { Root("Downloads", DocumentFile.fromFile(it)) },
        )
        val added = MyFiles.folders(ctx).mapNotNull { u -> DocumentFile.fromTreeUri(ctx, u)?.let { Root(it.name ?: "Folder", it, u) } }
        return own + added
    }

    fun icon(f: DocumentFile): String = when {
        f.isDirectory -> "📁"
        VIDEO.containsMatchIn(f.name ?: "") -> "🎬"
        AUDIO.containsMatchIn(f.name ?: "") -> "🎵"
        IMAGE.containsMatchIn(f.name ?: "") -> "🖼"
        else -> "📄"
    }
    fun isMedia(f: DocumentFile) = VIDEO.containsMatchIn(f.name ?: "") || AUDIO.containsMatchIn(f.name ?: "")

    fun size(b: Long): String = when {
        b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
        b >= 1L shl 20 -> "%.0f MB".format(b / (1L shl 20).toDouble())
        else -> "${b / 1024} KB"
    }

    fun list(d: DocumentFile): List<DocumentFile> = runCatching { d.listFiles().toList() }.getOrDefault(emptyList())
        .sortedWith(compareBy<DocumentFile>({ !it.isDirectory }, { (it.name ?: "").lowercase() }))

    fun folderSize(d: DocumentFile, depth: Int = 0): Long = if (!d.isDirectory) d.length() else if (depth > 6) 0 else list(d).sumOf { folderSize(it, depth + 1) }

    fun freeSpace(ctx: Context): String = runCatching {
        val st = android.os.StatFs((ctx.getExternalFilesDir(null) ?: ctx.filesDir).path)
        size(st.availableBytes) + " free of " + size(st.totalBytes)
    }.getOrDefault("")

    fun openWith(ctx: Context, f: DocumentFile): String? {
        val type = f.type ?: "*/*"
        val uri = if (f.uri.scheme == "file") androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", java.io.File(f.uri.path!!)) else f.uri
        return try {
            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), Ui.tr("Open with"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); null
        } catch (_: Exception) { Ui.tr("No app can open this file.") }
    }
}

@Composable
fun FileManagerScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var reload by remember { mutableStateOf(0) }
    var stack by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }   // folders opened, the last is shown
    var items by remember { mutableStateOf<List<DocumentFile>?>(null) }
    var picked by remember { mutableStateOf<DocumentFile?>(null) }
    var renaming by remember { mutableStateOf<DocumentFile?>(null) }
    var playing by remember { mutableStateOf<Uri?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    var pc by remember { mutableStateOf(false) }
    if (pc) { PcFilesScreen { pc = false }; return }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
                .onFailure { MyFiles.add(ctx, uri) }
            reload++
        }
    }
    val roots = remember(reload) { FileManager.roots(ctx) }
    val here = stack.lastOrNull()
    LaunchedEffect(here, reload) { items = here?.let { d -> withContext(Dispatchers.IO) { FileManager.list(d) } } }

    playing?.let { u -> BackHandler { playing = null }; SimplePlayer(u); return }
    if (here != null) BackHandler { stack = stack.dropLast(1) }

    fun play(f: DocumentFile) {
        if (ExternalPlayer.on) ExternalPlayer.toastIf(ctx, ExternalPlayer.play(ctx, f.uri, f.name ?: "", which = Opt.str(ExternalPlayer.KEY, "off")))
        else playing = f.uri
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (here != null) TextButton(onClick = { stack = stack.dropLast(1) }, modifier = Modifier.focusRing(ButtonShape)) { Text("←") }
            Text(if (here == null) "Files" else stack.joinToString(" › ") { it.name ?: "" }, style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f), maxLines = 1)
            Button(onClick = { try { pick.launch(null) } catch (_: Exception) { msg = Ui.tr("This device has no folder picker.") } },
                modifier = Modifier.focusRing(ButtonShape)) { Text("＋ Add a folder") }
        }
        Text(FileManager.freeSpace(ctx), style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA), modifier = Modifier.padding(vertical = 6.dp))
        msg?.let { Text(it, color = Color(0xFFFFB74D), modifier = Modifier.padding(bottom = 6.dp)) }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (here == null) {
                if (PcHub.paired) item { FileRow("🖥", "PC", "Folders and network shares from TV Hub for Windows", onClick = { pc = true }, action = null) }
                items(roots.distinctBy { it.dir.uri.toString() }, key = { it.dir.uri.toString() }) { r ->
                    FileRow("💾", r.name, if (r.removable != null) "Added folder" else "TV Hub", onClick = { stack = listOf(r.dir) },
                        action = r.removable?.let { u -> "Remove" to { MyFiles.remove(ctx, u); runCatching { ctx.contentResolver.releasePersistableUriPermission(u, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }; reload++ } })
                }
            } else {
                if (items == null) item { Text("Loading…") }
                else if (items!!.isEmpty()) item { Text("This folder is empty.") }
                items(items.orEmpty().distinctBy { it.uri.toString() }, key = { it.uri.toString() }) { f ->
                    FileRow(FileManager.icon(f), f.name ?: "", if (f.isDirectory) "" else FileManager.size(f.length()),
                        onClick = { if (f.isDirectory) stack = stack + f else if (FileManager.isMedia(f)) play(f) else picked = f },
                        action = "⋯" to { picked = f })
                }
            }
        }
    }

    picked?.let { f ->
        AlertDialog(onDismissRequest = { picked = null }, confirmButton = {}, title = { Text(f.name ?: "") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (FileManager.isMedia(f)) {
                    TextButton(onClick = { picked = null; playing = f.uri }, modifier = Modifier.focusRing(ButtonShape)) { Text("▶ Play in TV Hub") }
                    ExternalPlayer.players.forEach { p ->
                        TextButton(onClick = { picked = null; ExternalPlayer.toastIf(ctx, ExternalPlayer.play(ctx, f.uri, f.name ?: "", which = p.id)) },
                            modifier = Modifier.focusRing(ButtonShape)) { Text("▶ Play in ${p.name}") }
                    }
                }
                if (!f.isDirectory) TextButton(onClick = { picked = null; msg = FileManager.openWith(ctx, f) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Open with…") }
                if (f.canWrite()) {
                    TextButton(onClick = { picked = null; renaming = f }, modifier = Modifier.focusRing(ButtonShape)) { Text("Rename") }
                    TextButton(onClick = {
                        picked = null
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { runCatching { f.delete() }.getOrDefault(false) }
                            msg = if (ok) Ui.tr("Deleted.") else Ui.tr("Couldn't delete it.")
                            reload++
                        }
                    }, modifier = Modifier.focusRing(ButtonShape)) { Text("🗑 Delete", color = Color(0xFFFF6B6B)) }
                }
                if (f.isDirectory) {
                    var size by remember { mutableStateOf<String?>(null) }
                    LaunchedEffect(f) { size = withContext(Dispatchers.IO) { FileManager.size(FileManager.folderSize(f)) } }
                    Text("Size: " + (size ?: "…"), color = Color(0xFFAAAAAA))
                }
            }
        })
    }
    renaming?.let { f ->
        var name by remember(f) { mutableStateOf(f.name ?: "") }
        AlertDialog(onDismissRequest = { renaming = null }, title = { Text("Rename") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            confirmButton = { Button(onClick = {
                renaming = null
                msg = if (name.isNotBlank() && runCatching { f.renameTo(name.trim()) }.getOrDefault(false)) null else Ui.tr("Couldn't rename it.")
                reload++
            }, modifier = Modifier.focusRing(ButtonShape)) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }, modifier = Modifier.focusRing(ButtonShape)) { Text("Cancel") } })
    }
}

@Composable
private fun FileRow(icon: String, name: String, sub: String, onClick: () -> Unit, action: Pair<String, () -> Unit>?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).focusRing(RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1E1F24))
            .clickable(onClick = onClick).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(icon, modifier = Modifier.width(34.dp))
            Column(Modifier.weight(1f)) {
                Text(name, maxLines = 1)
                if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = Color(0xFF999999))
            }
        }
        action?.let { (label, go) -> TextButton(onClick = go, modifier = Modifier.focusRing(ButtonShape)) { Text(label) } }
    }
}
