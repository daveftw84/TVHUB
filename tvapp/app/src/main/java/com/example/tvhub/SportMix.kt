package com.example.tvhub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Sport mix channels (NFL Mix, MLB Mix, Soccer Mix...): up to 4 live games at once in a 2×2 grid, each on the best
 * channel from your playlist (event channels included). Pick a frame for its sound; "Change game" swaps what it shows.
 */
object SportMix {
    data class Kind(val id: String, val label: String, val prefixes: List<String>)
    val kinds = listOf(
        Kind("all", "⊞ Sports Mix", emptyList()),
        Kind("nfl", "🏈 NFL Mix", listOf("football/nfl")),
        Kind("cfb", "🏈 College Football Mix", listOf("football/college")),
        Kind("nba", "🏀 NBA Mix", listOf("basketball/nba", "basketball/wnba")),
        Kind("ncaab", "🏀 College Hoops Mix", listOf("basketball/mens-college", "basketball/womens-college")),
        Kind("mlb", "⚾ Baseball Mix", listOf("baseball/")),
        Kind("nhl", "🏒 NHL Mix", listOf("hockey/")),
        Kind("soccer", "⚽ Soccer Mix", listOf("soccer/")),
        Kind("close", "🔥 Crunch Time Mix", emptyList()),   // the most exciting live games right now
        Kind("mine", "⭐ My Teams Mix", emptyList()),       // your favourite teams' games
    )
    /** True while a mix is on screen (its streams count against the provider's limit). */
    @Volatile var active = false
    const val GROUP = "⊞ Sport Mixes"
    private const val SCHEME = "mix://"
    /** Set by the app: open a mix (from Live TV, the Guide or Sports). */
    var open: ((Kind) -> Unit)? = null
    var pending by mutableStateOf<Kind?>(null)

    fun asLive(): List<Channel> = kinds.map { Channel(it.label, SCHEME + it.id, GROUP, null, "mix:" + it.id) }
    fun kindOf(ch: Channel): Kind? = if (ch.url.startsWith(SCHEME)) kinds.firstOrNull { it.id == ch.url.removePrefix(SCHEME) } else null

    data class Game(val match: Espn.Match, val league: String, val channels: List<Channel>)

    /** Today's games of this kind that your playlist carries: live first, then the next to start (blocking). */
    fun games(live: LiveViewModel, k: Kind): List<Game> {
        EventEpg.refresh()
        val now = System.currentTimeMillis()
        val favs = AppPrefs(live.getApplication<android.app.Application>()).sportsFavorites.filter { it.isNotBlank() }
        return EventEpg.games.filter { (l, _) -> k.prefixes.isEmpty() || k.prefixes.any { l.path.startsWith(it) } }
            .filter { (_, m) -> !m.ended && m.start < now + 4 * 3_600_000L }
            .filter { (_, m) -> when (k.id) { "close" -> m.live; "mine" -> SportsCenter.isFavorite(m, favs); else -> true } }
            .sortedWith(if (k.id == "close") compareBy { -SportsCenter.excitement(it.second, favs) } else compareBy({ !it.second.live }, { it.second.start }))
            .take(40)
            .mapNotNull { (l, m) -> SportsCenter.rankFeeds(knownChannels(live, m)).takeIf { it.isNotEmpty() }?.let { Game(m, l.name, it) } }
    }
    // Asked for on every guide redraw: kept until the games list changes or a minute passes.
    private val guideMemo = java.util.concurrent.ConcurrentHashMap<String, Triple<Any?, Long, List<Programme>>>()
    fun guide(ch: Channel): List<Programme> {
        val k = kindOf(ch) ?: return emptyList()
        val games = EventEpg.games
        val minute = System.currentTimeMillis() / 60_000L
        guideMemo[k.id]?.let { (src, m, out) -> if (src === games && m == minute) return out }
        return guideOf(k).also { guideMemo[k.id] = Triple(games, minute, it) }
    }
    private fun guideOf(k: Kind): List<Programme> {
        val now = System.currentTimeMillis()
        val g = EventEpg.games.filter { (l, m) -> (k.prefixes.isEmpty() || k.prefixes.any { l.path.startsWith(it) }) && !m.ended }
        val live = g.filter { it.second.live }
        return listOf(Programme("mix:" + k.id, if (live.isNotEmpty()) "${live.size} live: " + live.take(4).joinToString(" · ") { it.second.title } else "Up to 4 games at once",
            g.take(8).joinToString("\n") { it.second.title + " (" + it.second.status + ")" }, now / 3_600_000L * 3_600_000L, now / 3_600_000L * 3_600_000L + 3 * 3_600_000L,
            categories = listOf("Sports")))
    }
}

