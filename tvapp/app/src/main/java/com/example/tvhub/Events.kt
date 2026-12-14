package com.example.tvhub

import com.anthropic.core.JsonValue
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.WebSearchTool20260209
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.TimeZone

/**
 * Event channels ("NFL 04: Chiefs vs Bills 8:20 PM ET", "PPV 3 | Tyson vs Paul"): a guide made from the name, matched
 * to the real game (ESPN) for logos, score, status and Kalshi odds, and live updates on request (ESPN play-by-play,
 * or Claude searching the web for fights and events ESPN doesn't cover).
 */
object EventEpg {
    private const val HOUR = 3_600_000L
    /** Today's games, refreshed in the background (the guide must never wait on the network). */
    @Volatile var games: List<Pair<Espn.League, Espn.Match>> = emptyList(); private set
    @Volatile private var gamesAt = 0L
    fun refresh() {
        if (System.currentTimeMillis() - gamesAt < 10 * 60_000L && games.isNotEmpty()) return
        gamesAt = System.currentTimeMillis()
        games = runCatching { Espn.todayCached().values.flatten().flatMap { (l, ms) -> ms.map { l to it } } }.getOrDefault(games)
    }

    /** Called when today's games arrive in the background, so the guide redraws with them. */
    @Volatile var onGames: (() -> Unit)? = null
    @Volatile private var fetching = 0L
    private val bg = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    /** The guide asked before today's games were loaded: load them now (at most once a minute), then redraw. */
    private fun loadSoon() {
        val now = System.currentTimeMillis()
        if (now - fetching < 60_000L) return
        fetching = now
        bg.launch {
            refresh()
            if (games.isNotEmpty()) { forget(); onGames?.invoke() }
        }
    }

    /** "03/03" or "3/3/26" in a name: that day (month first, as US providers write it), in the year closest to now. */
    // "12/2PM" is a time (12 or 2 PM), not 2 December: no AM/PM straight after the date.
    private val dateRx = Regex("""(?<![\d/])(\d{1,2})/(\d{1,2})(?:/(\d{2,4}))?(?![\d/])(?!\s?[AaPp]\.?[Mm])""")
    // "(DEC 12)", "Dec 12", "December 12th".
    private val monthRx = Regex("""(?i)\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\.?\s+(\d{1,2})(?:st|nd|rd|th)?\b""")
    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private fun dateOf(text: String, now: Long): Calendar? {
        monthRx.find(text)?.let { mm ->
            val mo = months.indexOf(mm.groupValues[1].lowercase()) + 1
            val d = mm.groupValues[2].toInt()
            if (mo in 1..12 && d in 1..31) {
                val year = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
                return listOf(year - 1, year, year + 1).map { yy -> Calendar.getInstance().apply { timeInMillis = now; set(yy, mo - 1, d) } }
                    .minBy { kotlin.math.abs(it.timeInMillis - now) }
            }
        }
        val m = dateRx.find(text) ?: return null
        var mo = m.groupValues[1].toInt(); var d = m.groupValues[2].toInt()
        if (mo > 12 && d <= 12) { val t = mo; mo = d; d = t }   // written day first
        if (mo !in 1..12 || d !in 1..31) return null
        val c = Calendar.getInstance().apply { timeInMillis = now }
        val y = m.groupValues[3].toIntOrNull()?.let { if (it < 100) 2000 + it else it }
        if (y != null) { c.set(y, mo - 1, d); return c }
        // No year: whichever of last year, this year or next year puts it closest to today.
        val year = c.get(Calendar.YEAR)
        return listOf(year - 1, year, year + 1).map { yy -> Calendar.getInstance().apply { timeInMillis = now; set(yy, mo - 1, d) } }
            .minBy { kotlin.math.abs(it.timeInMillis - now) }
    }

