package com.example.tvhub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Movies and Series from the active Xtream Codes login (player_api.php), like TiviMate and IPTV Smarters:
 * the provider's categories, loaded one at a time when opened, posters and plots, and series grouped into seasons
 * and episodes. Plays /movie/user/pass/id.ext and /series/user/pass/id.ext. Lists are kept for 6 hours (MetaDb).
 */
object XtreamVod {
    var open by mutableStateOf(false)

    data class Category(val id: String, val name: String)
    data class Movie(val id: String, val name: String, val poster: String?, val rating: Double, val ext: String, val year: String, val tmdb: String? = null)
    data class Series(val id: String, val name: String, val cover: String?, val plot: String?, val rating: Double, val year: String, val tmdb: String? = null)
    /** A series to open when the page opens (from a title page's "Play from your provider"). */
    var pendingSeries by mutableStateOf<Series?>(null)
    data class Episode(val id: String, val season: Int, val number: Int, val title: String, val ext: String, val plot: String?,
                       val image: String?, val minutes: Int)
    data class SeriesInfo(val plot: String?, val backdrop: String?, val cast: String?, val genre: String?, val episodes: List<Episode>)

    /** The active playlist is an Xtream Codes login (M3U links have no movie or series lists to ask for). */
    val available: Boolean get() = Playlists.active?.type == "xc"

    private fun account(): XtreamApi.Account? =
        Playlists.active?.takeIf { it.type == "xc" }?.let { XtreamApi.Account(it.server.trim(), it.user.trim(), it.pass) }

    private fun cached(a: XtreamApi.Account, action: String): String =
        MetaDb.cached("xcvod:${XtreamApi.normalize(a.server)}:${a.user}:$action", 6 * 3_600_000L) { XtreamApi.api(a, action) }

    private fun arr(text: String): List<JSONObject> = runCatching { JSONArray(text) }.getOrNull()?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
    private fun JSONObject.str(k: String): String? = optString(k).trim().takeIf { it.isNotEmpty() && it != "null" }
    private fun JSONObject.num(k: String): Double = optString(k).toDoubleOrNull() ?: 0.0

    fun categories(series: Boolean): List<Category> {
        val a = account() ?: return emptyList()
        return arr(cached(a, if (series) "get_series_categories" else "get_vod_categories"))
            .mapNotNull { o -> o.str("category_id")?.let { Category(it, o.str("category_name") ?: it) } }
    }

    fun movies(categoryId: String): List<Movie> {
        val a = account() ?: return emptyList()
        return arr(cached(a, "get_vod_streams&category_id=$categoryId")).mapNotNull { o ->
            val id = o.str("stream_id") ?: return@mapNotNull null
            Movie(id, o.str("name") ?: "", o.str("stream_icon"), o.num("rating"), o.str("container_extension") ?: "mp4",
                o.str("year") ?: o.str("releaseDate")?.take(4) ?: "", tmdbOf(o))
        }
    }

    private fun tmdbOf(o: JSONObject): String? = (o.str("tmdb") ?: o.str("tmdb_id"))?.takeIf { it.all(Char::isDigit) && it != "0" }

    // Provider names carry extras: "EN - The Bear (2022) [4K]", "|US| Dune". Compared without them.
    // "|US| ", "EN - ", "4K | ", "EN: " (a colon only after a two-letter code, so "CSI: Miami" stays whole).
    private val namePrefix = Regex("^\\W*(\\|[^|]{1,12}\\|\\s*|[A-Z0-9]{2,4}\\s*[-|]\\s+|[A-Z]{2}\\s*:\\s+)")
    private val nameTags = Regex("[\\[(][^\\])]*[\\])]")
    private fun yearIn(s: String) = Regex("\\((\\d{4})\\)").find(s)?.groupValues?.get(1)?.toIntOrNull() ?: 0
    /** The name without the provider's extras, for Trakt. */
    fun cleanName(s: String) = s.replace(namePrefix, "").replace(nameTags, "").replace(Regex("\\s{2,}"), " ").trim()
    fun norm(s: String) = s.replace(namePrefix, "").replace(nameTags, "").lowercase().replace("&", "and")
        .replace(Regex("^the\\s+"), "").filter { it.isLetterOrDigit() }
    private fun normRaw(s: String) = s.replace(nameTags, "").lowercase().replace("&", "and").replace(Regex("^the\\s+"), "").filter { it.isLetterOrDigit() }

