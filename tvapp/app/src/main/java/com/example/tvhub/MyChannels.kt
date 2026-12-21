package com.example.tvhub

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Your own TV channels (like NostalgiaVision): pick sources (Plex libraries, genres, studios, collections, a
 * language, Trakt watchlist/collection/lists, popular and trending lists, pasted Trakt/MDBList/IMDb list links, Cinemeta
 * catalogs, YouTube channels/playlists/searches, live channels) and TV Hub plays
 * them back to back on a schedule that keeps running whether or not you watch, so tuning in lands mid-show.
 */
object MyChannels {
    private const val KEY = "my_channels"
    data class Source(val kind: String, val value: String, val label: String)
    data class Def(val id: String, val name: String, val sources: List<Source>, val shuffle: Boolean = true, val created: Long = System.currentTimeMillis())
    /** One programme: kind plex (key = ratingKey), yt (key = video link), live (key = stream link). */
    data class Slot(val title: String, val sub: String, val durationMs: Long, val kind: String, val key: String, val thumb: String?, val group: String)

    var all by mutableStateOf<List<Def>>(emptyList())
        private set
    /** Live TV's channels (set by Live TV), for live sources. */
    var liveSource: () -> List<Channel> = { emptyList() }
    /** A channel to start when My Channels opens (from Home or the assistant). */
    var pendingWatch by mutableStateOf<Def?>(null)