    private val zones = mapOf("ET" to "America/New_York", "EST" to "America/New_York", "EDT" to "America/New_York", "CT" to "America/Chicago",
        "CST" to "America/Chicago", "CDT" to "America/Chicago", "MT" to "America/Denver", "MST" to "America/Denver", "MDT" to "America/Denver",
        "PT" to "America/Los_Angeles", "PST" to "America/Los_Angeles", "PDT" to "America/Los_Angeles", "UK" to "Europe/London", "GMT" to "Europe/London",
        "BST" to "Europe/London", "UTC" to "UTC", "CET" to "Europe/Paris", "CEST" to "Europe/Paris", "AEST" to "Australia/Sydney")
    private val timeRx = Regex("""(?i)\b(\d{1,2})(?:[:.](\d{2}))?\s*(am|pm|a\.m\.|p\.m\.)?\s*(ET|EST|EDT|CT|CST|CDT|MT|MST|MDT|PT|PST|PDT|UK|GMT|BST|UTC|CET|CEST|AEST)?\b""")

    /**
     * The start time written in the name ("8:20 PM ET", "20:00 UK", "7pm"), on the date written in it ("03/03-06:00PM")
     * or else today (tomorrow if long past). A name from another day stays on that day, so it never shows as live now.
     */
    fun startOf(text: String, now: Long = System.currentTimeMillis()): Long? = timesIn(text, now).firstOrNull()

    /** The end time when the name gives a range ("6:00 PM - 9:00 PM"). */
    fun endOf(text: String, now: Long = System.currentTimeMillis()): Long? {
        val m = Regex("""(?i)(\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)?)\s*(?:-|–|to)\s*(\d{1,2}(?:[:.]\d{2})?\s*(?:am|pm)?)""").find(text.replace(monthRx, " ").replace(dateRx, " ")) ?: return null
        val t = timesIn(text, now)
        return t.getOrNull(1)?.let { e -> if (e < t[0]) e + 24 * HOUR else e }?.takeIf { m.groupValues[2].any { it == ':' || it.isLetter() } }
    }

    private fun timesIn(text: String, now: Long): List<Long> {
        val day = dateOf(text, now)
        val out = ArrayList<Long>()
        for (m in timeRx.findAll(text.replace(monthRx, " ").replace(dateRx, " "))) {
            val (h, mi, ap, tz) = m.destructured
            if (mi.isEmpty() && ap.isEmpty()) continue            // a bare number ("NFL 04") isn't a time
            var hour = h.toIntOrNull() ?: continue
            val min = mi.toIntOrNull() ?: 0
            if (hour > 23 || min > 59) continue
            val pm = ap.lowercase().startsWith("p"); val am = ap.lowercase().startsWith("a")
            if (pm && hour < 12) hour += 12
            if (am && hour == 12) hour = 0
            val zone = zones[tz.uppercase()]?.let { TimeZone.getTimeZone(it) } ?: TimeZone.getDefault()
            val c = Calendar.getInstance(zone).apply { timeInMillis = now }
            if (day != null) c.set(day.get(Calendar.YEAR), day.get(Calendar.MONTH), day.get(Calendar.DAY_OF_MONTH))
            c.set(Calendar.HOUR_OF_DAY, hour); c.set(Calendar.MINUTE, min); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
            if (day == null && c.timeInMillis < now - 12 * HOUR) c.add(Calendar.DAY_OF_MONTH, 1)
            out += c.timeInMillis
        }
        return out
    }

    private val nonWordRx = Regex("[^\\p{L}\\p{N}]+")
    private fun words(s: String) = s.lowercase().split(nonWordRx).filter { it.length > 2 }.toSet()
    private val leagueHints = listOf("NFL" to "football/nfl", "NBA" to "basketball/nba", "WNBA" to "basketball/wnba", "MLB" to "baseball/mlb",
        "NHL" to "hockey/nhl", "MLS" to "soccer/usa.1", "NCAAF" to "football/college", "NCAAB" to "basketball/mens-college")
        .map { (k, v) -> Regex("\\b$k\\b") to v }
    /** Answers per event name, kept while today's games are the same list (Sports asks for every channel and every game). */
    private val matchMemo = HashMap<String, Pair<Espn.League, Espn.Match>?>()
    private var memoFor: List<Pair<Espn.League, Espn.Match>>? = null