    /**
     * Your provider's copy of a movie: by its TMDB number when the panel lists one, else by name and year. Reads the
     * whole movie list once (saved for 6 hours), only when a title page asks.
     */
    fun findMovie(title: String, year: Int, tmdb: String?): Movie? {
        val a = account() ?: return null
        val want = normRaw(title)
        return arr(cached(a, "get_vod_streams")).asSequence().mapNotNull { o ->
            val id = o.str("stream_id") ?: return@mapNotNull null
            val name = o.str("name") ?: return@mapNotNull null
            val t = tmdbOf(o)
            val y = (o.str("year") ?: o.str("releaseDate")?.take(4))?.toIntOrNull() ?: yearIn(name)
            val hit = (tmdb != null && t == tmdb) || ((norm(name) == want || normRaw(name) == want) && (year == 0 || y == 0 || kotlin.math.abs(y - year) <= 1))
            if (!hit) null else Movie(id, name, o.str("stream_icon"), o.num("rating"), o.str("container_extension") ?: "mp4", y.takeIf { it > 0 }?.toString() ?: "", t)
        }.firstOrNull()
    }

    /** Your provider's copy of a series, the same way. */
    fun findSeries(title: String, year: Int, tmdb: String?): Series? {
        val a = account() ?: return null
        val want = normRaw(title)
        return arr(cached(a, "get_series")).asSequence().mapNotNull { o ->
            val id = o.str("series_id") ?: return@mapNotNull null
            val name = o.str("name") ?: return@mapNotNull null
            val t = tmdbOf(o)
            val y = (o.str("releaseDate") ?: o.str("release_date") ?: "").take(4).toIntOrNull() ?: yearIn(name)
            val hit = (tmdb != null && t == tmdb) || ((norm(name) == want || normRaw(name) == want) && (year == 0 || y == 0 || kotlin.math.abs(y - year) <= 1))
            if (!hit) null else Series(id, name, o.str("cover"), o.str("plot"), o.num("rating"), y.takeIf { it > 0 }?.toString() ?: "", t)
        }.firstOrNull()
    }

    fun series(categoryId: String): List<Series> {
        val a = account() ?: return emptyList()
        return arr(cached(a, "get_series&category_id=$categoryId")).mapNotNull { o ->
            val id = o.str("series_id") ?: return@mapNotNull null
            Series(id, o.str("name") ?: "", o.str("cover"), o.str("plot"), o.num("rating"), (o.str("releaseDate") ?: o.str("release_date") ?: "").take(4), tmdbOf(o))
        }
    }

    fun seriesInfo(id: String): SeriesInfo? {
        val a = account() ?: return null
        val o = runCatching { JSONObject(cached(a, "get_series_info&series_id=$id")) }.getOrNull() ?: return null
        val info = o.optJSONObject("info")
        val eps = ArrayList<Episode>()
        // "episodes": { "1": [ ... ], "2": [ ... ] } (some panels send a list of lists instead)
        val e = o.opt("episodes")
        val groups: List<JSONArray> = when (e) {
            is JSONObject -> e.keys().asSequence().mapNotNull { e.optJSONArray(it) }.toList()
            is JSONArray -> (0 until e.length()).mapNotNull { e.optJSONArray(it) }
            else -> emptyList()
        }
        for (g in groups) for (i in 0 until g.length()) {
            val x = g.optJSONObject(i) ?: continue
            val eid = x.str("id") ?: continue
            val ei = x.optJSONObject("info")
            eps += Episode(eid, x.optString("season").toIntOrNull() ?: 0, x.optString("episode_num").toIntOrNull() ?: (i + 1),
                x.str("title") ?: "", x.str("container_extension") ?: "mp4", ei?.str("plot"), ei?.str("movie_image"),
                (ei?.optString("duration_secs")?.toIntOrNull() ?: 0) / 60)
        }
        val backdrop = info?.optJSONArray("backdrop_path")?.optString(0)?.takeIf { it.isNotBlank() }
        return SeriesInfo(info?.str("plot"), backdrop, info?.str("cast"), info?.str("genre"), eps.sortedWith(compareBy({ it.season }, { it.number })))
    }

    /** Where to play it: the account's server, /movie or /series, then the username, password and file. */
    fun url(kind: String, id: String, ext: String): String? {
        val a = account() ?: return null
        return "${XtreamApi.normalize(a.server)}/$kind/${XtreamApi.seg(a.user)}/${XtreamApi.seg(a.pass)}/$id.$ext"
    }
}

