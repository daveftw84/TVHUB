package com.example.tvhub

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import java.io.File

@Composable
fun RecordingsScreen() {
    val ctx = LocalContext.current
    val dir = remember { Recorder.dir(ctx) }
    var files by remember { mutableStateOf(listOf<File>()) }
    var playing by remember { mutableStateOf<File?>(null) }
    var confirming by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            files = dir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty()
            delay(3_000)
        }
    }

    val p = playing
    if (p != null) {
        BackHandler { playing = null }
        SimplePlayer(Uri.fromFile(p))
        return
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Recordings", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))

        Recorder.active.forEach { (url, name) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("● Recording: $name", modifier = Modifier.weight(1f))
                Button(onClick = { Recorder.stop(ctx, url) }, modifier = Modifier.focusRing(ButtonShape)) {
                    Text("Stop")
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        if (files.isEmpty()) {
            Text("Nothing recorded yet. Press Record on the Live TV screen.")
        } else {
            LazyColumn {
                items(files) { f ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ListRow(
                            title = f.nameWithoutExtension,
                            subtitle = "%.0f MB".format(f.length() / 1_000_000.0),
                            onClick = { playing = f },
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = {
                                if (confirming == f) {
                                    f.delete()
                                    files = files - f
                                    confirming = null
                                } else {
                                    confirming = f
                                }
                            },
                            modifier = Modifier.focusRing(ButtonShape),
                        ) { Text(if (confirming == f) "Tap again to delete" else "Delete") }
                    }
                }
            }
        }
    }
}

@Composable
fun SimplePlayer(uri: Uri, headers: Map<String, String> = emptyMap(), ua: String? = null) {
    val context = LocalContext.current
    val player = remember {
        val b = ExoPlayer.Builder(context)
        // Web videos: sent with the page's Referer and the browser's user agent, like the page itself asks for them.
        if (headers.isNotEmpty() || ua != null) b.setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
            androidx.media3.datasource.DefaultDataSource.Factory(context, Net.dataSource(ua ?: USER_AGENT).setDefaultRequestProperties(headers))))
        b.build().also { RingDoor.track(it); VoiceControl.track(it) }.apply {
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(Unit) { onDispose { player.release() } }
    FullVideoOn()
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx -> PlayerView(ctx).apply { this.player = player; useController = true } },
    )
}