    fun load() {
        all = runCatching {
            JSONArray(Opt.str(KEY, "[]")).let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                Def(o.getString("id"), o.getString("name"), o.getJSONArray("src").let { s -> (0 until s.length()).map { s.getJSONObject(it) }.map {
                    Source(it.getString("k"), it.optString("v"), it.optString("l")) } }, o.optBoolean("shuffle", true), o.optLong("created"))
            } }
        }.getOrDefault(emptyList())
    }
    private fun save() = Opt.set(KEY, JSONArray(all.map { d ->
        JSONObject().put("id", d.id).put("name", d.name).put("shuffle", d.shuffle).put("created", d.created)
            .put("src", JSONArray(d.sources.map { JSONObject().put("k", it.kind).put("v", it.value).put("l", it.label) }))
    }).toString())

    fun upsert(d: Def) { all = if (all.any { it.id == d.id }) all.map { if (it.id == d.id) d else it } else all + d; built.remove(d.id); save() }
    /** Forget built schedules so they're made again. */
    fun rebuild(ids: Collection<String>) { synchronized(built) { ids.forEach { built.remove(it) } }; guideVersion++ }
    fun remove(id: String) { all = all.filter { it.id != id }; built.remove(id); save() }
    fun newId() = "c" + System.currentTimeMillis().toString(36)

    private val built = HashMap<String, Pair<Long, List<Slot>>>()

    /** The channel's programmes in play order (blocking; kept for 12 hours). */
    fun slots(ctx: Context, plex: PlexViewModel, live: List<Channel>, d: Def): List<Slot> {
        synchronized(built) { built[d.id]?.let { (at, l) -> if (System.currentTimeMillis() - at < 12 * 3600_000L && l.isNotEmpty()) return l } }
        if (SmartChannels.isSmart(d)) {
            val l = runCatching { SmartChannels.slots(ctx, plex, d) }.getOrDefault(emptyList())
            synchronized(built) { built[d.id] = System.currentTimeMillis() to l }
            return l
        }
        val groups = d.sources.flatMap { s -> runCatching { fill(ctx, plex, live, s) }.getOrDefault(emptyList()) }
            .filter { it.durationMs > 60_000 }.groupBy { it.group }.values.toMutableList()
        val list = if (!d.shuffle) groups.flatten() else {
            // Shuffle the shows and movies (same order every time for this channel), keep each show's episodes in order.
            val rnd = java.util.Random(d.id.hashCode().toLong())
            groups.shuffle(rnd)
            val queues = groups.map { ArrayDeque(it) }
            buildList { while (queues.any { it.isNotEmpty() }) queues.forEach { q -> q.removeFirstOrNull()?.let { add(it) } } }
        }
        synchronized(built) { built[d.id] = System.currentTimeMillis() to list }
        return list
    }

    private fun plexSlots(plex: PlexViewModel, items: List<PlexItem>): List<Slot> = items.take(400).flatMap { i ->
        when (i.type) {
            "movie" -> listOf(Slot(i.title, i.year.takeIf { it > 0 }?.toString() ?: "Movie", i.duration, "plex", i.ratingKey ?: "", plex.poster(i), "m:" + i.ratingKey))
            "show" -> plex.listing("/library/metadata/${i.ratingKey}/allLeaves", 300).map { e ->
                Slot(i.title, "S${e.season} E${e.index} · ${e.title}", e.duration, "plex", e.ratingKey ?: "", plex.poster(i), "s:" + i.ratingKey)
            }
            "episode" -> listOf(Slot(i.displayTitle, "S${i.season} E${i.index} · ${i.title}", i.duration, "plex", i.ratingKey ?: "", plex.poster(i), "s:" + i.showKey))
            else -> emptyList()
        }
    }.filter { it.key.isNotEmpty() }

    /**
     * Titles from any list: the ones in your Plex library play from Plex; with a Stremio add-on that gives direct links
     * installed, movies that aren't on Plex play from it (runtimes from Cinemeta keep the schedule right).
     */
    private fun mixed(plex: PlexViewModel, s: Source, items: List<OnlineLists.Item>): List<Slot> {
        val rnd = java.util.Random(s.value.hashCode().toLong())
        val matched = plex.onPlexEach(items.map { it.id })
        val out = plexSlots(plex, matched.filterNotNull().distinctBy { it.ratingKey }.shuffled(rnd).take(60)).toMutableList()
        if (OnlineLists.canStreamOffPlex()) {
            items.filterIndexed { i, _ -> matched.getOrNull(i) == null }.filter { !it.id.isShow && it.id.imdb != null }.shuffled(rnd).take(40).forEach { it ->
                val imdb = it.id.imdb!!
                val m = if (it.runtimeMin > 0 && it.id.title.isNotBlank()) null else Cinemeta.meta(imdb, false)
                val mins = it.runtimeMin.takeIf { r -> r > 0 } ?: m?.runtimeMin ?: 0
                if (mins > 0) out += Slot(it.id.title.ifBlank { m?.name ?: imdb }, listOfNotNull((it.year.takeIf { y -> y > 0 } ?: m?.year)?.toString(), "Add-on").joinToString(" · "),
                    mins * 60_000L, "addon", imdb, it.poster ?: Cinemeta.poster(imdb), "a:$imdb")
            }
        }
        return out
    }

    private fun fill(ctx: Context, plex: PlexViewModel, live: List<Channel>, s: Source): List<Slot> {
        val tid = TraktAccount.clientId(ctx)
        fun token() = TraktAccount.token(ctx) ?: throw Exception("Sign in to Trakt")
        fun trakt(titles: List<TraktApi.Title>) = mixed(plex, s, titles.map { OnlineLists.Item(it.id, it.year, poster = it.poster) })
        fun yt(v: List<TubeVideo>) = v.filter { !it.isShort && !it.isLive }.map { Slot(it.title, it.channel, it.durationSec * 1000, "yt", it.url, it.thumb, "y:" + it.url) }
        return when (s.kind) {
            "plex" -> plexSlots(plex, plex.listing(s.value, 400).let { l -> if (l.count { it.type == "show" } > 40) l.shuffled().take(40) else l })
            "plex_lang" -> {
                val (lib, code) = s.value.split('|').let { it[0] to it.getOrElse(1) { "" } }
                plexSlots(plex, plex.listing("/library/sections/$lib/all", 2000).filter { i -> HubServer.langsOf(i.ratingKey ?: "").any { it.startsWith(code) } }.shuffled().take(60))
            }
            "trakt_watchlist" -> trakt(TraktApi.watchlistTitles(tid, token(), "movies") + TraktApi.watchlistTitles(tid, token(), "shows"))
            "trakt_collection" -> trakt(TraktApi.collection(tid, token(), "movies") + TraktApi.collection(tid, token(), "shows"))
            "trakt_list" -> trakt(TraktApi.listItems(tid, TraktAccount.token(ctx), s.value))
            "trakt_ulist", "trakt_uwatch", "mdb_list", "imdb_list", "imdb_chart", "cinemeta" -> {
                var items = OnlineLists.items(ctx, s)
                // IMDb pages don't say movie or series, and have no names: Cinemeta fills that in.
                if (s.kind.startsWith("imdb")) items = items.take(100).mapNotNull { i ->
                    val id = i.id.imdb ?: return@mapNotNull null
                    (Cinemeta.meta(id, false) ?: Cinemeta.meta(id, true))?.let { m -> OnlineLists.Item(TraktId(m.name, id, null, null, m.show), m.year, m.runtimeMin, m.poster) }
                }
                mixed(plex, s, items)
            }
            // Your own videos on a theme (made by Auto channels): libraries, then a pattern over title, genres and library name.
            "plex_match" -> {
                val (ids, rx) = s.value.split('|', limit = 2).let { it[0].split(',') to Regex(it.getOrElse(1) { "." }, RegexOption.IGNORE_CASE) }
                val libName = plex.libraries.associate { it.id to it.title }
                plexSlots(plex, ids.flatMap { id -> plex.listing("/library/sections/$id/all", 3000)
                    .filter { i -> rx.containsMatchIn(i.title + " " + i.genres.joinToString(" ") + " " + libName[id].orEmpty()) } }.shuffled().take(80))
            }
            "yt_channel" -> yt(YouTube.channel(s.value).videos)
            "yt_playlist" -> yt(YouTube.playlist(s.value))
            "yt_search" -> yt(YouTube.search(s.value).first)
            "live" -> live.filter { it.name.contains(s.value, true) || it.group.equals(s.value, true) }.take(24)
                .map { Slot(it.name, "Live", 3600_000L, "live", it.url, it.logo, "l:" + it.url) }
            else -> emptyList()
        }
    }

    /** What's on at [at]: the programme's index and how far into it. */
    fun now(d: Def, slots: List<Slot>, at: Long = System.currentTimeMillis()): Pair<Int, Long> {
        val total = slots.sumOf { it.durationMs }
        if (total <= 0) return 0 to 0L
        var pos = Math.floorMod(at - d.created, total)
        slots.forEachIndexed { i, s -> if (pos < s.durationMs) return i to pos; pos -= s.durationMs }
        return 0 to 0L
    }

    /** The next [n] programmes with their start times. */
    fun upcoming(d: Def, slots: List<Slot>, n: Int = 8): List<Pair<Long, Slot>> {
        if (slots.isEmpty()) return emptyList()
        val t = System.currentTimeMillis()
        val (i, off) = now(d, slots, t)
        var start = t - off
        return (0 until n).map { k -> val s = slots[(i + k) % slots.size]; (start to s).also { start += s.durationMs } }
    }

    // ---- In Live TV: your channels are a group there ("📺 My Channels") with a guide from their schedule.
    const val GROUP = "📺 My Channels"
    private const val SCHEME = "mych://"
    var plexRef: PlexViewModel? = null
    /** Bumped when a channel's schedule is ready, so the guide redraws. */
    var guideVersion by mutableIntStateOf(0)
    /** Set by the app: open a channel picked in Live TV / the Guide. */
    var watchFromLive: ((Def) -> Unit)? = null
    /** Channels for this profile: smart channels made for other profiles are left out. */
    val mine: List<Def> get() = all.filter { !SmartChannels.isSmart(it) || it.id.endsWith("_" + AutoChannels.profileId()) }
    fun asLive(): List<Channel> = mine.map { Channel(it.name, SCHEME + it.id, GROUP, null, "mych:" + it.id) }
    fun defOf(ch: Channel): Def? = if (ch.url.startsWith(SCHEME)) all.firstOrNull { it.id == ch.url.removePrefix(SCHEME) } else null
    fun guide(d: Def): List<Programme> {
        val slots = synchronized(built) { built[d.id]?.second } ?: return emptyList()
        return upcoming(d, slots, 30).map { (st, s) -> Programme("mych:" + d.id, s.title, s.sub, st, st + s.durationMs, icon = s.thumb) }
    }
    /** Builds every channel's schedule in the background (for the guide). */
    suspend fun warm(ctx: Context) {
        val plex = plexRef ?: return
        for (d in all) {
            if (synchronized(built) { built.containsKey(d.id) }) continue
            withContext(Dispatchers.IO) { runCatching { slots(ctx, plex, liveSource(), d) } }
            guideVersion++
        }
    }

    /** One tap "Make a TV channel" from any title, list, show, collection, genre or YouTube channel. */
    fun make(name: String, source: Source, open: Boolean = true): Def {
        val d = all.firstOrNull { it.sources.size == 1 && it.sources[0] == source } ?: quick(name, listOf(source))
        if (open) watchFromLive?.invoke(d)
        return d
    }

    /** The channel source for a Plex title: a show's episodes, a collection, or (for a movie) its first genre. Blocking. */
    fun sourceFor(plex: PlexViewModel, i: PlexItem): Source? = when (i.type) {
        "show" -> Source("plex", "/library/metadata/${i.ratingKey}/allLeaves", i.title)
        "season" -> Source("plex", "/library/metadata/${i.ratingKey}/children", i.displayTitle)
        "collection" -> Source("plex", "/library/collections/${i.ratingKey}/children", i.title)
        "episode" -> i.showKey?.let { Source("plex", "/library/metadata/$it/allLeaves", i.displayTitle) }
        "movie" -> {
            val srv = plex.server; val lib = i.sectionId; val g = i.genres.firstOrNull()
            if (srv == null || lib == null || g == null) null
            else PlexApi.genres(srv, plex.clientId, lib).firstOrNull { it.title.equals(g, true) }?.let { Source("plex", it.path, "$g movies") }
        }
        else -> null
    }

    /** For the assistant: a channel from a plain description (blocking). */
    fun quick(name: String, sources: List<Source>): Def = Def(newId(), name, sources).also { upsert(it) }
}