/** The Movies & Series page: Movies / Series, the provider's categories on the left, posters on the right. */
@Composable
fun XtreamVodScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val tv = rememberIsTv()
    var seriesMode by remember { mutableStateOf(false) }
    var cats by remember { mutableStateOf<List<XtreamVod.Category>?>(null) }
    var cat by remember { mutableStateOf<XtreamVod.Category?>(null) }
    var movies by remember { mutableStateOf<List<XtreamVod.Movie>?>(null) }
    var shows by remember { mutableStateOf<List<XtreamVod.Series>?>(null) }
    var openSeries by remember { mutableStateOf(XtreamVod.pendingSeries.also { XtreamVod.pendingSeries = null }) }
    var error by remember { mutableStateOf<String?>(null) }
    BackHandler { if (openSeries != null) openSeries = null else onClose() }
    LaunchedEffect(seriesMode) {
        cats = null; cat = null; movies = null; shows = null; error = null
        val c = withContext(Dispatchers.IO) { runCatching { XtreamVod.categories(seriesMode) } }
        cats = c.getOrNull().orEmpty()
        error = c.exceptionOrNull()?.message
        cat = cats?.firstOrNull()
    }
    LaunchedEffect(cat, seriesMode) {
        val c = cat ?: return@LaunchedEffect
        movies = null; shows = null
        // Fetched off the main thread, shown only if you're still on this category (a slow answer can't replace a newer one).
        if (seriesMode) { val r = withContext(Dispatchers.IO) { runCatching { XtreamVod.series(c.id) }.getOrDefault(emptyList()) }; shows = r }
        else { val r = withContext(Dispatchers.IO) { runCatching { XtreamVod.movies(c.id) }.getOrDefault(emptyList()) }; movies = r }
    }
    openSeries?.let { s -> XtreamSeriesPage(s) { openSeries = null }; return }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(horizontal = if (tv) 40.dp else 12.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(Playlists.active?.name ?: "Xtream", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            VodTab("Movies", !seriesMode) { seriesMode = false }
            VodTab("Series", seriesMode) { seriesMode = true }
            Spacer(Modifier.weight(1f))
            VodTab("✕", false, onClose)
        }
        Spacer(Modifier.height(10.dp))
        when {
            cats == null -> Text(Ui.tr("Loading…"), color = Color(0xFFAAAAAA))
            cats!!.isEmpty() -> Text(error ?: Ui.tr("Your provider has no {0} on this login.").replace("{0}", Ui.tr(if (seriesMode) "series" else "movies")), color = Color(0xFFAAAAAA))
            else -> Row(Modifier.fillMaxSize()) {
                // The provider's categories.
                LazyColumn(Modifier.width(if (tv) 300.dp else 140.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(cats!!.distinctBy { it.id }, key = { it.id }) { c ->
                        val on = c == cat
                        Text(c.name, maxLines = 2, overflow = TextOverflow.Ellipsis, color = if (on) Color.Black else Color.White,
                            fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.fillMaxWidth().focusRing(RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp))
                                .background(if (on) Color.White else Color.Transparent).clickable { cat = c }.padding(horizontal = 12.dp, vertical = 10.dp))
                    }
                }
                Spacer(Modifier.width(16.dp))
                val w = if (tv) 150.dp else 110.dp
                val list: List<Triple<String, String?, () -> Unit>>? =
                    if (seriesMode) shows?.map { s -> Triple<String, String?, () -> Unit>(s.name, s.cover, { openSeries = s }) }
                    else movies?.map { m -> Triple<String, String?, () -> Unit>(m.name, m.poster, { XtreamVod.url("movie", m.id, m.ext)?.let { u -> VideoActivity.play(ctx, u, m.name, trakt = TraktMedia(false, XtreamVod.cleanName(m.name), m.year.toIntOrNull() ?: 0, m.tmdb)) } }) }
                when {
                    list == null -> Text(Ui.tr("Loading…"), color = Color(0xFFAAAAAA))
                    list.isEmpty() -> Text(Ui.tr("Nothing in this category."), color = Color(0xFFAAAAAA))
                    else -> LazyVerticalGrid(GridCells.Adaptive(w), Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(list) { (name, pic, go) -> VodPoster(name, pic, go) }
                    }
                }
            }
        }
    }
}

