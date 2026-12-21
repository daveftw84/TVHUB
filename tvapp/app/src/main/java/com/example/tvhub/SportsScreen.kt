package com.example.tvhub

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import android.app.Application
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

class SportsViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("tvhub", Context.MODE_PRIVATE)
    var sport by mutableStateOf(Espn.SPORTS.first { it.name == "American Football" })
        private set
    /** Days from today (-3 .. +3). */
    var dayOffset by mutableStateOf(0)
        private set
    var leagues by mutableStateOf<List<Pair<Espn.League, List<Espn.Match>>>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var hidden by mutableStateOf(prefs.getStringSet("hidden_leagues", emptySet())!!.toSet())
        private set
    /** Leagues opened (closed ones show only their name). */
    var open by mutableStateOf(setOf<String>())
        private set
    private val cache = HashMap<String, List<Pair<Espn.League, List<Espn.Match>>>>()
    /** Today across every sport: live counts on the pills and the Live now menu. */
    var overview by mutableStateOf<Map<Espn.Sport, List<Pair<Espn.League, List<Espn.Match>>>>>(emptyMap())
        private set
    /** The "Live now" menu (every sport's live games) instead of one sport. */
    var liveMode by mutableStateOf(false)
        private set
    /** Every sport's games on the chosen day, in one list. */
    var allMode by mutableStateOf(false)
        private set

    fun liveCount(s: Espn.Sport) = overview[s].orEmpty().sumOf { (_, m) -> m.count { it.live } }
    fun gameCount(s: Espn.Sport) = overview[s].orEmpty().sumOf { it.second.size }
    /** Sports with live games first, then ones with games today, then the rest. */
    val sportsOrder: List<Espn.Sport> get() = Espn.SPORTS.sortedWith(compareBy({ -liveCount(it) }, { if (gameCount(it) > 0) 0 else 1 }))
    val liveNow: List<Pair<Espn.League, List<Espn.Match>>> get() = overview.values.flatten().map { (l, m) -> l to m.filter { it.live } }.filter { it.second.isNotEmpty() }

    fun loadOverview() {
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Espn.today(dayKey(0)) }.getOrDefault(emptyMap()) }
            if (r.isNotEmpty()) overview = r
        }
    }
    fun pickLive() { liveMode = true; allMode = false; loadOverview() }
    fun pickAll() { liveMode = false; allMode = true; load() }

    fun dayKey(offset: Int = dayOffset): String {
        val c = Calendar.getInstance()
        c.add(Calendar.DAY_OF_YEAR, offset)
        return SimpleDateFormat("yyyyMMdd", Locale.US).format(c.time)
    }

    fun pickSport(s: Espn.Sport) { liveMode = false; allMode = false; sport = s; load() }
    fun pickDay(o: Int) { dayOffset = o; load() }
    fun toggle(league: String) { open = if (league in open) open - league else open + league }

    fun hide(league: String) {
        hidden = hidden + league
        prefs.edit().putStringSet("hidden_leagues", hidden).apply()
    }

    fun unhideAll() {
        hidden = emptySet()
        prefs.edit().putStringSet("hidden_leagues", hidden).apply()
    }

    fun load(force: Boolean = false) {
        val all = allMode
        val key = (if (all) "*" else sport.name) + dayKey()
        val today = dayOffset == 0
        if (!force && !today) cache[key]?.let { leagues = it; return }
        viewModelScope.launch {
            loading = true
            val s = sport
            val d = dayKey()
            val r = withContext(Dispatchers.IO) {
                if (all) Espn.today(d).let { m -> Espn.SPORTS.flatMap { sp -> m[sp].orEmpty() } } else Espn.sportDay(s, d)
            }
            if (all == allMode && (all || s == sport) && d == dayKey()) {
                leagues = r
                cache[key] = r
                // Leagues with games live or still to come start opened.
                if (open.isEmpty()) open = r.filter { (_, m) -> m.any { !it.ended } }.map { it.first.name }.take(2).toSet().ifEmpty { r.take(1).map { it.first.name }.toSet() }
            }
            loading = false
        }
    }
}

/** Your channels that show a game: by the networks ESPN lists, by channels named after the teams, and by the guide. */
private val STREAMING = setOf("peacock", "prime video", "amazon prime video", "max", "netflix", "apple tv", "youtube tv", "youtube",
    "fubotv", "sling tv", "dazn", "nfl+", "nba league pass", "mlb.tv", "nhl.tv", "espn app", "fox one", "victory+")

/** Lookups over your lineup, built once per channel list instead of once per game (big lineups have tens of thousands). */
private object LineupIndex {
    @Volatile private var src: List<Channel>? = null
    var lineup: List<Channel> = emptyList(); private set
    var byNorm: Map<String, List<Channel>> = emptyMap(); private set
    var byPrefix: Map<String, List<Channel>> = emptyMap(); private set
    /** Event channels ("NFL 04: Chiefs vs Bills") with the event part of their name. */
    var events: List<Pair<Channel, String>> = emptyList(); private set
    @Synchronized fun of(channels: List<Channel>): LineupIndex {
        if (src === channels) return this
        val l = channels.distinctBy { it.key }
        lineup = l
        byNorm = l.groupBy { normalizeChannelName(it.name) }
        byPrefix = l.filter { ':' in it.name }.groupBy { it.name.substringBefore(':').trim().lowercase() }
        events = l.mapNotNull { ch -> EventName.event(ch.name)?.let { ch to it } }
        src = channels
        return this
    }
}
private val placeholderRx = Regex("(?i)\\b(no (event|game)s?|offline|coming soon|standby|off air)\\b")
private val versusRx = Regex("(?i)\\s(@|vs\\.?|v)\\s")

