package com.example.tvhub

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun RecordingsScreen() {
    val ctx = LocalContext.current
    val dir = remember { Recorder.dir(ctx) }
    var files by remember { mutableStateOf(listOf<File>()) }
    var playing by remember { mutableStateOf<File?>(null) }
    var confirming by remember { mutableStateOf<File?>(null) }

    var infos by remember { mutableStateOf(Recorder.infos(ctx)) }
    LaunchedEffect(Recorder.version) {
        infos = Recorder.infos(ctx)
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
                Column(Modifier.weight(1f)) {
                    Text("● Recording: $name")
                    Recorder.status[url]?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
                Button(onClick = { Recorder.stop(ctx, url) }, modifier = Modifier.focusRing(ButtonShape)) {
                    Text("Stop")
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // Recordings that never got anything: said here, not just missing from the list.
        val failed = infos.values.filter { i -> files.none { it.name == i.file } && !File(dir, i.file).exists() }.sortedByDescending { it.at }
        failed.take(3).forEach { i ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("⚠ " + i.name + " · " + java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault()).format(java.util.Date(i.at)))
                    Text(i.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
                OutlinedButton(onClick = { Recorder.setInfo(ctx, i.file, i.name, null); infos = Recorder.infos(ctx) }, modifier = Modifier.focusRing(ButtonShape)) { Text("OK") }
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
                            subtitle = "%.0f MB".format(f.length() / 1_000_000.0) + (infos[f.name]?.let { " · ⚠ " + it.note } ?: ""),
                            onClick = { playing = f },
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = {
                                if (confirming == f) {
                                    f.delete(); Recorder.setInfo(ctx, f.name, "", null)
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
fun SimplePlayer(uri: Uri, headers: Map<String, String> = emptyMap(), ua: String? = null, trakt: TraktMedia? = null,
                 upNext: VideoActivity.Queued? = null, onNext: () -> Unit = {}) {
    val context = LocalContext.current
    val player = remember {
        val b = ExoPlayer.Builder(context)
        // Web videos: sent with the page's Referer and the browser's user agent, like the page itself asks for them.
        if (headers.isNotEmpty() || ua != null) b.setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
            androidx.media3.datasource.DefaultDataSource.Factory(context, Net.dataSource(ua ?: USER_AGENT).setDefaultRequestProperties(headers))))
        else b.setMediaSourceFactory(Net.mediaSources(context))
        b.build().also { RingDoor.track(it); VoiceControl.track(it); PlayerExtras.track(it) }.apply {
            // Audio in your language when the file has several (the device's language by default).
            AppPrefs.lang(AppPrefs(context).audioLang)?.let { trackSelectionParameters = trackSelectionParameters.buildUpon().setPreferredAudioLanguage(it).build() }
            setMediaItem(MediaItem.fromUri(uri))
            prepare()
            playWhenReady = true
        }
    }
    // Trakt (your provider's movies and episodes): resume where you stopped anywhere, then start / pause / stop.
    val traktBody = remember { mutableStateOf<org.json.JSONObject?>(null) }
    if (trakt != null) LaunchedEffect(player) {
        val app = context.applicationContext
        val body = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { TraktWatch.body(app, trakt) }.getOrNull() } ?: return@LaunchedEffect
        traktBody.value = body
        val resume = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { TraktWatch.resumePercent(app, trakt, body) }.getOrNull() }
        var waited = 0
        while (player.duration <= 0 && waited < 60) { delay(250); waited++ }
        if (resume != null && player.duration > 0) player.seekTo((player.duration * resume / 100).toLong())
        var last: String? = null
        while (true) {
            val d = player.duration
            if (d > 0) {
                val action = if (player.isPlaying) "start" else "pause"
                if (action != last) {
                    last = action
                    val pct = player.currentPosition * 100.0 / d
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { TraktWatch.scrobble(app, body, action, pct) }
                }
            }
            delay(3_000)
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            // Stopping at 80% or more marks it watched on Trakt; less keeps it in Continue Watching.
            traktBody.value?.let { body ->
                val d = player.duration
                if (d > 0) {
                    val pct = player.currentPosition * 100.0 / d
                    val app = context.applicationContext
                    kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch { TraktWatch.scrobble(app, body, "stop", pct) }
                }
            }
            player.release()
        }
    }
    FullVideoOn()
    // Up next (your provider's series): a card in the last 25 seconds, with a 10 second countdown like Plex.
    var card by remember { mutableStateOf(false) }
    var dismissed by remember { mutableStateOf(false) }
    if (upNext != null) LaunchedEffect(player) {
        while (true) {
            delay(500)
            if (card || Pip.active) continue
            val d = player.duration
            val ended = player.playbackState == androidx.media3.common.Player.STATE_ENDED
            if (ended || (!dismissed && d > 0 && d - player.currentPosition in 1..25_000L)) card = true
        }
    }
    val showCard = card && upNext != null && !Pip.active
    // Like Plex: the video shrinks into the corner while the next episode shows.
    val size by androidx.compose.animation.core.animateFloatAsState(if (showCard) 0.36f else 1f,
        androidx.compose.animation.core.tween(420, easing = androidx.compose.animation.core.FastOutSlowInEasing), label = "squeeze")
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
        if (showCard && upNext != null) UpNextCard(upNext, countdown = !dismissed && AppPrefs(context).autoPlayNext,
            onGo = { auto -> if (auto) Binge.autoCount++ else Binge.input(); card = false; onNext() },
            onCredits = { card = false; dismissed = true },
            onBed = { card = false; dismissed = true; player.pause(); (context as? android.app.Activity)?.finish() })
        Box(Modifier.align(Alignment.TopEnd).padding(if (showCard) 28.dp else 0.dp).fillMaxWidth(size).fillMaxHeight(size)
            .then(if (showCard) Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) else Modifier)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx -> PlayerView(ctx).apply { this.player = player; useController = true } },
                update = { it.useController = !showCard },
            )
        }
    }
}

