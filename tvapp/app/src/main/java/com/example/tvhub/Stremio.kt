package com.example.tvhub

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Stremio add-ons: the open add-on protocol (manifest, catalog, meta, stream). Users install add-ons by link;
 * catalogs show as rows and streams play in TV Hub's player or the chosen external player. Only direct web links
 * play (http/https); torrent streams are not supported.
 */
object Stremio {
    private const val KEY = "stremio_addons"
    const val CINEMETA = "https://v3-cinemeta.strem.io/manifest.json"

    data class Catalog(val type: String, val id: String, val name: String, val search: Boolean, val needsExtra: Boolean)
    data class Addon(val url: String, val id: String, val name: String, val resources: Map<String, Pair<Set<String>, List<String>>>,
                     val types: Set<String>, val catalogs: List<Catalog>, val idPrefixes: List<String>) {
        val base get() = url.removeSuffix("/manifest.json")
        fun serves(res: String, type: String, id: String): Boolean {
            val (types, prefixes) = resources[res] ?: return false
            val t = types.ifEmpty { this.types }
            val p = prefixes.ifEmpty { idPrefixes }
            return type in t && (p.isEmpty() || p.any { id.startsWith(it) })
        }
    }
    data class Meta(val id: String, val type: String, val name: String, val poster: String?, val background: String? = null,
                    val year: String = "", val description: String = "", val videos: List<Video> = emptyList())
    data class Video(val id: String, val title: String, val season: Int, val episode: Int)
    data class Stream(val addon: String, val title: String, val url: String?, val external: String?, val yt: String?)

    @Volatile private var cache: List<Addon>? = null

    fun urls(): List<String> = Opt.str(KEY, "").let { raw ->
        if (raw.isEmpty()) listOf(CINEMETA) else runCatching { JSONArray(raw).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(listOf(CINEMETA))
    }
    private fun saveUrls(l: List<String>) { Opt.set(KEY, JSONArray(l.distinct()).toString()); cache = null }

    /** stremio:// links and pages to the manifest link. */
    fun normalize(link: String): String {
        var u = link.trim().replace(Regex("^stremio://"), "https://")
        if (!u.startsWith("http")) u = "https://$u"
        if (!u.endsWith("manifest.json")) u = u.trimEnd('/') + "/manifest.json"
        return u
    }

    /** Installs an add-on (blocking). Returns its name. */
    fun install(link: String): String {
        val u = normalize(link)
        val a = manifest(u)
        saveUrls(urls() + u)
        return a.name
    }
    fun remove(url: String) = saveUrls(urls() - url)

    private fun manifest(url: String): Addon {
        val o = JSONObject(Net.cachedText(url, 86_400_000L, "The add-on"))
        val res = HashMap<String, Pair<Set<String>, List<String>>>()
        o.optJSONArray("resources")?.let { a ->
            for (i in 0 until a.length()) {
                val r = a.get(i)
                if (r is String) res[r] = emptySet<String>() to emptyList()
                else if (r is JSONObject) res[r.getString("name")] = strings(r.optJSONArray("types")).toSet() to strings(r.optJSONArray("idPrefixes"))
            }
        }
        val cats = o.optJSONArray("catalogs")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { c ->
                val extras = c.optJSONArray("extra")?.let { e -> (0 until e.length()).map { e.getJSONObject(it) } }.orEmpty()
                Catalog(c.getString("type"), c.getString("id"), c.optString("name", c.getString("id")),
                    extras.any { it.optString("name") == "search" } || strings(c.optJSONArray("extraSupported")).contains("search"),
                    extras.any { it.optBoolean("isRequired") } || strings(c.optJSONArray("extraRequired")).isNotEmpty())
            }
        }.orEmpty()
        return Addon(url, o.optString("id"), o.optString("name", "Add-on"), res, strings(o.optJSONArray("types")).toSet(), cats, strings(o.optJSONArray("idPrefixes")))
    }
    private fun strings(a: JSONArray?) = a?.let { (0 until it.length()).map { i -> it.getString(i) } }.orEmpty()

    /** The installed add-ons (blocking; manifests are cached until the list changes). */
    suspend fun addons(): List<Addon> = cache ?: coroutineScope {
        val want = urls()
        val got = want.map { u -> async(Dispatchers.IO) { runCatching { manifest(u) }.getOrNull() } }.awaitAll()
        // Kept only when every add-on answered: one that failed (network blip) is tried again next time, not gone all session.
        got.filterNotNull().also { if (it.size == want.size) cache = it }
    }