/** My Channels: the list with what's on now, editor, and the channel player. */
@Composable
fun MyChannelsScreen(plex: PlexViewModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { MyChannels.load() }
    var editing by remember { mutableStateOf<MyChannels.Def?>(null) }
    var watching by remember { mutableStateOf<MyChannels.Def?>(MyChannels.pendingWatch) }
    LaunchedEffect(Unit) { MyChannels.pendingWatch = null }
    val liveList = remember { MyChannels.liveSource() }

    watching?.let { d -> ChannelTv(plex, liveList, d, onSwitch = { step ->
        val l = MyChannels.all; val i = l.indexOfFirst { it.id == d.id }
        if (l.isNotEmpty()) watching = l[Math.floorMod(i + step, l.size)]
    }) { watching = null }; return }
    editing?.let { d -> ChannelEditor(plex, d) { editing = null }; return }

    BackHandler(onBack = onClose)
    FullVideoOn()
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("←") }
                Text("My Channels", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                var ideas by remember { mutableStateOf<List<Pair<AutoChannels.Idea, Int>>?>(null) }
                val ideaScope = rememberCoroutineScope()
                OutlinedButton(onClick = { ideas = emptyList(); ideaScope.launch { ideas = withContext(Dispatchers.IO) { runCatching { AutoChannels.suggest(plex) }.getOrDefault(emptyList()) } } },
                    modifier = Modifier.padding(end = 8.dp).focusRing(ButtonShape)) { Text("✨ Make channels for me") }
                ideas?.let { list ->
                    AlertDialog(onDismissRequest = { ideas = null }, title = { Text("✨ Channels from your library") },
                        text = {
                            Column {
                                if (list.isEmpty()) Text("Looking through your Plex libraries…")
                                list.forEach { (idea, n) ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("${idea.name} · $n videos", modifier = Modifier.weight(1f))
                                        val added = MyChannels.all.any { d -> d.sources.any { it.kind == "plex_match" && it.value.endsWith("|" + idea.regex) } }
                                        TextButton(enabled = !added, onClick = { AutoChannels.add(plex, idea) }, modifier = Modifier.focusRing(ButtonShape)) { Text(if (added) "✓ Added" else "Add") }
                                    }
                                }
                            }
                        },
                        confirmButton = { TextButton(onClick = { ideas = null }, modifier = Modifier.focusRing(ButtonShape)) { Text("Done") } })
                }
                Button(onClick = { editing = MyChannels.Def(MyChannels.newId(), "", emptyList()) }, modifier = Modifier.focusRing(ButtonShape)) { Text("＋ New channel") }
            }
            Text("Make a channel from anything: Plex genres, studios, collections, a language, your Trakt lists, YouTube channels and playlists. It plays on a schedule like real TV and shows up in Live TV and the Guide under 📺 My Channels.",
                style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
        }
        if (MyChannels.mine.isEmpty()) item { Text("No channels yet.", modifier = Modifier.padding(top = 12.dp)) }
        items(MyChannels.mine.distinctBy { it.id }, key = { it.id }) { d ->
            var next by remember(d) { mutableStateOf<List<Pair<Long, MyChannels.Slot>>?>(null) }
            LaunchedEffect(d) { next = withContext(Dispatchers.IO) { MyChannels.upcoming(d, MyChannels.slots(ctx, plex, liveList, d), 4) } }
            val fmt = remember { java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).focusRing(RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1E1F24))
                    .clickable { watching = d }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    AsyncImage(model = next?.firstOrNull()?.second?.thumb, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.size(64.dp, 96.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFF333333)))
                    Column(Modifier.padding(start = 12.dp)) {
                        Text("📺 " + d.name, style = MaterialTheme.typography.titleMedium)
                        when {
                            next == null -> Text("Building the schedule…", color = Color(0xFF999999))
                            next!!.isEmpty() -> Text("Nothing to play: check the sources (and that Plex/Trakt are signed in).", color = Color(0xFFFFB74D))
                            else -> next!!.forEachIndexed { i, (t, s) ->
                                Text((if (i == 0) "Now: " else fmt.format(java.util.Date(t)) + "  ") + s.title + " · " + s.sub, maxLines = 1,
                                    style = MaterialTheme.typography.bodySmall, color = if (i == 0) Color.White else Color(0xFFAAAAAA))
                            }
                        }
                    }
                }
                TextButton(onClick = { editing = d }, modifier = Modifier.focusRing(ButtonShape)) { Text("Edit") }
            }
        }
    }
}

