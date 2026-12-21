package com.example.tvhub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/** Anime from AniList (public GraphQL, no key): trending, this season, popular, top rated, search. */
object AniList {
    data class Anime(val id: Int, val title: String, val english: String?, val cover: String?, val banner: String?, val description: String,
                     val episodes: Int, val genres: List<String>, val score: Int, val year: Int, val format: String, val status: String, val next: String?)

    private const val Q = """query (${'$'}page:Int, ${'$'}sort:[MediaSort], ${'$'}search:String, ${'$'}season:MediaSeason, ${'$'}year:Int) {
  Page(page:${'$'}page, perPage:30) { media(type:ANIME, sort:${'$'}sort, search:${'$'}search, season:${'$'}season, seasonYear:${'$'}year, isAdult:false) {
    id title { romaji english } coverImage { large } bannerImage description(asHtml:false) episodes genres averageScore seasonYear format status
    nextAiringEpisode { episode airingAt } } } }"""

    /** Blocking. */
    fun list(sort: String, search: String? = null, thisSeason: Boolean = false): List<Anime> {
        val vars = JSONObject().put("page", 1).put("sort", JSONArray().put(sort))
        search?.let { vars.put("search", it) }
        if (thisSeason) {
            val c = java.util.Calendar.getInstance()
            vars.put("season", listOf("WINTER", "SPRING", "SUMMER", "FALL")[c.get(java.util.Calendar.MONTH) / 3]).put("year", c.get(java.util.Calendar.YEAR))
        }
        val body = JSONObject().put("query", Q).put("variables", vars).toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("https://graphql.anilist.co").post(body).header("Accept", "application/json").build()
        val text = MetaDb.cached("anilist:" + vars.toString(), 6 * 3_600_000L) {
            Net.client(20).newCall(req).execute().use { r -> if (!r.isSuccessful) throw Exception("AniList: HTTP ${r.code}"); r.body?.string().orEmpty() }
        }
        val arr = JSONObject(text).getJSONObject("data").getJSONObject("Page").getJSONArray("media")
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { m ->
            val t = m.getJSONObject("title")
            val next = m.optJSONObject("nextAiringEpisode")?.let { n ->
                "Episode ${n.optInt("episode")} " + java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(n.optLong("airingAt") * 1000))
            }
            Anime(m.getInt("id"), t.optString("english").takeIf { it.isNotBlank() && it != "null" } ?: t.optString("romaji"),
                t.optString("english").takeIf { it.isNotBlank() && it != "null" },
                m.optJSONObject("coverImage")?.optString("large"), m.optString("bannerImage").takeIf { it.isNotBlank() && it != "null" },
                m.optString("description").replace(Regex("<[^>]+>"), "").replace("null", ""),
                m.optInt("episodes"), m.optJSONArray("genres")?.let { g -> (0 until g.length()).map { g.getString(it) } }.orEmpty(),
                m.optInt("averageScore"), m.optInt("seasonYear"), m.optString("format"), m.optString("status"), next)
        }
    }
}

@Composable
fun AnimeScreen(plex: PlexViewModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf<AniList.Anime?>(null) }
    var query by remember { mutableStateOf("") }
    var searchFor by remember { mutableStateOf("") }
    val rows = if (searchFor.isNotEmpty()) listOf(Triple("Results", "SEARCH_MATCH", false))
        else listOf(Triple("Trending now", "TRENDING_DESC", false), Triple("This season", "POPULARITY_DESC", true),
            Triple("All-time popular", "POPULARITY_DESC", false), Triple("Top rated", "SCORE_DESC", false))

    open?.let { a ->
        BackHandler { open = null }
        LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                a.banner?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().height(160.dp).clip(CardShape)) }
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    AsyncImage(model = a.cover, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(120.dp, 180.dp).clip(CardShape))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { open = null }, modifier = Modifier.focusRing(ButtonShape)) { Text("←") }
                            Text(a.title, style = MaterialTheme.typography.titleLarge)
                        }
                        Text(listOfNotNull(a.format, a.year.takeIf { it > 0 }?.toString(), a.episodes.takeIf { it > 0 }?.let { "$it episodes" },
                            a.score.takeIf { it > 0 }?.let { "★ $it%" }).joinToString(" · "), color = Color(0xFFAAAAAA))
                        a.next?.let { Text("Next: $it", color = Color(0xFF81C784)) }
                        Text(a.genres.joinToString(" • "), style = MaterialTheme.typography.bodySmall)
                        Text(a.description, maxLines = 8, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onClose(); plex.openSearch(); plex.updateSearch(a.english ?: a.title) }, modifier = Modifier.focusRing(ButtonShape)) { Text("🔍 Find on Plex") }
                    StreamingApps.all.firstOrNull { it.name == "Crunchyroll" }?.let { cr ->
                        OutlinedButton(onClick = { ExternalPlayer.toastIf(ctx, StreamingApps.search(ctx, cr, a.title)) }, modifier = Modifier.focusRing(ButtonShape)) { Text("▶ Crunchyroll") }
                    }
                    OutlinedButton(onClick = { runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://anilist.co/anime/${a.id}")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } },
                        modifier = Modifier.focusRing(ButtonShape)) { Text("AniList page") }
                }
            }
        }
        return
    }
    BackHandler(onBack = onClose)
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("←") }
                Text("Anime", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(query, { query = it }, singleLine = true, label = { Text("Search AniList") }, modifier = Modifier.weight(1f))
                Button(onClick = { searchFor = query.trim() }, modifier = Modifier.focusRing(ButtonShape)) { Text("Search") }
            }
        }
        items(rows.distinctBy { it.first + searchFor }, key = { it.first + searchFor }) { (title, sort, season) ->
            var list by remember { mutableStateOf<List<AniList.Anime>?>(null) }
            LaunchedEffect(Unit) { list = withContext(Dispatchers.IO) { runCatching { AniList.list(sort, searchFor.ifEmpty { null }, season) }.getOrDefault(emptyList()) } }
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 4.dp))
                if (list == null) Text("Loading…", color = Color(0xFF999999))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(list.orEmpty().distinctBy { it.id }, key = { it.id }) { a ->
                        Column(Modifier.width(120.dp).focusRing(CardShape, 1.06f).clip(CardShape).clickable { open = a }) {
                            AsyncImage(model = a.cover, contentDescription = a.title, contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxWidth().aspectRatio(2f / 3f).background(Color(0xFF222222)))
                            Text(a.title, maxLines = 1, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(4.dp))
                        }
                    }
                }
            }
        }
    }
}