@Composable
fun SportMixScreen(k: SportMix.Kind, live: LiveViewModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var games by remember { mutableStateOf<List<SportMix.Game>?>(null) }
    val frames = remember { mutableStateListOf<SportMix.Game?>() }
    var sound by remember { mutableIntStateOf(0) }
    var picking by remember { mutableStateOf<Int?>(null) }
    val players = remember { List(4) { ExoPlayer.Builder(ctx.applicationContext).setMediaSourceFactory(Net.mediaSources(ctx)).build().also { RingDoor.track(it) } } }
    BackHandler { onClose() }
    FullVideoOn()
    // The main Live TV picture would be a 5th stream: pause it while the mix plays.
    DisposableEffect(Unit) {
        val wasPlaying = live.player.playWhenReady
        live.player.playWhenReady = false
        SportMix.active = true
        onDispose { SportMix.active = false; players.forEach { it.release() }; if (wasPlaying) live.player.playWhenReady = true }
    }
    // Which player shows in each frame: promoting a game to the big frame swaps players, so nothing reconnects.
    val slot = remember { mutableStateListOf(0, 1, 2, 3) }
    val loaded = remember { arrayOfNulls<String>(4) }
    LaunchedEffect(k) {
        val g = withContext(Dispatchers.IO) { runCatching { SportMix.games(live, k) }.getOrDefault(emptyList()) }
        games = g
        // An Xtream account allows a number of streams at once (max_connections): never open more screens than that.
        val pl = Playlists.active
        val max = if (pl?.type == "xc") withContext(Dispatchers.IO) {
            runCatching { XtreamApi.login(XtreamApi.Account(pl.server.trim(), pl.user.trim(), pl.pass)).maxConnections }.getOrDefault(0)
        } else 0
        val n = if (max in 1..3) max else 4
        if (n < 4 && g.size > n) android.widget.Toast.makeText(live.getApplication<android.app.Application>(),
            Ui.tr("Your provider allows {0} streams at once: showing {0}.").replace("{0}", "$n"), android.widget.Toast.LENGTH_LONG).show()
        frames.clear(); frames.addAll(g.take(n))
    }
    fun load(i: Int) {
        val g = frames.getOrNull(i); val pi = slot[i]; val p = players[pi]
        val url = g?.channels?.first()?.url
        if (url == loaded[pi]) return
        loaded[pi] = url
        if (url == null) { p.stop(); return }
        p.setMediaItem(MediaItem.fromUri(url)); p.prepare(); p.playWhenReady = true
    }
    LaunchedEffect(frames.toList(), slot.toList()) {
        frames.indices.forEach { load(it) }
        // Frames that were removed: stop their players.
        for (i in frames.size until 4) { val pi = slot[i]; if (loaded[pi] != null) { loaded[pi] = null; players[pi].stop() } }
    }
    LaunchedEffect(sound, frames.size, slot.toList()) { players.forEachIndexed { pi, p -> p.volume = if (pi == slot.getOrElse(sound) { -1 }) 1f else 0f } }
    /** OK on the game that already has the sound: it takes the big frame (the big one moves to its place). */
    fun promote(i: Int) {
        if (i == 0 || i >= frames.size) return
        val g = frames[0]; frames[0] = frames[i]; frames[i] = g
        val t = slot[0]; slot[0] = slot[i]; slot[i] = t
        sound = 0
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val list = games
        when {
            list == null -> Text("Finding today's games…", modifier = Modifier.align(Alignment.Center), color = Color.White)
            list.isEmpty() -> Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No ${k.label.drop(2)} games on your channels right now.", color = Color.White)
                TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") }
            }
            // Three or four games: one big frame and the others down the side. Two: side by side.
            frames.size >= 3 -> Row(Modifier.fillMaxSize()) {
                MixFrame(players[slot[0]], frames.getOrNull(0), sound == 0, Modifier.weight(2f).fillMaxHeight(),
                    first = true, onSound = { sound = 0 }, onChange = { picking = 0 })
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    for (i in 1 until frames.size) MixFrame(players[slot[i]], frames.getOrNull(i), sound == i, Modifier.weight(1f).fillMaxWidth(),
                        first = false, onSound = { if (sound == i) promote(i) else sound = i }, onChange = { picking = i })
                    if (frames.size == 3) Spacer(Modifier.weight(1f))
                }
            }
            else -> Row(Modifier.fillMaxSize()) {
                for (i in 0 until frames.size.coerceAtLeast(1)) MixFrame(players[slot[i]], frames.getOrNull(i), i == sound, Modifier.weight(1f).fillMaxHeight(),
                    first = i == 0, onSound = { sound = i }, onChange = { picking = i })
            }
        }
        Text("OK: sound to this game · OK again: make it the big picture · Menu: change game · Back: close", style = MaterialTheme.typography.labelSmall,
            color = Color(0xAAFFFFFF), modifier = Modifier.align(Alignment.BottomCenter).padding(6.dp))
    }
    picking?.let { i ->
        AlertDialog(onDismissRequest = { picking = null }, title = { Text("Show in this frame") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(games.orEmpty()) { g ->
                        TextButton(onClick = { if (i < frames.size) frames[i] = g else frames.add(g); picking = null }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) {
                            Text((if (g.match.live) "🔴 " else "") + g.match.title + " · " + g.match.status + " · " + live.nameOf(g.channels.first()), modifier = Modifier.fillMaxWidth())
                        }
                    }
                    if (i < frames.size && frames.size > 1) item {
                        TextButton(onClick = { frames.removeAt(i); if (sound >= frames.size) sound = 0; picking = null }, modifier = Modifier.focusRing(ButtonShape)) { Text("✕ Remove this frame") }
                    }
                    if (frames.size < 4) item {
                        Text("Pick a game above to add a frame.", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picking = null }, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") } })
    }
}

@Composable
private fun MixFrame(p: ExoPlayer, g: SportMix.Game?, sound: Boolean, modifier: Modifier, first: Boolean, onSound: () -> Unit, onChange: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val fr = remember { FocusRequester() }
    if (first) LaunchedEffect(Unit) { runCatching { fr.requestFocus() } }
    Box(modifier.padding(2.dp).border(3.dp, when { focused -> Color.White; sound -> Color(0xFF4CAF50); else -> Color.Transparent }, RoundedCornerShape(4.dp))
        .focusRequester(fr).onFocusChanged { focused = it.isFocused }.focusable()
        .onKeyEvent { e ->
            if (e.type != KeyEventType.KeyUp) return@onKeyEvent false
            when (e.key) { Key.DirectionCenter, Key.Enter -> { onSound(); true }; Key.Menu -> { onChange(); true }; else -> false }
        }
        .clickable { onSound() }) {
        AndroidView({ c -> PlayerView(c).apply { useController = false; player = p } }, Modifier.fillMaxSize(),
            update = { v -> if (v.player !== p) v.player = p })   // promoted to the big frame: same player, new place
        Row(Modifier.align(Alignment.TopStart).padding(6.dp).background(Color(0x99000000), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)) {
            Text((if (sound) "🔊 " else "") + (g?.match?.let { m -> listOfNotNull(m.away?.short?.ifEmpty { null }?.let { "$it ${m.away.score ?: ""}" }, m.home?.short?.ifEmpty { null }?.let { "$it ${m.home.score ?: ""}" }).joinToString(" – ").ifEmpty { m.title } + " · " + m.status } ?: "Empty"),
                color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
        Text("⇄", color = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color(0x99000000), RoundedCornerShape(50))
            .focusRing(RoundedCornerShape(50)).clickable { onChange() }.padding(horizontal = 10.dp, vertical = 4.dp))
    }
}