@Composable
private fun VodTab(label: String, on: Boolean, onClick: () -> Unit) {
    Text(Ui.tr(label), color = if (on) Color.Black else Color.White, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).background(if (on) Color.White else Color(0x33FFFFFF))
            .clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 8.dp))
}

@Composable
private fun VodPoster(name: String, pic: String?, onClick: () -> Unit) {
    Column {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).focusRing(CardShape, 1f).clip(CardShape).background(Color(0xFF1E1F24)).clickable(onClick = onClick),
            contentAlignment = Alignment.Center) {
            Text(name, maxLines = 4, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(6.dp))
            if (pic != null) AsyncImage(model = pic, contentDescription = name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
    }
}

/** One series: picture, story, seasons and their episodes. */
@Composable
private fun XtreamSeriesPage(s: XtreamVod.Series, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val tv = rememberIsTv()
    var info by remember { mutableStateOf<XtreamVod.SeriesInfo?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var season by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(s.id) {
        info = withContext(Dispatchers.IO) { runCatching { XtreamVod.seriesInfo(s.id) }.getOrNull() }
        loaded = true
        season = info?.episodes?.map { it.season }?.filter { it > 0 }?.minOrNull() ?: info?.episodes?.firstOrNull()?.season
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        (info?.backdrop ?: s.cover)?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().height(if (tv) 360.dp else 220.dp)) }
        Box(Modifier.fillMaxWidth().height(if (tv) 360.dp else 220.dp).background(androidx.compose.ui.graphics.Brush.verticalGradient(
            listOf(Color(0x66000000), MaterialTheme.colorScheme.background))))
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = if (tv) 48.dp else 16.dp, end = 16.dp, top = if (tv) 150.dp else 120.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    VodTab("←", false, onClose)
                    Text(s.name, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = Color.White)
                }
            }
            item {
                Text(listOfNotNull(s.year.ifEmpty { null }, info?.genre, s.rating.takeIf { it > 0 }?.let { "★ " + String.format(java.util.Locale.US, "%.1f", it) })
                    .joinToString("   ·   "), color = Color(0xFFDDDDDD))
            }
            (info?.plot ?: s.plot)?.let { p -> item { Text(p, color = Color.White, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth(if (tv) 0.6f else 1f)) } }
            val eps = info?.episodes.orEmpty()
            if (!loaded) item { Text(Ui.tr("Loading…"), color = Color(0xFFAAAAAA)) }
            else if (eps.isEmpty()) item { Text(Ui.tr("No episodes from your provider for this one."), color = Color(0xFFAAAAAA)) }
            else {
                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(eps.map { it.season }.distinct().sorted()) { n ->
                            VodTab(if (n == 0) "Specials" else Ui.tr("Season {0}").replace("{0}", "$n"), n == season) { season = n }
                        }
                    }
                }
                items((eps.filter { it.season == season }).distinctBy { it.id }, key = { it.id }) { e ->
                    Row(Modifier.fillMaxWidth().focusRing(RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1A1B1F))
                        .clickable { XtreamVod.url("series", e.id, e.ext)?.let { u ->
                            fun tm(x: XtreamVod.Episode) = TraktMedia(true, XtreamVod.cleanName(s.name), s.year.toIntOrNull() ?: 0, s.tmdb, season = x.season, episode = x.number)
                            // The episodes after this one play next (specials left out), up to 40.
                            val order = eps.filter { it.season > 0 }.sortedWith(compareBy({ it.season }, { it.number }))
                            val after = order.dropWhile { it.id != e.id }.drop(1).take(40).mapNotNull { x ->
                                XtreamVod.url("series", x.id, x.ext)?.let { VideoActivity.Queued(it, "${s.name} S${x.season}E${x.number}", tm(x),
                                    "S${x.season} · E${x.number}  " + x.title.ifEmpty { "Episode ${x.number}" }, x.image ?: info?.backdrop ?: s.cover, x.plot) }
                            }
                            VideoActivity.play(ctx, u, "${s.name} S${e.season}E${e.number}", trakt = tm(e), next = after) } }
                        .padding(10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(if (tv) 200.dp else 130.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF26272B)),
                            contentAlignment = Alignment.Center) {
                            Text("▶", color = Color.White)
                            e.image?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                        }
                        Column(Modifier.weight(1f)) {
                            Text("E${e.number}  ·  " + e.title.ifEmpty { "Episode ${e.number}" }, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (e.minutes > 0) Text("${e.minutes} min", style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
                            e.plot?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color(0xFFCCCCCC), maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
            }
        }
    }
}