    /** The real game this event is (both teams named, or one team plus a start time within 3 hours). */
    fun matchFor(event: String): Pair<Espn.League, Espn.Match>? {
        if (games.isEmpty()) { loadSoon(); return null }
        val all = games
        synchronized(matchMemo) {
            if (memoFor !== all) { matchMemo.clear(); memoFor = all }
            if (event in matchMemo) return matchMemo[event]
        }
        val found = findMatch(event, all)
        synchronized(matchMemo) { if (memoFor === all) { if (matchMemo.size > 5_000) matchMemo.clear(); matchMemo[event] = found } }
        return found
    }

    private fun findMatch(event: String, games: List<Pair<Espn.League, Espn.Match>>): Pair<Espn.League, Espn.Match>? {
        val w = words(event)
        if (w.isEmpty()) return null
        val start = startOf(event)
        // Names count in any case; 2-4 letter codes ("LAL", "BOS") only as capital whole words, so short words never collide.
        fun hit(t: Espn.Team?) = t != null && (listOf(t.nick, t.name.substringAfterLast(' '), t.name).any { it.length > 3 && (it.lowercase() in w || event.contains(it, true)) } ||
            (t.short.length in 2..4 && event.contains(t.short, true) && Regex("(^|[^A-Za-z])" + Regex.escape(t.short.uppercase()) + "([^A-Za-z]|$)").containsMatchIn(event)))
        // A league named in the event ("NBA 02: …") limits the search to that league.
        val up = event.uppercase()
        val leagueHint = leagueHints.firstOrNull { it.first.containsMatchIn(up) }?.second
        val games = if (leagueHint == null) games else games.filter { (l, _) -> l.path.startsWith(leagueHint) }.ifEmpty { games }
        return games.firstOrNull { (_, m) -> hit(m.away) && hit(m.home) }
            ?: games.firstOrNull { (_, m) -> (hit(m.away) || hit(m.home)) && start != null && kotlin.math.abs(m.start - start) < 3 * HOUR }
            ?: games.firstOrNull { (_, m) -> m.away == null && m.home == null && words(m.title).let { t -> t.size >= 2 && t.count { it in w } >= 2 } }
    }

    private fun length(l: Espn.League?) = when {
        l == null -> 3 * HOUR
        l.path.startsWith("soccer") -> 2 * HOUR
        l.path.startsWith("baseball") || l.path.startsWith("football") -> (3.5 * HOUR).toLong()
        l.path.startsWith("mma") -> 5 * HOUR
        l.path.startsWith("golf") || l.path.startsWith("racing") -> 5 * HOUR
        else -> (2.5 * HOUR).toLong()
    }