fun knownChannels(live: LiveViewModel, m: Espn.Match): List<Channel> {
    val idx = LineupIndex.of(live.channels)
    val lineup = idx.lineup
    val out = LinkedHashSet<Channel>()
    for (net in m.channels) {
        // Streaming services (ESPN+, Disney+, Peacock...) aren't channels: "Disney+" was matching Disney Jr and Disney XD.
        if (net.endsWith("+") || net.lowercase() in STREAMING) continue
        val n = normalizeChannelName(net)
        if (n.length < 2) continue
        // The network's own channel ("US: ESPN2 HD")…
        idx.byNorm[n]?.forEach { out += it }
        // …and local affiliates named after it ("ABC: CA LOS ANGELES KABC"), your favorites and recent ones first.
        val local = idx.byPrefix[net.trim().lowercase()].orEmpty()
        val recent = live.recentChannels.mapTo(HashSet()) { it.key }
        local.sortedBy { ch -> if (ch.key in live.favorites) 0 else if (ch.key in recent) 1 else 2 }.forEach { out += it }
    }
    // Event channels from IPTV providers are often named after the game ("NFL 04: Chiefs vs Bills"). Both teams must be
    // there, so "Chiefs Postgame Show" never counts; placeholders ("No event") never do.
    val teams = listOfNotNull(m.away?.name, m.home?.name).map { it.substringAfterLast(' ') }.filter { it.length > 2 }
    if (teams.size == 2) lineup.filter { ch -> teams.all { ch.name.contains(it, true) } && !placeholderRx.containsMatchIn(ch.name) }.forEach { out += it }
    // Abbreviations ("NBA 04 | LAL @ BOS"): both, as whole words, on a channel named for the league or the game.
    val abbr = listOfNotNull(m.away?.short, m.home?.short).filter { it.length in 2..4 }
    if (abbr.size == 2 && abbr[0] != abbr[1]) {
        val league = m.league.uppercase().split(' ').first()
        val words = abbr.map { Regex("(?i)(^|[^A-Za-z])" + Regex.escape(it) + "([^A-Za-z]|$)") }
        lineup.filter { ch ->
            val n = ch.name
            abbr.all { n.contains(it, true) } && words.all { it.containsMatchIn(n) } && !placeholderRx.containsMatchIn(n) &&
                (n.contains(league, true) || ch.group.contains(league, true) || versusRx.containsMatchIn(n))
        }.forEach { out += it }
    }
    // Your event channels, matched to this game by their name (teams, or a team and the start time).
    idx.events.filter { (_, e) -> EventEpg.matchFor(e)?.second?.id == m.id }.forEach { out += it.first }
    // And the guide.
    if (teams.isNotEmpty()) {
        val (_, progs) = live.searchLive(teams.joinToString(" "))
        progs.filter { kotlin.math.abs(it.programme.start - m.start) < 3 * 3_600_000L }.forEach { out += it.channel }
    }
    return out.toList()
}

