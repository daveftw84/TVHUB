package com.example.tvhub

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
    fun pickLive() { liveMode = true; loadOverview() }

    fun dayKey(offset: Int = dayOffset): String {
        val c = Calendar.getInstance()
        c.add(Calendar.DAY_OF_YEAR, offset)
        return SimpleDateFormat("yyyyMMdd", Locale.US).format(c.time)
    }

    fun pickSport(s: Espn.Sport) { liveMode = false; sport = s; load() }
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
        val key = sport.name + dayKey()
        val today = dayOffset == 0
        if (!force && !today) cache[key]?.let { leagues = it; return }
        viewModelScope.launch {
            loading = true
            val s = sport
            val d = dayKey()
            val r = withContext(Dispatchers.IO) { Espn.sportDay(s, d) }
            if (s == sport && d == dayKey()) {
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

fun knownChannels(live: LiveViewModel, m: Espn.Match): List<Channel> {
    val lineup = live.channels.distinctBy { it.key }
    val out = LinkedHashSet<Channel>()
    for (net in m.channels) {
        // Streaming services (ESPN+, Disney+, Peacock...) aren't channels: "Disney+" was matching Disney Jr and Disney XD.
        if (net.endsWith("+") || net.lowercase() in STREAMING) continue
        val n = normalizeChannelName(net)
        if (n.length < 2) continue
        // The network's own channel ("US: ESPN2 HD")…
        lineup.filter { normalizeChannelName(it.name) == n }.forEach { out += it }
        // …and local affiliates named after it ("ABC: CA LOS ANGELES KABC"), your favorites and recent ones first.
        val local = lineup.filter { it.name.substringBefore(':').trim().equals(net.trim(), true) }
        local.sortedBy { ch -> if (ch.key in live.favorites) 0 else if (live.recentChannels.any { it.key == ch.key }) 1 else 2 }.forEach { out += it }
    }
    // Event channels from IPTV providers are often named after the game ("NFL 04: Chiefs vs Bills").
    val teams = listOfNotNull(m.away?.name, m.home?.name).map { it.substringAfterLast(' ') }.filter { it.length > 2 }
    if (teams.size == 2) lineup.filter { ch -> teams.all { ch.name.contains(it, true) } }.forEach { out += it }
    // Your event channels, matched to this game by their name (teams, or a team and the start time).
    lineup.filter { ch -> EventName.event(ch.name)?.let { e -> EventEpg.matchFor(e)?.second?.id == m.id } == true }.forEach { out += it }
    // And the guide.
    if (teams.isNotEmpty()) {
        val (_, progs) = live.searchLive(teams.joinToString(" "))
        progs.filter { kotlin.math.abs(it.programme.start - m.start) < 3 * 3_600_000L }.forEach { out += it.channel }
    }
    return out.toList()
}

@Composable
fun SportsScreen(vm: SportsViewModel, live: LiveViewModel, onWatch: (Channel) -> Unit, onSearch: (String) -> Unit,
                 onCatchup: (Channel, Programme) -> Unit = { _, _ -> }) {
    LaunchedEffect(Unit) {
        if (vm.leagues.isEmpty()) vm.load()
        // Live scores: refresh every 30 seconds while something is live.
        while (true) {
            if (vm.overview.isEmpty() || vm.liveNow.isNotEmpty()) vm.loadOverview()
            kotlinx.coroutines.delay(30_000)
            if (vm.dayOffset == 0 && !vm.liveMode && vm.leagues.any { (_, m) -> m.any { it.live } }) vm.load(true)
        }
    }
    var sheet by remember { mutableStateOf<Espn.Match?>(null) }
    val timeFmt = remember { SimpleDateFormat("hh:mm a", Locale.getDefault()) }
    val favCtx = LocalContext.current
    val favs = remember { AppPrefs(favCtx).sportsFavorites.filter { it.isNotBlank() } }
    SportMix.pending?.let { k -> SportMixScreen(k, live) { SportMix.pending = null }; return }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Sports", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            // Spoiler-free: scores hidden here, on Home and in alerts.
            PillChip(if (SportsCenter.spoilerFree) "🙈  Scores hidden" else "👁  Scores shown", SportsCenter.spoilerFree) {
                Opt.set(SportsCenter.SPOILER_FREE, !SportsCenter.spoilerFree)
            }
            Spacer(Modifier.width(8.dp))
            Text("⟳", style = MaterialTheme.typography.titleLarge, modifier = Modifier.focusRing(CircleShape).clip(CircleShape)
                .clickable { vm.load(true) }.padding(8.dp))
        }
        // Sports
        // Dynamic menu: Live now first, then sports with live games, then ones playing today.
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val liveTotal = vm.liveNow.sumOf { it.second.size }
            if (liveTotal > 0) item { PillChip("🔴  Live now ($liveTotal)", vm.liveMode) { vm.pickLive() } }
            items(vm.sportsOrder, key = { it.name }) { s ->
                val n = vm.liveCount(s); val g = vm.gameCount(s)
                PillChip("${s.emoji}  ${s.name}" + (if (n > 0) "  ● $n" else if (g > 0 && vm.overview.isNotEmpty()) "  $g" else ""), !vm.liveMode && vm.sport == s) { vm.pickSport(s) }
            }
        }
        // Sport mixes: up to 4 games at once.
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(SportMix.kinds, key = { it.id }) { k -> PillChip(k.label, false) { SportMix.pending = k } }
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
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Live & Marquee: today's live games, your teams first, then close ones.
            if (vm.dayOffset == 0) {
                val marquee = SportsCenter.marquee(vm.overview.values.flatten().flatMap { it.second }, favs).take(10)
                if (marquee.isNotEmpty()) item(key = "marquee") {
                    MarqueeRow(marquee) { m ->
                        Box(Modifier.focusRing(RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp)).clickable { sheet = m }) {
                            MatchHero(m, null)
                            val why = SportsCenter.clutch(m) ?: if (SportsCenter.isFavorite(m, favs)) "★ " + Ui.tr("Your team") else null
                            why?.let { Text(it, color = Color.Black, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp).clip(RoundedCornerShape(6.dp))
                                    .background(Color(0xFFFFD54F)).padding(horizontal = 8.dp, vertical = 2.dp)) }
                        }
                    }
                }
            }
            if (vm.loading && shown.isEmpty()) item { Text("Loading…", modifier = Modifier.padding(12.dp)) }
            if (!vm.loading && shown.isEmpty()) item { Text("No ${vm.sport.name.lowercase()} on this day.", modifier = Modifier.padding(12.dp)) }
            shown.forEach { (league, matches) ->
                item(key = league.name) {
                    val isOpen = vm.liveMode || league.name in vm.open
                    Column(Modifier.clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))) {
                        Row(Modifier.fillMaxWidth().focusRing(RoundedCornerShape(24.dp)).clickable { vm.toggle(league.name) }
                            .padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(league.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = 72.dp))
                            if (matches.any { it.live }) Text("● LIVE  ", color = Color(0xFFE53935), style = MaterialTheme.typography.labelMedium)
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
    sheet?.let { m -> MatchSheet(m, vm, live, onWatch, onSearch, onCatchup) { sheet = null } }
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
private fun MatchHero(m: Espn.Match, odds: Kalshi.Odds?) {
    val fmt = remember { SimpleDateFormat("EEE h:mm a", Locale.getDefault()) }
    Box(Modifier.fillMaxWidth().height(170.dp).clip(RoundedCornerShape(16.dp)).background(teamBrush(m, 0.85f).let { b ->
        if (m.away?.color == null) androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color(0xFF263238), Color(0xFF37474F))) else b })) {
        Box(Modifier.fillMaxSize().background(Color(0x55000000)))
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
        if (m.note.isNotEmpty()) Text(m.note, color = Color(0xFFCCCCCC), style = MaterialTheme.typography.labelSmall, maxLines = 1,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp))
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
                       onSearch: (String) -> Unit, onCatchup: (Channel, Programme) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var picks by remember { mutableStateOf<List<SportsAi.Pick>?>(null) }
    var odds by remember { mutableStateOf<Kalshi.Odds?>(null) }
    LaunchedEffect(m.id) {
        if (Kalshi.on) launch { odds = withContext(Dispatchers.IO) { Kalshi.odds(m) } }
        picks = withContext(Dispatchers.IO) { runCatching { SportsAi.channels(live, m) }.getOrDefault(emptyList()) }
    }
    var reminder by remember { mutableStateOf(Reminders.isSet(ctx, m.id)) }
    val notifyPermission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    ModalBottomSheet(onDismissRequest = onClose) {
        LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 16.dp), contentPadding = PaddingValues(bottom = 32.dp)) {
            item {
                if (m.away != null && m.home != null) Box(Modifier.padding(vertical = 8.dp)) { MatchHero(m, odds) }
                else Text(m.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            item {
                SheetGroup {
                    Text(if (AiPicks.apiKey.isNotEmpty()) "Your channels showing it (picked by AI)" else "Your channels showing it",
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
                                    Box(Modifier.padding(end = 12.dp)) { FeedTags(p.channel.name) }
                                }
                            }
                            // Started or over: from kickoff, from your provider's archive (channels with catch-up).
                            if (m.state != "pre") list.map { it.channel }.filter { it.archiveDays > 0 }.take(3).forEach { ch ->
                                SheetItem("↺", Ui.tr("From kickoff on {0}").replace("{0}", live.nameOf(ch))) {
                                    val now = System.currentTimeMillis()
                                    val end = if (m.ended) minOf(now, m.start + 4 * 3_600_000L) else now
                                    onClose()
                                    onCatchup(ch, Programme(ch.tvgId ?: "", m.title, m.note, m.start - 5 * 60_000L, end))
                                }
                            }
                        }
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