@Composable
private fun ChannelEditor(plex: PlexViewModel, start: MyChannels.Def, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(start.name) }
    var shuffle by remember { mutableStateOf(start.shuffle) }
    var sources by remember { mutableStateOf(start.sources) }
    var adding by remember { mutableStateOf<String?>(null) }    // which picker is open
    var choices by remember { mutableStateOf<List<MyChannels.Source>>(emptyList()) }
    var text by remember { mutableStateOf("") }
    BackHandler(onBack = onDone)

    fun pick(kind: String) {
        adding = kind; choices = emptyList(); text = ""
        scope.launch {
            choices = withContext(Dispatchers.IO) {
                runCatching {
                    val libs = plex.libraries.filter { it.type == "movie" || it.type == "show" }
                    val srv = plex.server
                    when (kind) {
                        "plex_lib" -> libs.map { MyChannels.Source("plex", "/library/sections/${it.id}/all", it.title) }
                        "plex_genre" -> if (srv == null) emptyList() else libs.flatMap { l -> PlexApi.genres(srv, plex.clientId, l.id).map { MyChannels.Source("plex", it.path, "${l.title}: ${it.title}") } }
                        "plex_studio" -> if (srv == null) emptyList() else libs.flatMap { l ->
                            PlexApi.directories(srv, plex.clientId, "/library/sections/${l.id}/studio").take(80).map { (k, t) ->
                                MyChannels.Source("plex", "/library/sections/${l.id}/all?studio=" + java.net.URLEncoder.encode(t, "UTF-8"), "${l.title}: $t") } }
                        "plex_collection" -> if (srv == null) emptyList() else libs.flatMap { l ->
                            plex.listing("/library/sections/${l.id}/collections", 200).map { c -> MyChannels.Source("plex", "/library/collections/${c.ratingKey}/children", "${l.title}: ${c.title}") } }
                        "plex_lang" -> libs.flatMap { l -> listOf("es" to "Spanish", "hi" to "Hindi", "ta" to "Tamil", "te" to "Telugu", "ko" to "Korean", "ja" to "Japanese",
                            "zh" to "Chinese", "th" to "Thai", "fr" to "French", "de" to "German", "it" to "Italian", "pt" to "Portuguese").map { (c, n) ->
                            MyChannels.Source("plex_lang", "${l.id}|$c", "${l.title} in $n") } }
                        "trakt" -> listOf(MyChannels.Source("trakt_watchlist", "", "Trakt watchlist"), MyChannels.Source("trakt_collection", "", "Trakt collection")) +
                            (TraktAccount.token(ctx)?.let { tk -> TraktApi.myLists(TraktAccount.clientId(ctx), tk).map { MyChannels.Source("trakt_list", it.id, "Trakt list: ${it.name}") } }.orEmpty()) +
                            runCatching { TraktApi.trendingLists(TraktAccount.clientId(ctx), 30).map { MyChannels.Source("trakt_list", it.id, "🔥 Trending: ${it.name} (${it.count})") } }.getOrDefault(emptyList()) +
                            runCatching { TraktApi.popularLists(TraktAccount.clientId(ctx), 40).map { MyChannels.Source("trakt_list", it.id, "⭐ Popular: ${it.name} (${it.count})") } }.getOrDefault(emptyList())
                        "mdblist" -> if (MdbList.key.isEmpty()) emptyList() else
                            runCatching { MdbList.myLists().map { MyChannels.Source("mdb_list", it.id, "MDBList (mine): ${it.name}") } }.getOrDefault(emptyList()) +
                            runCatching { MdbList.topLists().map { MyChannels.Source("mdb_list", it.id, "MDBList top: ${it.name} (${it.count})") } }.getOrDefault(emptyList())
                        "cinemeta" -> OnlineLists.cinemetaSources()
                        else -> emptyList()
                    }
                }.getOrDefault(emptyList())
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = onDone, modifier = Modifier.focusRing(ButtonShape)) { Text("←") }
                OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Channel name") }, modifier = Modifier.weight(1f))
                Text("Shuffle"); Switch(shuffle, { shuffle = it }, modifier = Modifier.focusRing(ButtonShape))
                Button(enabled = name.isNotBlank() && sources.isNotEmpty(), onClick = { MyChannels.upsert(start.copy(name = name.trim(), sources = sources, shuffle = shuffle)); onDone() },
                    modifier = Modifier.focusRing(ButtonShape)) { Text("Save") }
                if (MyChannels.all.any { it.id == start.id }) OutlinedButton(onClick = { MyChannels.remove(start.id); onDone() }, modifier = Modifier.focusRing(ButtonShape)) { Text("Delete") }
            }
        }
        item { Text("Sources", style = MaterialTheme.typography.titleMedium) }
        items(sources.distinctBy { it.kind + it.value }, key = { it.kind + it.value }) { s ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("• " + s.label, modifier = Modifier.weight(1f))
                TextButton(onClick = { sources = sources - s }, modifier = Modifier.focusRing(ButtonShape)) { Text("Remove") }
            }
        }
        item {
            Text("Add", style = MaterialTheme.typography.titleMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val opts = listOf("plex_lib" to "Plex library", "plex_genre" to "Genre", "plex_studio" to "Studio / network", "plex_collection" to "Collection",
                    "plex_lang" to "Language", "trakt" to "Trakt lists", "online" to "🔎 Find or paste a list", "mdblist" to "MDBList", "cinemeta" to "Cinemeta (popular)",
                    "yt_channel" to "YouTube channel", "yt_playlist" to "YouTube playlist",
                    "yt_search" to "YouTube search")
                items(opts) { (k, l) -> OutlinedButton(onClick = { pick(k) }, modifier = Modifier.focusRing(ButtonShape)) { Text(l) } }
            }
        }
        adding?.let { k ->
            if (k == "online") item {
                // Paste a Trakt / MDBList / IMDb link, or search every public Trakt list (and Cinemeta) by words.
                var note by remember { mutableStateOf<String?>(null) }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Paste a list link (trakt.tv, mdblist.com, imdb.com/list or IMDb charts) or type words to search lists people made (e.g. \"80s horror\", \"Christmas\", \"A24\").",
                        style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Link or search words") }, modifier = Modifier.weight(1f))
                        Button(enabled = text.isNotBlank(), onClick = {
                            val t = text.trim(); note = null
                            val src = OnlineLists.fromLink(t)
                            when {
                                src != null -> { sources = sources + src; adding = null }
                                OnlineLists.unsupportedHint(t) != null -> note = OnlineLists.unsupportedHint(t)
                                t.contains("://") || t.contains(".com/") -> note = "TV Hub can't read that link. Trakt, MDBList and IMDb list links work."
                                else -> scope.launch {
                                    note = "Searching…"
                                    choices = withContext(Dispatchers.IO) {
                                        runCatching { TraktApi.searchLists(TraktAccount.clientId(ctx), t).map { MyChannels.Source("trakt_list", it.id, "Trakt: ${it.name} (${it.count})" + (it.owner?.let { o -> " · $o" } ?: "")) } }.getOrDefault(emptyList()) +
                                            OnlineLists.cinemetaSources().filter { it.label.contains(t, true) }
                                    }
                                    note = if (choices.isEmpty()) "No lists found for \"$t\"." else null
                                }
                            }
                        }, modifier = Modifier.focusRing(ButtonShape)) { Text("Go") }
                    }
                    note?.let { Text(it, color = Color(0xFFFFB74D), style = MaterialTheme.typography.bodySmall) }
                }
            }
            if (k == "online") items(choices.filter { c -> sources.none { it.kind == c.kind && it.value == c.value } }.distinctBy { it.kind + it.value }.take(200), key = { "o" + it.kind + it.value }) { c ->
                TextButton(onClick = { sources = sources + c }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) { Text("＋ " + c.label, modifier = Modifier.fillMaxWidth()) }
            } else if (k.startsWith("yt_") || k == "live") item {
                val hint = when (k) { "yt_channel" -> "Channel name or link"; "yt_playlist" -> "Playlist link"; "yt_search" -> "Search words (e.g. 90s cartoons)"; else -> "Channel or group name contains…" }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(text, { text = it }, singleLine = true, label = { Text(hint) }, modifier = Modifier.weight(1f))
                    Button(enabled = text.isNotBlank(), onClick = {
                        val t = text.trim()
                        if (k == "yt_channel" && !t.startsWith("http")) scope.launch {
                            // A name: find the channel.
                            val ch = withContext(Dispatchers.IO) { runCatching { YouTube.search(t).second.firstOrNull() }.getOrNull() }
                            if (ch != null) sources = sources + MyChannels.Source("yt_channel", ch.url, "YouTube: ${ch.name}")
                        } else sources = sources + MyChannels.Source(k, t, when (k) { "yt_channel" -> "YouTube channel"; "yt_playlist" -> "YouTube playlist"; "yt_search" -> "YouTube: $t"; else -> "Live: $t" })
                        adding = null
                    }, modifier = Modifier.focusRing(ButtonShape)) { Text("Add") }
                }
            } else {
                if (choices.isEmpty()) item { Text(if (k == "mdblist" && MdbList.key.isEmpty()) "Add your free MDBList key in Settings > Services first (or paste an MDBList link with 🔎 Find or paste a list)." else "Loading…", color = Color(0xFF999999)) }
                items(choices.filter { c -> sources.none { it.kind == c.kind && it.value == c.value } }.distinctBy { it.kind + it.value }.take(300), key = { "c" + it.kind + it.value }) { c ->
                    TextButton(onClick = { sources = sources + c }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) { Text("＋ " + c.label, modifier = Modifier.fillMaxWidth()) }
                }
            }
        }
    }
}