    private fun metaOf(o: JSONObject) = Meta(o.optString("id"), o.optString("type"), o.optString("name"),
        o.optString("poster").ifEmpty { null }, o.optString("background").ifEmpty { null },
        o.optString("releaseInfo", o.optString("year")), o.optString("description"),
        o.optJSONArray("videos")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { v ->
            Video(v.optString("id"), v.optString("title", v.optString("name")), v.optInt("season"), v.optInt("episode", v.optInt("number")))
        } }.orEmpty())

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun catalog(a: Addon, c: Catalog, search: String? = null, skip: Int = 0): List<Meta> {
        val extra = listOfNotNull(search?.let { "search=" + enc(it) }, if (skip > 0) "skip=$skip" else null).joinToString("&")
        val url = a.base + "/catalog/${c.type}/${enc(c.id)}" + (if (extra.isNotEmpty()) "/$extra" else "") + ".json"
        val o = JSONObject(Net.cachedText(url, 6 * 3_600_000L, a.name))
        return o.optJSONArray("metas")?.let { m -> (0 until m.length()).map { metaOf(m.getJSONObject(it)) } }.orEmpty()
    }

    suspend fun meta(type: String, id: String): Meta? = addons().filter { it.serves("meta", type, id) }.firstNotNullOfOrNull { a ->
        withContext(Dispatchers.IO) { runCatching { metaOf(JSONObject(Net.cachedText(a.base + "/meta/$type/${enc(id)}.json", 86_400_000L, a.name)).getJSONObject("meta")) }.getOrNull() }
    }

    /** Streams for a movie ("tt…") or episode ("tt…:season:episode") from every add-on that has them. */
    suspend fun streams(type: String, id: String): Pair<List<Stream>, Int> = coroutineScope {
        var torrents = 0
        val all = addons().filter { it.serves("stream", type, id) }.map { a ->
            async(Dispatchers.IO) {
                runCatching {
                    val arr = JSONObject(Net.cachedText(a.base + "/stream/$type/${enc(id)}.json", 10 * 60_000L, a.name)).optJSONArray("streams") ?: JSONArray()
                    (0 until arr.length()).map { arr.getJSONObject(it) }.mapNotNull { s ->
                        val title = listOf(s.optString("name"), s.optString("title"), s.optString("description")).filter { it.isNotBlank() }.joinToString(" · ").replace("\n", " ")
                        val url = s.optString("url").takeIf { it.startsWith("http") }
                        val ext = s.optString("externalUrl").takeIf { it.startsWith("http") }
                        val yt = s.optString("ytId").ifEmpty { null }
                        if (url == null && ext == null && yt == null) { if (s.has("infoHash")) synchronized(this@Stremio) { torrents++ }; null }
                        else Stream(a.name, title.ifEmpty { a.name }, url, ext, yt)
                    }
                }.getOrDefault(emptyList())
            }
        }.awaitAll().flatten()
        all to torrents
    }

    fun open(ctx: Context, s: Stream, title: String) {
        when {
            s.url != null -> VideoActivity.play(ctx, s.url, title)
            s.yt != null -> runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/watch?v=" + s.yt)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            s.external != null -> { Browser.pending = s.external; runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(s.external)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        }
    }
}

/** Add-ons home: install/remove, search, the catalogs as rows. Opening a title shows its streams. */
@Composable
fun StremioScreen(plex: PlexViewModel, start: Stremio.Meta? = null, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var addons by remember { mutableStateOf<List<Stremio.Addon>?>(null) }
    var reload by remember { mutableStateOf(0) }
    var link by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var searchFor by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    var open by remember { mutableStateOf(start) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(reload) { addons = Stremio.addons() }

    open?.let { m -> StremioTitle(plex, m) { if (start != null) onClose() else open = null }; return }
    BackHandler(onBack = onClose)
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("←") }
                Text("Add-ons", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            }
            Text("Stremio add-ons: paste an add-on's link (…/manifest.json or stremio://…). Only direct web streams play; torrents aren't supported. You're responsible for the add-ons you install.",
                style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(link, { link = it }, singleLine = true, label = { Text("Add-on link") }, modifier = Modifier.weight(1f))
                Button(enabled = !busy && link.isNotBlank(), onClick = {
                    busy = true; msg = null
                }, modifier = Modifier.focusRing(ButtonShape)) { Text("Install") }
            }
            if (busy) LaunchedEffect(link) {
                msg = withContext(Dispatchers.IO) { runCatching { Ui.tr("Installed") + " " + Stremio.install(link) }.getOrElse { Ui.tr("Couldn't install it:") + " " + (it.message ?: "") } }
                busy = false; link = ""; reload++
            }
            msg?.let { Text(it, color = Color(0xFFFFB74D)) }
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(addons.orEmpty().distinctBy { it.url }, key = { it.url }) { a ->
                    Row(Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0xFF1E1F24)).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("🧩 " + a.name)
                        TextButton(onClick = { Stremio.remove(a.url); reload++ }, modifier = Modifier.focusRing(ButtonShape)) { Text("✕") }
                    }
                }
            }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it }, singleLine = true, label = { Text("Search the add-ons") }, modifier = Modifier.weight(1f))
                Button(onClick = { searchFor = query.trim() }, modifier = Modifier.focusRing(ButtonShape)) { Text("Search") }
            }
        }
        if (addons == null) item { Text("Loading add-ons…") }
        val cats = addons.orEmpty().flatMap { a -> a.catalogs.map { a to it } }
        val shown = if (searchFor.isNotEmpty()) cats.filter { it.second.search } else cats.filter { !it.second.needsExtra }.take(12)
        items(shown.distinctBy { (a, c) -> a.url + c.type + c.id + searchFor }, key = { (a, c) -> a.url + c.type + c.id + searchFor }) { (a, c) ->
            var metas by remember { mutableStateOf<List<Stremio.Meta>?>(null) }
            LaunchedEffect(Unit) { metas = withContext(Dispatchers.IO) { runCatching { Stremio.catalog(a, c, searchFor.ifEmpty { null }) }.getOrDefault(emptyList()) } }
            if (metas?.isEmpty() == true) return@items
            Column {
                Text("${c.name} · ${c.type} · ${a.name}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 4.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(metas.orEmpty().distinctBy { it.id }, key = { it.id }) { m ->
                        Column(Modifier.width(120.dp).focusRing(CardShape, 1.06f).clip(CardShape).clickable { open = m }) {
                            AsyncImage(model = m.poster, contentDescription = m.name, contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(Color(0xFF222222)))
                            Text(m.name, maxLines = 1, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(4.dp))
                        }
                    }
                }
            }
        }
    }
}

