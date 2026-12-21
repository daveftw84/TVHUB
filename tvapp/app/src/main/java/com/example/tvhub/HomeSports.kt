package com.example.tvhub

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The leagues shown in Home's "Sports on Now / Later Today" (league paths). */
private const val KEY = "home_sport_leagues"
private val DEFAULT = setOf("football/nfl", "football/college-football", "basketball/nba", "hockey/nhl", "baseball/mlb")

private fun followed(): Set<String> = if (Opt.bool(KEY + "_custom", false)) Opt.set(KEY) else DEFAULT

/**
 * Home: today's games from the same scores as the Sports tab (ESPN), for the leagues you follow.
 * "Sports on Now" (live) and "Sports Later Today"; tap a game to watch it on one of your channels.
 */
fun androidx.compose.foundation.lazy.LazyListScope.homeSportsRows(live: LiveViewModel, tv: Boolean, onWatch: (Channel) -> Unit, onSearch: (String) -> Unit) {
    item { HomeSports(live, tv, onWatch, onSearch) }
}

@Composable
private fun HomeSports(live: LiveViewModel, tv: Boolean, onWatch: (Channel) -> Unit, onSearch: (String) -> Unit) {
    val ctx = LocalContext.current
    var games by remember { mutableStateOf<List<Espn.Match>>(emptyList()) }
    var choose by remember { mutableStateOf(false) }
    var pick by remember { mutableStateOf<Pair<Espn.Match, List<Channel>>?>(null) }
    val leagues = followed()
    LaunchedEffect(leagues) {
        while (true) {
            AppVisible.await()
            val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
            val wanted = Espn.SPORTS.flatMap { it.leagues }.filter { it.path in leagues }
            games = withContext(Dispatchers.IO) {
                wanted.flatMap { l -> runCatching { Espn.scoreboard(l, day) }.getOrDefault(emptyList()) }
            }.sortedBy { it.start }
            // Every minute while a game is on or about to start; every 10 minutes otherwise (nothing on the cards changes).
            val t = System.currentTimeMillis()
            delay(if (games.any { it.live || (it.state == "pre" && it.start - t < 15 * 60_000L) }) 60_000L else 10 * 60_000L)
        }
    }
    // Your teams: pinned first from 30 minutes before the start until the end (any league, checked every 5 minutes).
    var mine by remember { mutableStateOf<List<Espn.Match>>(emptyList()) }
    LaunchedEffect(Unit) {
        val favs = AppPrefs(ctx).sportsFavorites.filter { it.isNotBlank() }
        if (favs.isEmpty()) return@LaunchedEffect
        while (true) {
            AppVisible.await()
            val t = System.currentTimeMillis()
            mine = withContext(Dispatchers.IO) { runCatching { Espn.todayCached() }.getOrDefault(emptyMap()) }.values.flatten().flatMap { it.second }
                .filter { m -> SportsCenter.isFavorite(m, favs) && (m.live || (m.state == "pre" && m.start - t in -60_000L..30 * 60_000L)) }
                .distinctBy { it.id }.sortedBy { it.start }
            delay(5 * 60_000L)
        }
    }
    val now = games.filter { it.live && mine.none { x -> x.id == it.id } }
    val later = games.filter { it.state == "pre" && it.start > System.currentTimeMillis() - 60_000 }

    fun watch(m: Espn.Match) {
        val chs = knownChannels(live, m)
        // Every channel carrying it is a feed of the game: ▲▼ switches feeds in the player.
        if (chs.isNotEmpty()) live.watchGame(m.title, chs, start = false)
        when {
            chs.size == 1 -> onWatch(chs.first())
            chs.size > 1 -> pick = m to chs
            else -> {
                Toast.makeText(ctx, Ui.tr("Not found on your channels" + (m.channels.firstOrNull()?.let { " ($it)" } ?: "")), Toast.LENGTH_SHORT).show()
                m.channels.firstOrNull()?.let(onSearch)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (mine.isNotEmpty()) {
            Text("⭐ " + Ui.tr("Your Team"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp))
            GameRow(mine, tv) { watch(it) }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Sports on Now", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            TextButton(onClick = { choose = true }, modifier = Modifier.focusRing(ButtonShape)) { Text("Choose sports") }
        }
        if (now.isEmpty()) Text("No games on right now.", color = Color(0xFF999999), modifier = Modifier.padding(horizontal = 20.dp))
        else GameRow(now, tv) { watch(it) }
        if (later.isNotEmpty()) {
            Text("Sports Later Today", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp))
            GameRow(later, tv) { watch(it) }
        }
    }

    if (choose) ChooseLeagues { choose = false }
    pick?.let { (m, chs) ->
        AlertDialog(onDismissRequest = { pick = null }, title = { Text(m.title) },
            text = {
                Column {
                    chs.forEach { ch ->
                        Text(live.nameOf(ch), modifier = Modifier.fillMaxWidth().focusRing().clickable { pick = null; onWatch(ch) }.padding(vertical = 10.dp))
                    }
                }
            },
            confirmButton = { TextButton(onClick = { pick = null }) { Text("Close") } })
    }
}

@Composable
private fun GameRow(list: List<Espn.Match>, tv: Boolean, onClick: (Espn.Match) -> Unit) {
    val fmt = remember { SimpleDateFormat("h:mm a", Locale.getDefault()) }
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(list.distinctBy { it.id }, key = { it.id }) { m ->
            Column(Modifier.width(if (tv) 260.dp else 230.dp).focusRing(RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF2B2B30)).clickable { onClick(m) }.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(m.league, style = MaterialTheme.typography.labelMedium, color = Color(0xFFAAAAAA), modifier = Modifier.weight(1f))
                    Text(if (m.live) "● ${m.status}" else fmt.format(Date(m.start)), style = MaterialTheme.typography.labelMedium,
                        color = if (m.live) Color(0xFFFF5A5A) else Color(0xFF7FA6FF), fontWeight = FontWeight.Bold)
                }
                listOfNotNull(m.away, m.home).forEach { t ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(model = t.logo, contentDescription = null, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (m.live && !SportsCenter.spoilerFree) Text(t.score.orEmpty(), fontWeight = FontWeight.Bold)
                    }
                }
                if (m.away == null && m.home == null) Text(m.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (m.channels.isNotEmpty()) Text(m.channels.joinToString(", "), style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF7FA6FF), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Which leagues Home shows, by sport. */
@Composable
private fun ChooseLeagues(onClose: () -> Unit) {
    var on by remember { mutableStateOf(followed()) }
    HubSheet(onDismissRequest = onClose) {
        Text("Sports to follow", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        LazyColumn(Modifier.heightIn(max = 560.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            Espn.SPORTS.forEach { s ->
                item { Text("${s.emoji}  ${s.name}", fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 12.dp)) }
                items(s.leagues.distinctBy { s.name + it.path + "|" + it.name }, key = { s.name + it.path + "|" + it.name }) { l ->   // FBS and FCS share a path
                    Row(Modifier.fillMaxWidth().focusRing().clickable {
                        on = if (l.path in on) on - l.path else on + l.path
                        Opt.set(KEY, on); Opt.set(KEY + "_custom", true)
                    }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = l.path in on, onCheckedChange = null)
                        Text(l.name)
                    }
                }
            }
        }
    }
}