/** Full-screen channel: plays what's on now from the right point, then the next programme; ▲▼ change channel. */
@Composable
private fun ChannelTv(plex: PlexViewModel, live: List<Channel>, d: MyChannels.Def, onSwitch: (Int) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var slots by remember(d.id) { mutableStateOf<List<MyChannels.Slot>?>(null) }
    var current by remember(d.id) { mutableStateOf<MyChannels.Slot?>(null) }
    var info by remember { mutableStateOf(true) }
    var problem by remember { mutableStateOf<String?>(null) }
    val player = remember { ExoPlayer.Builder(ctx).setMediaSourceFactory(Net.mediaSources(ctx)).build().apply { playWhenReady = true }.also { RingDoor.track(it); VoiceControl.track(it) } }
    val focus = remember { FocusRequester() }
    DisposableEffect(Unit) { onDispose { player.release() } }
    BackHandler(onBack = onClose)

    suspend fun tune() {
        val l = slots ?: return
        if (l.isEmpty()) { problem = "Nothing to play on this channel."; return }
        val (i, off) = MyChannels.now(d, l)
        val s = l[i]; current = s; problem = null; info = true
        Kids.logWatch("My Channels: ${d.name} – ${s.title}")
        runCatching {
            when (s.kind) {
                "plex" -> {
                    val item = withContext(Dispatchers.IO) { plex.listing("/library/metadata/${s.key}", 1).firstOrNull() } ?: throw Exception("Not on Plex any more")
                    val url = plex.streamUrl(item) ?: throw Exception("Can't play this title")
                    player.setMediaItem(MediaItem.fromUri(url), off)
                }
                "addon" -> {
                    // Not on Plex: the first direct link from your Stremio add-ons.
                    val st = Stremio.streams("movie", s.key).first.firstOrNull { it.url != null } ?: throw Exception("No add-on has a playable link for this")
                    player.setMediaItem(MediaItem.fromUri(st.url!!), off)
                }
                "yt" -> {
                    val info2 = withContext(Dispatchers.IO) { YouTube.stream(s.key) }
                    player.setMediaSource(YouTube.mediaSource(info2, 1080), off)
                }
                else -> player.setMediaItem(MediaItem.fromUri(s.key))
            }
            player.prepare(); player.play()
        }.onFailure { problem = (it.message ?: "Couldn't play") + " — " + Ui.tr("skipping"); delay(3000); slots = l - s; tune() }
    }

    LaunchedEffect(d.id) {
        slots = withContext(Dispatchers.IO) { MyChannels.slots(ctx, plex, live, d) }
        tune()
        runCatching { focus.requestFocus() }
    }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) scope.launch { tune() } }
        }
        player.addListener(l); onDispose { player.removeListener(l) }
    }
    LaunchedEffect(info) { if (info) { delay(5000); info = false } }
    // Live slots last an hour: move on when the hour is up.
    LaunchedEffect(current) { if (current?.kind == "live") { delay(MyChannels.now(d, slots.orEmpty()).let { (i, off) -> (slots!![i].durationMs - off).coerceAtLeast(5000) }); tune() } }

    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(focus).focusable().onKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
        when (e.key) {
            Key.DirectionUp, Key.ChannelUp -> { onSwitch(-1); true }
            Key.DirectionDown, Key.ChannelDown -> { onSwitch(1); true }
            Key.DirectionCenter, Key.Enter, Key.Info -> { info = !info; true }
            else -> false
        }
    }) {
        AndroidView({ PlayerView(it).apply { useController = false; this.player = player } }, Modifier.fillMaxSize())
        if (info || problem != null) Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0xCC000000)).padding(24.dp)) {
            Text("📺 " + d.name, color = Color(0xFF4D8DFF), style = MaterialTheme.typography.titleMedium)
            current?.let { Text(it.title, style = MaterialTheme.typography.titleLarge); Text(it.sub, color = Color(0xFFBBBBBB)) }
            slots?.let { l -> MyChannels.upcoming(d, l, 2).getOrNull(1)?.let { (t, s) ->
                Text("Up next " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(t)) + ": " + s.title, color = Color(0xFF999999)) } }
            problem?.let { Text(it, color = Color(0xFFFFB74D)) }
            if (slots == null) Text("Building the schedule…")
            Text("▲▼ change channel · OK info", color = Color(0xFF777777), style = MaterialTheme.typography.bodySmall)
        }
    }
}