/** One title: description, episodes for a show, and the add-ons' streams. */
@Composable
fun StremioTitle(plex: PlexViewModel, start: Stremio.Meta, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var meta by remember { mutableStateOf(start) }
    var season by remember { mutableStateOf<Int?>(null) }
    var target by remember { mutableStateOf<Pair<String, String>?>(if (start.type == "movie") start.id to start.name else null) }
    var streams by remember { mutableStateOf<List<Stremio.Stream>?>(null) }
    var torrents by remember { mutableStateOf(0) }
    BackHandler(onBack = onClose)
    LaunchedEffect(start.id) { Stremio.meta(start.type, start.id)?.let { meta = it; season = it.videos.map { v -> v.season }.filter { s -> s > 0 }.minOrNull() } }
    LaunchedEffect(target) {
        val t = target ?: return@LaunchedEffect
        streams = null
        val (s, n) = Stremio.streams(meta.type, t.first); streams = s; torrents = n
    }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                AsyncImage(model = meta.poster, contentDescription = null, contentScale = ContentScale.Crop,
                    modifier = Modifier.size(120.dp, 180.dp).clip(CardShape).background(Color(0xFF222222)))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("←") }
                        Text(meta.name, style = MaterialTheme.typography.titleLarge)
                    }
                    if (meta.year.isNotEmpty()) Text(meta.year, color = Color(0xFFAAAAAA))
                    Text(meta.description, maxLines = 6, style = MaterialTheme.typography.bodySmall)
                    if (TraktAccount.signedIn && meta.id.startsWith("tt")) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val tid = TraktId(meta.name, meta.id.substringBefore(':'), null, null, meta.type == "series")
                        TextButton(onClick = { plex.traktSetWatchlist(tid, true) }, modifier = Modifier.focusRing(ButtonShape)) { Text("＋ Trakt Watchlist") }
                        TextButton(onClick = { plex.traktSetCollection(tid, true) }, modifier = Modifier.focusRing(ButtonShape)) { Text("▦ Trakt Collection") }
                    }
                }
            }
        }
        if (meta.type == "series") {
            val seasons = meta.videos.map { it.season }.distinct().sorted()
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(seasons) { s -> TextButton(onClick = { season = s }, modifier = Modifier.focusRing(ButtonShape)) { Text((if (s == season) "● " else "") + if (s == 0) "Specials" else "Season $s") } }
                }
            }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(meta.videos.filter { it.season == season }.sortedBy { it.episode }.distinctBy { "${it.season}:${it.episode}:${it.id}" }, key = { "${it.season}:${it.episode}:${it.id}" }) { v ->
                        TextButton(onClick = { target = v.id to "${meta.name} S${v.season}E${v.episode}" }, modifier = Modifier.focusRing(ButtonShape)) {
                            Text((if (target?.first == v.id) "▶ " else "") + "E${v.episode} " + v.title.take(24))
                        }
                    }
                }
            }
        }
        target?.let { (_, label) ->
            item { Text("Streams for $label", style = MaterialTheme.typography.titleMedium) }
            if (streams == null) item { Text("Asking the add-ons…") }
            else if (streams!!.isEmpty()) item { Text(if (torrents > 0) "Only torrent streams were found; TV Hub doesn't play torrents." else "No add-on has a stream for this.") }
            items(streams.orEmpty()) { s ->
                Row(Modifier.fillMaxWidth().focusRing(RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1E1F24))
                    .clickable { Stremio.open(ctx, s, label) }.padding(12.dp)) {
                    Text(if (s.url != null) "▶" else "↗", modifier = Modifier.width(28.dp))
                    Column { Text(s.title, maxLines = 2); Text(s.addon, style = MaterialTheme.typography.bodySmall, color = Color(0xFF999999)) }
                }
            }
        }
    }
}