@Composable
fun SportsScreen(vm: SportsViewModel, live: LiveViewModel, onWatch: (Channel) -> Unit, onSearch: (String) -> Unit,
                 onCatchup: (Channel, Programme) -> Unit = { _, _ -> }, plex: PlexViewModel? = null,
                 onOpenPlex: (PlexItem) -> Unit = {}, onHighlights: (TubeVideo) -> Unit = {},
                 onOpenPlexLibrary: (PlexLibrary) -> Unit = {}) {
    LaunchedEffect(Unit) {
        if (vm.leagues.isEmpty()) vm.load()
        // Live scores: refresh every 45 seconds while something is live.
        while (true) {
            AppVisible.await()
            if (vm.overview.isEmpty() || vm.liveNow.isNotEmpty()) vm.loadOverview()
            kotlinx.coroutines.delay(45_000)
            if (vm.dayOffset == 0 && !vm.liveMode && vm.leagues.any { (_, m) -> m.any { it.live } }) vm.load(true)
        }
    }
    var sheet by remember { mutableStateOf<Espn.Match?>(null) }
    val timeFmt = remember { SimpleDateFormat("hh:mm a", Locale.getDefault()) }
    val favCtx = LocalContext.current
    SportMix.pending?.let { k -> SportMixScreen(k, live) { SportMix.pending = null }; return }
    var table by remember { mutableStateOf<Espn.League?>(null) }
    var pickTeams by remember { mutableStateOf(false) }
    // Read again when the team picker closes, so new favorites show straight away.
    val favs = remember(pickTeams) { AppPrefs(favCtx).sportsFavorites.filter { it.isNotBlank() } }
    // AI shelves of today's notable games (saved 6 hours); games come only from ESPN's list.
    val shelves by produceState(emptyList<Storylines.Shelf>(), vm.overview.size) {
        if (Ai.any && vm.overview.isNotEmpty()) value = withContext(Dispatchers.IO) {
            runCatching { Storylines.get(vm.overview.values.flatten().flatMap { it.second }) }.getOrDefault(emptyList())
        }
    }
    // From your Plex: sports films, documentaries and classic games for this sport (and your teams).
    val plexRow by produceState(emptyList<PlexItem>(), plex, vm.sport, vm.liveMode) {
        value = if (plex == null) emptyList() else runCatching { SportsCenter.plexPicks(plex, if (vm.liveMode) null else vm.sport.name, favs) }.getOrDefault(emptyList())
    }
    // TheSportsDB (with a key): your teams' next and last games, and live scores from sports ESPN doesn't cover.
    val followed by produceState(emptyList<SportsDb.Followed>(), favs) {
        if (SportsDb.on && favs.isNotEmpty()) value = withContext(Dispatchers.IO) { runCatching { SportsDb.followed(favs) }.getOrDefault(emptyList()) }
    }
    val worldLive by produceState(emptyList<SportsDb.Live>()) {
        while (SportsDb.on) {
            value = withContext(Dispatchers.IO) { runCatching { SportsDb.liveAll() }.getOrDefault(emptyList()) }
            kotlinx.coroutines.delay(60_000)
        }
    }
    val tvListings by produceState(0) {
        if (SportsDb.on) value = withContext(Dispatchers.IO) {
            runCatching { SportsDb.tvDay(SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date())).size }.getOrDefault(0)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Sports", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
            Spacer(Modifier.width(12.dp))
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            // Spoiler-free: scores hidden here, on Home and in alerts.
            PillChip(if (SportsCenter.spoilerFree) "🙈  Scores hidden" else "👁  Scores shown", SportsCenter.spoilerFree) {
                Opt.set(SportsCenter.SPOILER_FREE, !SportsCenter.spoilerFree)
            }
            Spacer(Modifier.width(8.dp))
            PillChip("⭐  " + Ui.tr("My teams"), false) { pickTeams = true }
            Spacer(Modifier.width(8.dp))
            Text("⟳", style = MaterialTheme.typography.titleLarge, modifier = Modifier.focusRing(CircleShape).clip(CircleShape)
                .clickable { vm.load(true) }.padding(8.dp))
            }
        }
        // Sports
        // Dynamic menu: Live now first, then sports with live games, then ones playing today.
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val liveTotal = vm.liveNow.sumOf { it.second.size }
            if (liveTotal > 0) item { PillChip("🔴  Live now ($liveTotal)", vm.liveMode) { vm.pickLive() } }
            item { PillChip("🏟  " + Ui.tr("All sports"), vm.allMode && !vm.liveMode) { vm.pickAll() } }
            items(vm.sportsOrder.distinctBy { it.name }, key = { it.name }) { s ->
                val n = vm.liveCount(s); val g = vm.gameCount(s)
                PillChip("${s.emoji}  ${s.name}" + (if (n > 0) "  ● $n" else if (g > 0 && vm.overview.isNotEmpty()) "  $g" else ""), !vm.liveMode && !vm.allMode && vm.sport == s) { vm.pickSport(s) }
            }
        }
        // Sport mixes: up to 4 games at once.
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(SportMix.kinds.distinctBy { it.id }, key = { it.id }) { k -> PillChip(k.label, false) { SportMix.pending = k } }
        }
        // Days
        val dayFmt = remember { SimpleDateFormat("EEE, d", Locale.getDefault()) }
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            items((-3..3).toList()) { o ->
                val c = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, o) }
                val sel = vm.dayOffset == o
                Column(horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.focusRing(RoundedCornerShape(6.dp)).clickable { vm.pickDay(o) }.padding(4.dp)) {
                    Text(dayFmt.format(c.time), color = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal)
                    Box(Modifier.padding(top = 4.dp).width(48.dp).height(3.dp).background(if (sel) MaterialTheme.colorScheme.primary else Color.Transparent))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.surfaceVariant))
        val shown = (if (vm.liveMode) vm.liveNow else vm.leagues).filter { it.first.name !in vm.hidden }
        val fightTop by produceState<FightNight.Card?>(null, live.channels, live.guideUpdatedAt, System.currentTimeMillis() / 300_000L) {
            value = withContext(Dispatchers.Default) {
                runCatching { FightNight.cards(live).firstOrNull { it.live() || (!it.ended() && (it.start ?: Long.MAX_VALUE) - System.currentTimeMillis() < 3 * 3_600_000L) } }.getOrNull()
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Live & Marquee: today's live games, your teams first, then close ones.
            if (vm.dayOffset == 0) {
                val todayGames = vm.overview.values.flatten().flatMap { it.second }
                // The top spot: a championship tentpole today, else a live fight night when none of your teams is playing.
                val tent = Tentpole.today(todayGames)
                if (tent != null) item(key = "tentpole") { TentpoleHero(tent, live, onWatch) }
                else if (todayGames.none { it.live && SportsCenter.isFavorite(it, favs) }) {
                    val fight = fightTop
                    if (fight != null) item(key = "fighthero") { FightHero(fight, onWatch, onHighlights) }
                }
            }
            if (vm.dayOffset == 0) {
                val marquee = SportsCenter.marquee(vm.overview.values.flatten().flatMap { it.second }, favs).take(10)
                if (marquee.isNotEmpty()) item(key = "marquee") {
                    MarqueeRow(marquee) { m ->
                        var f by remember { mutableStateOf(false) }
                        Box(Modifier.onFocusChanged { f = it.hasFocus }.focusRing(RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).clickable { sheet = m }) {
                            MatchHero(m, null, f)
                            // How exciting it is right now (close score, late, big moment, your team).
                            val hot = SportsCenter.excitement(m, favs)
                            if (hot >= 50) Text(if (hot >= 75) "🔥 " + Ui.tr("Don't miss") else "🔥 $hot", color = Color.White, fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelMedium, modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                                    .clip(RoundedCornerShape(6.dp)).background(Color(0xFFD84315)).padding(horizontal = 8.dp, vertical = 2.dp))
                            val why = SportsCenter.clutch(m) ?: if (SportsCenter.isFavorite(m, favs)) "★ " + Ui.tr("Your team") else null
                            why?.let { Text(it, color = Color.Black, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp).clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFFFFD54F)).padding(horizontal = 8.dp, vertical = 2.dp)) }
                        }
                    }
                }
            }
            // Shows TheSportsDB is connected (or why not), so it's clear what the key adds.
            if (vm.dayOffset == 0) SportsDb.statusLine(worldLive.size, tvListings)?.let { line ->
                item(key = "sdbstatus") {
                    Text(line, style = MaterialTheme.typography.labelMedium, color = if (SportsDb.lastError != null && SportsDb.okCalls == 0) MaterialTheme.colorScheme.error else Color(0xFF81C784),
                        modifier = Modifier.padding(start = 8.dp))
                }
            }
            if (vm.dayOffset == 0 && followed.isNotEmpty()) item(key = "yourteams") { YourTeamsRow(followed) { onSearch(it) } }
            if (vm.dayOffset == 0) shelves.forEach { sh ->
                item(key = "shelf:" + sh.title) {
                    Column {
                        Text("✨ " + sh.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
                            items(sh.games.distinctBy { sh.title + it.id }, key = { sh.title + it.id }) { m ->
                                var f by remember { mutableStateOf(false) }
                                Box(Modifier.width(320.dp).onFocusChanged { f = it.hasFocus }.focusRing(RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).clickable { sheet = m }) { MatchHero(m, null, f) }
                            }
                        }
                    }
                }
            }
            // Event, PPV and fight rows belong to All sports (and Fighting), not to American Football etc.
            val showEvents = vm.dayOffset == 0 && !vm.liveMode && (vm.allMode || vm.sport.name == "Fighting")
            if (showEvents && vm.allMode) item(key = "liveevents") { LiveEventsRow(live, onWatch) }
            if (showEvents) item(key = "combat") { CombatRow(live, onWatch) }
            if (vm.dayOffset == 0) {
                // Live games ESPN's scoreboard doesn't already show.
                val espnTeams = vm.overview.values.flatten().flatMap { it.second }.filter { it.live }
                    .flatMap { listOfNotNull(it.home?.name, it.away?.name) }.map { it.lowercase() }.toSet()
                val extra = worldLive.filter { it.home.lowercase() !in espnTeams && it.away.lowercase() !in espnTeams }.take(30)
                if (extra.isNotEmpty()) item(key = "worldlive") { WorldLiveRow(extra) { onSearch(it) } }
            }
            if (plexRow.isNotEmpty() && plex != null) item(key = "plex") {
                Column {
                    Text(Ui.tr("From your Plex"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
                        items(plexRow.distinctBy { it.ratingKey ?: it.title }, key = { it.ratingKey ?: it.title }) { i ->
                            Column(Modifier.width(110.dp).focusRing(RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).clickable { onOpenPlex(i) }) {
                                AsyncImage(model = plex.poster(i), contentDescription = i.title, contentScale = ContentScale.Crop,
                                    modifier = Modifier.width(110.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(Color(0x22000000)))
                                Text(i.title, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
            }
            // Your Plex sports libraries (UFC, wrestling, old games): newest first, and a tile to browse each one.
            val sportLibs = plex?.libraries.orEmpty().filter { plex?.isSportsLibrary(it) == true }
            if (sportLibs.isNotEmpty() && plex != null) item(key = "plexlibs") {
                LaunchedEffect(Unit) { if (plex.recentByLibrary.isEmpty()) plex.loadRecentByLibrary() }
                val recent = plex.recentByLibrary.filter { r -> sportLibs.any { it.id == r.first.id } }.flatMap { it.second }.take(30)
                Column {
                    Text(Ui.tr("Sports on your Plex"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
                        items(sportLibs.distinctBy { "lib:" + it.id }, key = { "lib:" + it.id }) { lib ->
                            Box(Modifier.width(150.dp).height(84.dp).focusRing(RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp))
                                .background(Color(0xFF1E2A3A)).clickable { onOpenPlexLibrary(lib) }.padding(10.dp)) {
                                Text(lib.title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.TopStart))
                                Text(Ui.tr("Browse all ›"), color = Color(0xFFB0BEC5), style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.BottomStart))
                            }
                        }
                        items(recent.distinctBy { "rec:" + (it.ratingKey ?: it.title) }, key = { "rec:" + (it.ratingKey ?: it.title) }) { i ->
                            Column(Modifier.width(150.dp).focusRing(RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).clickable { onOpenPlex(i) }) {
                                AsyncImage(model = plex.landscape(i) ?: plex.poster(i), contentDescription = i.displayTitle, contentScale = ContentScale.Crop,
                                    modifier = Modifier.width(150.dp).height(84.dp).clip(RoundedCornerShape(10.dp)).background(Color(0x22000000)))
                                Text(i.displayTitle, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
            }
            if (vm.loading && shown.isEmpty()) item { Text("Loading…", modifier = Modifier.padding(12.dp)) }
            if (!vm.loading && shown.isEmpty()) item { Text(if (vm.allMode) Ui.tr("No games on this day.") else "No ${vm.sport.name.lowercase()} on this day.", modifier = Modifier.padding(12.dp)) }
            shown.forEach { (league, matches) ->
                item(key = league.name) {
                    val isOpen = vm.liveMode || league.name in vm.open
                    Column(Modifier.clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))) {
                        Row(Modifier.fillMaxWidth().focusRing(RoundedCornerShape(24.dp)).clickable { vm.toggle(league.name) }
                            .padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(league.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = 72.dp))
                            if (matches.any { it.live }) Text("● LIVE  ", color = Color(0xFFE53935), style = MaterialTheme.typography.labelMedium)
                            if (league.path.substringBefore('/') in setOf("soccer", "football", "basketball", "baseball", "hockey"))
                                Text("📊 " + Ui.tr("Standings"), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(end = 10.dp)
                                    .focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).clickable { table = league }.padding(horizontal = 8.dp, vertical = 4.dp))
                            Text(if (isOpen) "▲" else "▼")
                        }
                        if (isOpen) matches.forEachIndexed { i, m ->
                            if (i > 0) Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(MaterialTheme.colorScheme.outlineVariant))
                            MatchRow(m, timeFmt) { sheet = m }
                        }
                    }
                }
            }
            if (vm.hidden.isNotEmpty()) item {
                Text("Show ${vm.hidden.size} hidden league(s)", color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.focusRing().clickable { vm.unhideAll() }.padding(12.dp))
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
    sheet?.let { m -> MatchSheet(m, vm, live, onWatch, onSearch, onCatchup, onHighlights) { sheet = null } }
    table?.let { l -> StandingsDialog(l) { table = null } }
    if (pickTeams) TeamPickerSheet(live) { pickTeams = false }
}

@Composable
fun PillChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Text(
        label, maxLines = 1,
        color = if (selected) Color(0xFF0A0A0A) else MaterialTheme.colorScheme.onSurface,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        modifier = Modifier.focusRing(shape).clip(shape)
            .background(if (selected) Color.White else Color.Transparent)
            .border(1.dp, if (selected) Color.White else MaterialTheme.colorScheme.outline, shape)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

@Composable
private fun MatchRow(m: Espn.Match, timeFmt: SimpleDateFormat, onClick: () -> Unit) {
    var odds by remember(m.id) { mutableStateOf<Kalshi.Odds?>(null) }
    if (Kalshi.on && !m.ended) LaunchedEffect(m.id, m.status) { odds = withContext(Dispatchers.IO) { Kalshi.odds(m) } }
    Row(Modifier.fillMaxWidth().focusRing().clickable(onClick = onClick).background(teamBrush(m, 0.18f)).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Column(Modifier.width(86.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(timeFmt.format(java.util.Date(m.start)), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when {
                m.ended -> Badge("Ended", Color(0xFF7A1F1F))
                m.live -> Badge(m.status.ifEmpty { "Live" }, Color(0xFFC62828))
            }
        }
        Column(Modifier.weight(1f)) {
            if (m.away != null && m.home != null) {
                TeamLine(m.away, (m.ended || m.live) && !SportsCenter.spoilerFree)
                TeamLine(m.home, (m.ended || m.live) && !SportsCenter.spoilerFree)
            } else {
                Text(m.title, style = MaterialTheme.typography.bodyLarge)
                if (m.status.isNotEmpty() && !m.ended) Text(m.status, style = MaterialTheme.typography.bodySmall)
            }
            odds?.let { Text("Kalshi: " + it.label(), color = Color(0xFF00C389), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp)) }
            if (m.channels.isNotEmpty()) {
                Text(m.channels.joinToString(", "), color = Color(0xFF5B8DEF), style = MaterialTheme.typography.labelSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

/** The two teams' colours as a faint band (event artwork). */
private fun teamColor(hex: String?): Color? = hex?.takeIf { it.length == 6 }?.toLongOrNull(16)?.let { Color(0xFF000000 or it) }
private fun teamBrush(m: Espn.Match, alpha: Float): androidx.compose.ui.graphics.Brush {
    val a = teamColor(m.away?.color)?.copy(alpha = alpha) ?: Color.Transparent
    val h = teamColor(m.home?.color)?.copy(alpha = alpha) ?: Color.Transparent
    return androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(a, Color.Transparent, h))
}

/** Big matchup art: both logos on their team colours, score or start time, venue. */
@Composable
internal fun MatchHero(m: Espn.Match, odds: Kalshi.Odds?, focused: Boolean = false) {
    val fmt = remember { SimpleDateFormat("EEE h:mm a", Locale.getDefault()) }
    // 1. the home stadium's photo; 2. a diagonal tint in both team colours; 3. a dark scrim so logos and score stay crisp.
    // Without a photo: the team-colour gradient alone, as before.
    val stadium by produceState<String?>(null, m.home?.name) { value = withContext(Dispatchers.IO) { runCatching { StadiumArt.get(m) }.getOrNull() } }
    Box(Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(16.dp)).background(teamBrush(m, 0.85f).let { b ->
        if (m.away?.color == null) androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color(0xFF263238), Color(0xFF37474F))) else b })) {
        stadium?.let { url ->
            KenBurns(focused) { AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            val a = teamColor(m.away?.color) ?: Color(0xFF263238); val h = teamColor(m.home?.color) ?: Color(0xFF37474F)
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(a.copy(alpha = 0.42f), h.copy(alpha = 0.42f)))))
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Black.copy(alpha = 0.58f)))))
        }
        Box(Modifier.fillMaxSize().background(Color(0x55000000).copy(alpha = if (stadium != null) 0.15f else 0.33f)))
        Row(Modifier.fillMaxSize().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                AsyncImage(model = m.away?.logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.size(80.dp))
                Text(m.away?.nick?.ifEmpty { null } ?: m.away?.name ?: "", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if ((m.live || m.ended) && SportsCenter.spoilerFree) Text("🙈", style = MaterialTheme.typography.headlineMedium)
                else if (m.live || m.ended) Text("${m.away?.score ?: ""}  –  ${m.home?.score ?: ""}", color = Color.White, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black)
                else Text(fmt.format(java.util.Date(m.start)), color = Color.White, style = MaterialTheme.typography.titleMedium)
                Text(if (m.live) "● " + m.status else m.status, color = if (m.live) Color(0xFFFF8A80) else Color(0xFFDDDDDD), style = MaterialTheme.typography.labelMedium)
                odds?.let { Text(it.label(), color = Color(0xFF69F0AE), style = MaterialTheme.typography.labelMedium) }
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                AsyncImage(model = m.home?.logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.size(80.dp))
                Text(m.home?.nick?.ifEmpty { null } ?: m.home?.name ?: "", color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
        // Live: the latest play and the situation instead of the venue, and the win chances as a bar (not when scores are hidden).
        val ticker = if (m.live && !SportsCenter.spoilerFree) listOf(m.situation, m.lastPlay).filter { it.isNotEmpty() }.joinToString("  ·  ") else ""
        val line = ticker.ifEmpty { m.note }
        if (line.isNotEmpty()) Text(line, color = if (ticker.isNotEmpty()) Color.White else Color(0xFFCCCCCC), style = MaterialTheme.typography.labelSmall, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp, start = 12.dp, end = 12.dp))
        if (m.live && m.homeWin in 0.0..1.0 && !SportsCenter.spoilerFree) Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(4.dp)) {
            val away = (1.0 - m.homeWin).toFloat().coerceIn(0.02f, 0.98f)
            Box(Modifier.weight(away).fillMaxHeight().background(teamColor(m.away?.color) ?: Color(0xFF90CAF9)))
            Box(Modifier.weight(1f - away).fillMaxHeight().background(teamColor(m.home?.color) ?: Color(0xFFFFCC80)))
        }
    }
}

@Composable
private fun Badge(text: String, color: Color) {
    Text(text, color = Color.White, style = MaterialTheme.typography.labelSmall,
        modifier = Modifier.padding(top = 2.dp).clip(RoundedCornerShape(4.dp)).background(color).padding(horizontal = 4.dp))
}

@Composable
private fun TeamLine(t: Espn.Team, showScore: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
        if (t.logo != null) {
            AsyncImage(model = t.logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(t.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (showScore && t.score != null) Text(t.score, style = MaterialTheme.typography.bodyLarge)
    }
}

/** What you can do with a game: watch it on your channels, search for it, get a reminder, hide its league. */
@Composable
private fun MatchSheet(m: Espn.Match, vm: SportsViewModel, live: LiveViewModel, onWatch: (Channel) -> Unit,
                       onSearch: (String) -> Unit, onCatchup: (Channel, Programme) -> Unit, onHighlights: (TubeVideo) -> Unit, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var picks by remember { mutableStateOf<List<SportsAi.Pick>?>(null) }
    var odds by remember { mutableStateOf<Kalshi.Odds?>(null) }
    var centre by remember { mutableStateOf<SportsDb.Centre?>(null) }
    LaunchedEffect(m.id) {
        if (Kalshi.on) launch { odds = withContext(Dispatchers.IO) { Kalshi.odds(m) } }
        if (SportsDb.on) launch { centre = withContext(Dispatchers.IO) { runCatching { SportsDb.centre(m) }.getOrNull() } }
        picks = withContext(Dispatchers.IO) { runCatching { SportsAi.channels(live, m) }.getOrDefault(emptyList()) }
    }
    var reminder by remember { mutableStateOf(Reminders.isSet(ctx, m.id)) }
    val notifyPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    HubSheet(onDismissRequest = onClose) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 16.dp), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                if (m.away != null && m.home != null) Box(Modifier.padding(vertical = 8.dp)) { MatchHero(m, odds) }
                else Text(m.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            // The line and the game's leaders (leaders are stats, so not when scores are hidden).
            val showLeaders = (m.live || m.ended) && !SportsCenter.spoilerFree && m.leaders.isNotEmpty()
            if (m.odds.isNotEmpty() || showLeaders) item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                    if (m.odds.isNotEmpty()) Text(Ui.tr("Line: {0}").replace("{0}", m.odds), style = MaterialTheme.typography.labelLarge, color = Color(0xFF69F0AE))
                    if (showLeaders) {
                        Text(Ui.tr("Leaders"), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                        m.leaders.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            // MLB / NHL: the leagues' own live stats (count, runners, shots, power play), not when scores are hidden.
            if (m.live && !SportsCenter.spoilerFree && (m.path.startsWith("baseball/mlb") || m.path.startsWith("hockey/nhl"))) item {
                val stats by produceState(emptyList<String>(), m.id) {
                    while (true) { value = withContext(Dispatchers.IO) { LeagueStats.lines(m) }; kotlinx.coroutines.delay(30_000) }
                }
                if (stats.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Text(Ui.tr("Live stats"), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    stats.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
            // "Catch me up": three bullets on how the game got here (AI, from ESPN's plays). Hidden with spoilers off.
            if ((m.live || m.ended) && !SportsCenter.spoilerFree && Ai.any) item {
                var catchUp by remember(m.id) { mutableStateOf<String?>(null) }
                SheetGroup {
                    SheetItem("📝", Ui.tr("Catch me up on this game")) {
                        catchUp = Ui.tr("Reading the plays…")
                        scope.launch { catchUp = withContext(Dispatchers.IO) { runCatching { GameCatchUp.make(m) }.getOrElse { it.message ?: "" } } }
                    }
                    catchUp?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 10.dp)) }
                }
            }
            centre?.let { c -> item { MatchCentre(c) } }
            item {
                SheetGroup {
                    Text(if (Ai.any) "Your channels showing it (picked by AI)" else "Your channels showing it",
                        style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(start = 16.dp, top = 8.dp))
                    when (val list = picks) {
                        null -> Text("Finding the right channels…", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 56.dp, bottom = 8.dp))
                        else -> {
                            if (list.isEmpty()) Text("None of your channels match. Try searching.", style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(start = 56.dp, bottom = 8.dp))
                            // Every channel carrying the game is a feed of it: in the player ▲▼ switch feeds, and a feed that
                            // fails moves on to the next one.
                            val feeds = SportsCenter.rankFeeds(list.map { it.channel })
                            fun watch(ch: Channel) { live.watchGame(m.title, feeds, ch, start = false); onClose(); onWatch(ch) }
                            if (feeds.size > 1 && !m.ended) SheetItem("▶", Ui.tr("Watch live ({0} feeds)").replace("{0}", "${feeds.size}")) { watch(feeds.first()) }
                            list.sortedBy { p -> feeds.indexOfFirst { it.key == p.channel.key } }.forEach { p ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.weight(1f)) { SheetItem("▶", p.channel.name + if (p.why.isNotEmpty()) "  ·  " + p.why else "") { watch(p.channel) } }
                                    Box(Modifier.padding(end = 12.dp)) { FeedTags(p.channel.name, p.channel.url) }
                                }
                            }
                            // Started or over: from kickoff, from your provider's archive (channels with catch-up).
                            if (m.state != "pre") list.map { it.channel }.filter { it.archiveDays > 0 }.take(3).forEach { ch ->
                                SheetItem("↺", Ui.tr("From kickoff on {0}").replace("{0}", live.nameOf(ch))) {
                                    val now = System.currentTimeMillis()
                                    val end = if (m.ended) minOf(now, m.start + 4 * 3_600_000L) else now
                                    onClose()
                                    // Starts at the scheduled start, past the pregame show; ⏩ in the player skips halftime.
                                    onCatchup(ch, Programme(ch.tvgId ?: "", m.title, m.note, m.start, end, categories = listOf("Sports")))
                                }
                            }
                        }
                    }
                    // Over: the highlights on YouTube.
                    if (m.ended && m.away != null && m.home != null) SheetItem("🎬", Ui.tr("Watch highlights")) {
                        scope.launch {
                            // The official clip TheSportsDB lists first, then a YouTube search.
                            val official = centre?.video?.takeIf { it.startsWith("http") }?.let {
                                TubeVideo(it, m.title + " · " + Ui.tr("Highlights"), "TheSportsDB", null, centre?.event?.thumb, 0, 0, null, false, false)
                            }
                            val v = official ?: withContext(Dispatchers.IO) { runCatching { SportsCenter.highlights(m) }.getOrNull() }
                            if (v != null) { onClose(); onHighlights(v) } else Toast.makeText(ctx, Ui.tr("No highlights found yet."), Toast.LENGTH_SHORT).show()
                        }
                    }
                    if (m.live) {
                        var lbl by remember { mutableStateOf(SportsCenter.switchLabel()) }
                        SheetItem("🔁", lbl) { SportsCenter.cycleSwitchMode(); lbl = SportsCenter.switchLabel() }
                    }
                    m.away?.let { SheetItem("🔍", "Search \"${it.name}\"") { onClose(); onSearch(it.name) } }
                    m.home?.let { SheetItem("🔍", "Search \"${it.name}\"") { onClose(); onSearch(it.name) } }
                    SheetItem("🔍", "Search \"${m.title}\"") { onClose(); onSearch(m.title) }
                    if (m.channels.isNotEmpty()) SheetItem("🔍", "Search all known channels") { onClose(); onSearch(m.channels.joinToString(" | ")) }
                    if (!m.ended) SheetItem("🔔", if (reminder) "Remove reminder" else "Set reminder") {
                        if (reminder) { Reminders.cancel(ctx, m.id); reminder = false }
                        else {
                            if (android.os.Build.VERSION.SDK_INT >= 33) notifyPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                            Reminders.set(ctx, m.id, m.title, "Starting now" + (m.channels.firstOrNull()?.let { " on $it" } ?: ""), m.start)
                            reminder = true
                            Toast.makeText(ctx, Ui.tr("You'll be reminded when it starts."), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            item {
                Text(m.league, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                SheetGroup { SheetItem("🚫", "Hide league") { vm.hide(m.league); onClose() } }
            }
        }
    }
}

@Composable
private fun SdbRowTitle(t: String) =
    Text(t, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))

@Composable
private fun TeamLogo(url: String?) = AsyncImage(model = url, contentDescription = null, modifier = Modifier.size(28.dp))

/** Your teams: next game (or last result) with badges. Picking one searches your channels for it. */
@Composable
private fun YourTeamsRow(teams: List<SportsDb.Followed>, onPick: (String) -> Unit) {
    val fmt = remember { SimpleDateFormat("EEE d MMM · h:mm a", Locale.getDefault()) }
    Column {
        SdbRowTitle("★ " + Ui.tr("Your teams") + "  ·  " + Ui.tr("from TheSportsDB"))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
            items(teams.distinctBy { "ft:" + it.team.id }, key = { "ft:" + it.team.id }) { f ->
                Column(Modifier.width(240.dp).focusRing(RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).clickable { onPick(f.next?.title ?: f.team.name) }.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TeamLogo(f.team.badge)
                        Text(f.team.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                    }
                    f.next?.let { n ->
                        Text(Ui.tr("Next") + ": " + n.title, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                        if (n.start > 0) Text(fmt.format(java.util.Date(n.start)), style = MaterialTheme.typography.labelSmall, color = Color(0xFF90CAF9))
                    }
                    f.last?.let { l ->
                        val score = if (SportsCenter.spoilerFree) "🙈" else "${l.home} ${l.homeScore}–${l.awayScore} ${l.away}"
                        Text(Ui.tr("Last") + ": " + score, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                    }
                }
            }
        }
    }
}

/** Live around the world: TheSportsDB live scores for leagues ESPN doesn't carry. */
@Composable
private fun WorldLiveRow(games: List<SportsDb.Live>, onPick: (String) -> Unit) {
    Column {
        SdbRowTitle("🌍 " + Ui.tr("Live around the world") + "  ·  " + Ui.tr("from TheSportsDB"))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
            items(games.distinctBy { "wl:" + it.eventId + it.home }, key = { "wl:" + it.eventId + it.home }) { g ->
                Column(Modifier.width(220.dp).focusRing(RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant).clickable { onPick(g.home + " " + g.away) }.padding(10.dp)) {
                    Text(listOf(g.sport, g.league).filter { it.isNotEmpty() }.joinToString(" · "), style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFE57373), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    listOf(Triple(g.home, g.homeBadge, g.homeScore), Triple(g.away, g.awayBadge, g.awayScore)).forEach { (n, b, sc) ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                            TeamLogo(b)
                            Text(n, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(start = 6.dp))
                            Text(if (SportsCenter.spoilerFree) "" else sc, fontWeight = FontWeight.Bold)
                        }
                    }
                    Text(listOf(g.progress, g.status).filter { it.isNotEmpty() }.joinToString(" · "), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

/** TheSportsDB match centre: key moments, stats bars and lineups. Scores and stats stay hidden with 🙈 on. */
@Composable
private fun MatchCentre(c: SportsDb.Centre) {
    val hide = SportsCenter.spoilerFree
    if (c.timeline.isEmpty() && c.stats.isEmpty() && c.lineup.isEmpty() && c.event.description.isEmpty()) return
    var tab by remember { mutableStateOf(if (!hide && c.timeline.isNotEmpty()) 0 else if (!hide && c.stats.isNotEmpty()) 1 else 2) }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(Ui.tr("Match centre") + "  ·  TheSportsDB", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(start = 4.dp, bottom = 6.dp)) {
            if (!hide && c.timeline.isNotEmpty()) PillChip(Ui.tr("Key moments"), tab == 0) { tab = 0 }
            if (!hide && c.stats.isNotEmpty()) PillChip(Ui.tr("Stats"), tab == 1) { tab = 1 }
            if (c.lineup.isNotEmpty()) PillChip(Ui.tr("Lineups"), tab == 2) { tab = 2 }
            if (c.event.description.isNotEmpty()) PillChip(Ui.tr("Preview"), tab == 3) { tab = 3 }
        }
        SheetGroup {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                when (tab) {
                    0 -> c.timeline.takeLast(25).reversed().forEach { t ->
                        val icon = when {
                            t.kind.contains("goal", true) -> "⚽"
                            t.detail.contains("red", true) -> "🟥"
                            t.kind.contains("card", true) -> "🟨"
                            t.kind.contains("subst", true) -> "🔁"
                            else -> "•"
                        }
                        val who = listOf(t.player, t.assist.takeIf { it.isNotEmpty() }?.let { "(${it})" }).filterNotNull().filter { it.isNotEmpty() }.joinToString(" ")
                        Text("${t.minute}'  $icon  $who" + (if (t.detail.isNotEmpty() && !t.kind.contains("subst", true)) "  ·  ${t.detail}" else ""),
                            style = MaterialTheme.typography.bodySmall, textAlign = if (t.home) androidx.compose.ui.text.style.TextAlign.Start else androidx.compose.ui.text.style.TextAlign.End,
                            modifier = Modifier.fillMaxWidth())
                    }
                    1 -> c.stats.forEach { st ->
                        val h = st.home.filter { it.isDigit() || it == '.' }.toFloatOrNull() ?: 0f
                        val a = st.away.filter { it.isDigit() || it == '.' }.toFloatOrNull() ?: 0f
                        val share = if (h + a > 0f) h / (h + a) else 0.5f
                        Column {
                            Row(Modifier.fillMaxWidth()) {
                                Text(st.home, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                Text(st.name, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                                Text(st.away, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }
                            Row(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp))) {
                                Box(Modifier.weight(share.coerceIn(0.02f, 0.98f)).fillMaxHeight().background(Color(0xFF42A5F5)))
                                Box(Modifier.weight((1f - share).coerceIn(0.02f, 0.98f)).fillMaxHeight().background(Color(0xFFEF5350)))
                            }
                        }
                    }
                    2 -> Row(Modifier.fillMaxWidth()) {
                        listOf(true, false).forEach { home ->
                            Column(Modifier.weight(1f)) {
                                Text(if (home) c.event.home else c.event.away, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                                c.lineup.filter { it.home == home }.sortedBy { it.sub }.forEach { p ->
                                    Text((if (p.number.isNotEmpty()) p.number + "  " else "") + p.name + (if (p.position.isNotEmpty()) "  · " + p.position else "") + (if (p.sub) "  (" + Ui.tr("bench") + ")" else ""),
                                        style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                    else -> Text(c.event.description.take(900), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
fun SheetGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
        .padding(vertical = 4.dp), content = content)
}

@Composable
fun SheetItem(icon: String, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().focusRing().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(icon, modifier = Modifier.width(40.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}

/** A league's table, each group (division, conference) on its own. */
@Composable
private fun StandingsDialog(league: Espn.League, onClose: () -> Unit) {
    val tables by produceState<List<Espn.Table>?>(null, league) {
        value = withContext(Dispatchers.IO) { runCatching { Espn.standings(league) }.getOrDefault(emptyList()) }
    }
    androidx.compose.material3.AlertDialog(onDismissRequest = onClose, title = { Text(league.name + " · " + Ui.tr("Standings")) },
        text = {
            LazyColumn(Modifier.heightIn(max = 520.dp)) {
                when (val t = tables) {
                    null -> item { Text(Ui.tr("Loading…")) }
                    else -> {
                        if (t.isEmpty()) item { Text(Ui.tr("No standings for this league right now.")) }
                        t.forEach { g ->
                            item {
                                Row(Modifier.padding(top = 12.dp, bottom = 4.dp)) {
                                    Text(g.name, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    g.headers.forEach { h -> Text(h, style = MaterialTheme.typography.labelSmall, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(42.dp)) }
                                }
                            }
                            items(g.rows.size) { i ->
                                val (team, vals) = g.rows[i]
                                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("${i + 1}", style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(22.dp))
                                    if (team.logo != null) AsyncImage(model = team.logo, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Text(team.nick.ifEmpty { team.name }, modifier = Modifier.weight(1f).padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall)
                                    vals.forEach { v -> Text(v, style = MaterialTheme.typography.bodySmall, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(42.dp)) }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text(Ui.tr("Close")) } })
}

/**
 * Every pop-up sheet in the app: opens all the way (never half-height, where a TV remote can't reach the lower
 * fields) and, with [scroll], its content scrolls as the remote moves down a long form like Add Playlist.
 */
@Composable
fun HubSheet(onDismissRequest: () -> Unit, scroll: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    androidx.compose.material3.ModalBottomSheet(onDismissRequest = onDismissRequest,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        if (scroll) Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()), content = content)
        else content()
    }
}

/**
 * A slow zoom and pan on a game card's stadium photo while the card has focus (1.0 to 1.08 and back over 12 s),
 * easing back to still when focus leaves. Only the photo layer moves, through graphicsLayer, so it's drawn on the
 * GPU and the card isn't rebuilt each frame. Off with Settings › Playback › Background motion. Nothing runs on cards
 * that don't have focus.
 */
@Composable
fun KenBurns(active: Boolean, content: @Composable () -> Unit) {
    val on = active && Opt.bool(SportsCenter.MOTION, true)
    val k by animateFloatAsState(if (on) 1f else 0f, tween(700, easing = FastOutSlowInEasing), label = "kbk")
    if (!on && k == 0f) { Box(Modifier.fillMaxSize()) { content() }; return }
    val t = rememberInfiniteTransition(label = "kb")
    val spec = infiniteRepeatable<Float>(tween(12_000, easing = FastOutSlowInEasing), RepeatMode.Reverse)
    val zoom = t.animateFloat(1f, 1.08f, spec, label = "kbz")
    val pan = t.animateFloat(-12f, 12f, spec, label = "kbp")
    Box(Modifier.fillMaxSize().graphicsLayer {
        val z = 1f + (zoom.value - 1f) * k
        scaleX = z; scaleY = z
        translationX = pan.value * k * density
    }) { content() }
}