    private val cache = HashMap<String, Pair<Long, List<Programme>>>()
    /** When each game was first seen as over (ESPN "Final"). */
    private val finalAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** The channel's guide: "Up next" until the start, the event itself, then "Event over". */
    fun programmes(ch: Channel): List<Programme> {
        val event = EventName.event(ch.name) ?: return emptyList()
        val now = System.currentTimeMillis()
        // Kept 5 minutes, but redone as soon as the event's end passes (so "Event over" shows on time).
        synchronized(cache) { cache[ch.name]?.let { (at, l) -> if (now - at < 5 * 60_000L && l.none { it.end in (at + 1)..now && it.title != "Event over" }) return l } }
        val id = ch.tvgId ?: ch.name
        val hit = matchFor(event)
        val m = hit?.second
        // Not an ESPN game (boxing, wrestling, MMA cards, motorsport): AI's reading of the name, asked in the background.
        val ai = if (m == null) EventAi.cached(event).also { if (it == null) EventAi.ask(event) } else null
        val combat = m == null && FightNight.marquee(event)
        // Pictures for events ESPN doesn't have: fights and wrestling always, anything else once it's been recognized.
        val art = if (combat || (m == null && ai != null)) Combat.cachedArt(ai?.title ?: event) else null
        val start = m?.start ?: startOf(event) ?: ai?.start
        val list = if (start == null) {
            val day = now / (6 * HOUR) * (6 * HOUR)
            listOf(Programme(id, event, "From the channel's name (your provider updates it each day).", day - 6 * HOUR, day + 18 * HOUR, categories = listOf("Sports")))
        } else {
            val end = when {
                m?.state == "post" -> finalAt.getOrPut(m.id) { minOf(now, start + length(hit?.first)) }.coerceAtLeast(start + 60_000L)   // ESPN says it's over
                else -> endOf(event)?.takeIf { it > start } ?: ai?.end?.takeIf { it > start }
                    ?: (start + if (combat) 4 * HOUR else length(hit?.first))
            }
            val desc = listOfNotNull(m?.league, m?.status?.takeIf { it.isNotBlank() },
                m?.let { g -> listOfNotNull(g.away?.score?.let { "${g.away.short.ifEmpty { g.away.name }} $it" }, g.home?.score?.let { "${g.home.short.ifEmpty { g.home.name }} $it" }).joinToString(" – ").ifEmpty { null } },
                m?.note?.takeIf { it.isNotBlank() }).joinToString(" · ").ifEmpty {
                    listOfNotNull(ai?.sport?.takeIf { it.isNotBlank() }, art?.overview?.takeIf { it.isNotBlank() }?.take(300) ?: ai?.desc?.takeIf { it.isNotBlank() },
                        if (ai != null && startOf(event) == null) Ui.tr("Times estimated by AI from the channel's name.") else null)
                        .joinToString(" · ").ifEmpty { "From the channel's name." } }
            val icon = m?.home?.logo ?: m?.away?.logo ?: art?.poster ?: art?.backdrop
            val title = m?.title ?: ai?.title ?: event
            listOf(
                Programme(id, "Up next: $title", "Starts at the time in the channel's name.", start - 12 * HOUR, start, icon = icon, categories = listOf("Sports")),
                Programme(id, if (combat) FightNight.mask(title) else title, if (combat) FightNight.mask(desc) else desc, start, end, icon = icon, categories = listOf("Sports")),
                Programme(id, "Event over", "This channel usually shows the next event later.", end, end + 12 * HOUR),
            )
        }
        synchronized(cache) { cache[ch.name] = now to list }
        return list
    }
    fun forget() = synchronized(cache) { cache.clear() }

    /**
     * For an event channel: whether its event is on right now (null for an ordinary channel). Before the start time, after
     * the end, or with no time and no live game found, it's not on.
     */
    fun onNow(ch: Channel): Boolean? {
        val event = EventName.event(ch.name) ?: return null
        val l = programmes(ch)
        val now = System.currentTimeMillis()
        if (l.size == 3) return now >= l[1].start && now < l[1].end
        return matchFor(event)?.second?.state == "in"
    }
    /** The game on an event channel, when ESPN has it (for logos and the score). */
    fun gameOn(ch: Channel): Espn.Match? = EventName.event(ch.name)?.let { matchFor(it)?.second }

    /** When the event on [ch] ends (from its guide), or null when the name has no time. */
    fun endFor(ch: Channel): Long? = programmes(ch).let { l -> if (l.size == 3) l[1].end else null }

    /**
     * What's happening now in the event (blocking): ESPN's play-by-play for games it covers, and Claude with web search
     * for everything (fights, PPV, races): a few short lines like "Round 5: Tyson knocks out Paul".
     */
    fun liveUpdates(event: String): String = liveUpdatesRaw(event).let { if (FightNight.marquee(event)) FightNight.mask(it) else it }