@Composable
private fun BoxScope.UpNextCard(next: VideoActivity.Queued, countdown: Boolean, onGo: (auto: Boolean) -> Unit, onCredits: () -> Unit, onBed: () -> Unit) {
    val bed = KidsGuard.windingDown()
    val ask = remember { Binge.shouldAsk() }
    val count = countdown && !ask
    var left by remember { mutableIntStateOf(if (count) 10 else 0) }
    if (count) LaunchedEffect(Unit) { while (left > 0) { delay(1000); left-- }; onGo(true) }
    val go = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { go.requestFocus() } }
    BackHandler { onCredits() }
    val white = androidx.compose.ui.graphics.Color.White
    val grey = androidx.compose.ui.graphics.Color(0xFFAAAAAA)
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
    // The next episode's picture fills the screen, darkened, behind the card.
    if (!bed) next.image?.let { coil.compose.AsyncImage(model = it, contentDescription = null,
        contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(
        androidx.compose.ui.graphics.Color(0xF5000000), androidx.compose.ui.graphics.Color(0xD9000000), androidx.compose.ui.graphics.Color(0x66000000)))))
    Column(Modifier.align(Alignment.CenterStart).padding(start = 48.dp, end = 24.dp).widthIn(max = 560.dp)) {
        androidx.compose.material3.Text(
            when { bed -> Ui.tr("That's the last one for tonight 🌙"); ask -> Ui.tr("Are you still watching?"); else -> Ui.tr("Next episode") },
            color = androidx.compose.ui.graphics.Color(0xFFBBBBBB), style = MaterialTheme.typography.titleSmall)
        if (!bed) {
            Spacer(Modifier.height(10.dp))
            Box(Modifier.width(360.dp).aspectRatio(16f / 9f).clip(shape).background(androidx.compose.ui.graphics.Color(0xFF222222))) {
                next.image?.let { coil.compose.AsyncImage(model = it, contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                if (count) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp).background(androidx.compose.ui.graphics.Color(0x55FFFFFF))) {
                    val f by androidx.compose.animation.core.animateFloatAsState((10 - left) / 10f, androidx.compose.animation.core.tween(950), label = "count")
                    Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(white))
                }
            }
            Spacer(Modifier.height(10.dp))
            androidx.compose.material3.Text(next.title.substringBeforeLast(" S"), color = white, style = MaterialTheme.typography.headlineSmall, maxLines = 2)
            if (next.episode.isNotEmpty()) androidx.compose.material3.Text(next.episode, color = androidx.compose.ui.graphics.Color(0xFFDDDDDD), maxLines = 1)
            next.plot?.takeIf { it.isNotBlank() }?.let { androidx.compose.material3.Text(it, color = grey, style = MaterialTheme.typography.bodySmall,
                maxLines = 3, modifier = Modifier.padding(top = 4.dp)) }
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (bed) Button(onClick = onBed, modifier = Modifier.focusRequester(go).focusRing(ButtonShape)) { androidx.compose.material3.Text(Ui.tr("Goodnight!")) }
            else Button(onClick = { onGo(false) }, modifier = Modifier.focusRequester(go).focusRing(ButtonShape)) {
                androidx.compose.material3.Text(when {
                    ask -> Ui.tr("Continue watching")
                    left > 0 -> Ui.tr("▶  Next episode in {0}").replace("{0}", "$left")
                    else -> Ui.tr("▶  Play now")
                })
            }
            OutlinedButton(onClick = onCredits, modifier = Modifier.focusRing(ButtonShape)) { androidx.compose.material3.Text(Ui.tr("Watch credits")) }
        }
    }
}