    private fun liveUpdatesRaw(event: String): String {
        // Straight from live data, no AI web search: ESPN's play-by-play, Kalshi odds, then TheSportsDB's live score and timeline.
        val hit = matchFor(event)
        val m = hit?.second
        val recap = m?.let { runCatching { Espn.recap(it, 12) }.getOrDefault("") }.orEmpty()
        val odds = m?.let { runCatching { Kalshi.odds(it) }.getOrNull() }
        val head = listOfNotNull(m?.let { listOfNotNull(it.title, it.status, odds?.let { o -> "Kalshi: " + o.label() }).joinToString(" · ") })
        val db = if (SportsDb.on && recap.isBlank()) runCatching { sportsDbLines(event, m) }.getOrDefault("") else ""
        val body = recap.ifBlank { db }.ifBlank {
            if (m == null) Ui.tr("No live data for this event yet. Scores show here once ESPN or TheSportsDB has it.")
            else if (m.state == "pre") Ui.tr("Starts {0}.", java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault()).format(java.util.Date(m.start)))
            else ""
        }
        return (head + body).filter { it.isNotBlank() }.joinToString("\n\n")
    }

    /** TheSportsDB: the live score for the event (matched by both team names), plus its newest moments. */
    private fun sportsDbLines(event: String, m: Espn.Match?): String {
        fun words(t: String) = t.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length >= 4 }
        val name = event.lowercase()
        val live = SportsDb.liveAll().firstOrNull { l ->
            listOf(l.home, l.away).all { team -> words(team).any { it in name } }
        }
        val id = live?.eventId ?: m?.let { SportsDb.findEvent(it)?.id } ?: return ""
        val out = ArrayList<String>()
        live?.let { out += "${it.away} ${it.awayScore} – ${it.homeScore} ${it.home} · ${listOf(it.status, it.progress).filter(String::isNotBlank).joinToString(" ")}" }
        SportsDb.timeline(id).takeLast(6).reversed().forEach { t ->
            out += listOf(t.minute.let { if (it.isNotBlank()) "$it'" else "" }, t.kind, t.detail, t.player).filter { it.isNotBlank() }.joinToString(" ")
        }
        return out.joinToString("\n")
    }
}

/** 🏟 Event info for an event channel: teams' logos, score, status, Kalshi odds and live updates. */
@androidx.compose.runtime.Composable
fun EventInfoDialog(ch: Channel, onClose: () -> Unit) {
    val event = EventName.event(ch.name) ?: ch.name
    var hit by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(EventEpg.matchFor(event)) }
    var odds by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Kalshi.Odds?>(null) }
    var updates by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    androidx.compose.runtime.LaunchedEffect(event) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { EventEpg.refresh() }
        hit = EventEpg.matchFor(event)
        hit?.second?.let { m -> odds = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Kalshi.odds(m) }.getOrNull() } }
    }
    val m = hit?.second
    androidx.compose.material3.AlertDialog(onDismissRequest = onClose,
        title = { Text(m?.title ?: event) },
        text = {
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.heightIn(max = 460.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                if (m != null) {
                    androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                        listOfNotNull(m.away, m.home).forEach { t ->
                            androidx.compose.foundation.layout.Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                coil.compose.AsyncImage(model = t.logo, contentDescription = null, modifier = androidx.compose.ui.Modifier.size(56.dp))
                                Text(t.short.ifEmpty { t.name }, style = androidx.compose.material3.MaterialTheme.typography.labelLarge)
                                t.score?.let { Text(it, style = androidx.compose.material3.MaterialTheme.typography.headlineSmall) }
                            }
                        }
                    }
                    Text(listOf(m.league, m.status).filter { it.isNotBlank() }.joinToString(" · "))
                    if (m.channels.isNotEmpty()) Text("TV: " + m.channels.joinToString(), style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                    odds?.let { Text("📈 Kalshi: " + it.label()) }
                } else {
                    Text("Not found in today's ESPN games; live updates search the web instead.", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                    EventEpg.startOf(event)?.let { Text("Starts " + java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault()).format(java.util.Date(it))) }
                }
                updates?.let { Text(it) }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                updates = "Getting the latest…"
                scope.launch { updates = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { EventEpg.liveUpdates(event) } }
            }, modifier = androidx.compose.ui.Modifier.focusRing(ButtonShape)) { Text("📰 Live updates") }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onClose, modifier = androidx.compose.ui.Modifier.focusRing(ButtonShape)) { Text("Close") } })
}
