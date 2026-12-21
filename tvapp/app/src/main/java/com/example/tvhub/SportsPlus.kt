package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.anthropic.core.JsonValue
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

private fun schemaOf(props: Map<String, Any>, required: List<String>): JsonOutputFormat.Schema =
    JsonOutputFormat.Schema.builder()
        .putAdditionalProperty("type", JsonValue.from("object"))
        .putAdditionalProperty("properties", JsonValue.from(props))
        .putAdditionalProperty("required", JsonValue.from(required))
        .putAdditionalProperty("additionalProperties", JsonValue.from(false)).build()

/**
 * Your teams: one list for Home's "Followed Sport Teams", the Sports page (your teams first, ★) and game alerts.
 * Stored as ESPN teams (logo, colour) in "followed_teams", and by name in the Sports favorites.
 */
object FavTeams {
    fun all(): List<Espn.TeamInfo> = Opt.set("followed_teams").mapNotNull { Espn.TeamInfo.decode(it) }.distinctBy { it.path + it.id }
    private fun keyOf(t: Espn.TeamInfo) = "${t.league}|${t.path}|${t.id}|"
    fun isOn(t: Espn.TeamInfo, set: Set<String> = Opt.set("followed_teams")) = set.any { it.startsWith(keyOf(t)) }

    fun toggle(live: LiveViewModel?, ctx: android.content.Context, t: Espn.TeamInfo) {
        val set = Opt.set("followed_teams")
        val on = isOn(t, set)
        Opt.set("followed_teams", if (on) set.filterNot { it.startsWith(keyOf(t)) }.toSet() else set + t.encode())
        val prefs = AppPrefs(ctx)
        val names = prefs.sportsFavorites.filter { it.isNotBlank() }
        val next = if (on) names.filterNot { it.equals(t.name, true) } else (names + t.name).distinctBy { it.lowercase() }
        if (live != null) live.updateSportsFavorites(next) else prefs.sportsFavorites = next
    }
}

private fun hexColor(hex: String?): Color? = hex?.takeIf { it.length == 6 }?.toLongOrNull(16)?.let { Color(0xFF000000 or it) }

/** "Pick your teams": a grid of team logos per league; picked ones get a border in the team's colour. */
@Composable
fun TeamPickerSheet(live: LiveViewModel?, onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val sports = remember { Espn.SPORTS.filter { it.name !in setOf("Motorsport", "Golf", "Tennis") } }
    var sport by remember { mutableStateOf(sports.first()) }
    var league by remember { mutableStateOf(sports.first().leagues.first()) }
    var list by remember { mutableStateOf<List<Espn.TeamInfo>?>(null) }
    var q by remember { mutableStateOf("") }
    var followed by remember { mutableStateOf(Opt.set("followed_teams")) }
    LaunchedEffect(league) {
        list = null
        list = withContext(Dispatchers.IO) { runCatching { Espn.teams(league) }.getOrDefault(emptyList()) }
    }
    val tv = rememberIsTv()
    HubSheet(onDismissRequest = onClose) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp).heightIn(max = 720.dp)) {
            Text(Ui.tr("Pick your teams"), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Text(Ui.tr("Their games come first in Sports and on Home, with alerts when they start or it's close."), textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(sports) { s -> PillChip("${s.emoji} ${s.name}", s == sport) { sport = s; league = s.leagues.first() } }
            }
            Spacer(Modifier.height(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(sport.leagues) { l -> PillChip(l.name, l == league) { league = l } }
            }
            OutlinedTextField(value = q, onValueChange = { q = it }, singleLine = true, placeholder = { Text(Ui.tr("Search teams")) },
                modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
            val shown = list?.filter { q.isBlank() || it.name.contains(q.trim(), true) }
            when {
                shown == null -> Text(Ui.tr("Loading teams…"), modifier = Modifier.padding(12.dp))
                shown.isEmpty() -> Text(Ui.tr("No teams in this league."), modifier = Modifier.padding(12.dp))
                else -> LazyVerticalGrid(GridCells.Adaptive(if (tv) 132.dp else 104.dp), Modifier.weight(1f, fill = false),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 6.dp)) {
                    items(shown.distinctBy { it.path + it.id }, key = { it.path + it.id }) { t ->
                        val on = FavTeams.isOn(t, followed)
                        val accent = hexColor(t.color) ?: MaterialTheme.colorScheme.primary
                        Column(Modifier.focusRing(RoundedCornerShape(14.dp)).clip(RoundedCornerShape(14.dp))
                            .background(if (on) accent.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surfaceVariant)
                            .border(if (on) 3.dp else 0.dp, if (on) accent else Color.Transparent, RoundedCornerShape(14.dp))
                            .clickable { FavTeams.toggle(live, ctx, t); followed = Opt.set("followed_teams") }
                            .padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box {
                                AsyncImage(model = t.logo, contentDescription = t.name, modifier = Modifier.size(if (tv) 64.dp else 52.dp))
                                if (on) Text("✓", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.TopEnd)
                                    .clip(RoundedCornerShape(50)).background(accent).padding(horizontal = 6.dp))
                            }
                            Text(t.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, textAlign = TextAlign.Center,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
            Text(Ui.tr("{0} teams picked").replace("{0}", "${FavTeams.all().size}"), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

/**
 * "Storylines tonight": AI groups today's games into themed shelves (rivalries, upset watch, star showdowns). It only
 * picks game numbers from ESPN's list, so it can never invent or change a score or a start time. Saved for 6 hours.
 */
object Storylines {
    data class Shelf(val title: String, val games: List<Espn.Match>)

    fun get(all: List<Espn.Match>): List<Shelf> {
        if (!Ai.any) return emptyList()
        val games = all.filter { !it.ended && it.away != null && it.home != null }.distinctBy { it.id }.sortedBy { it.start }.take(60)
        if (games.size < 4) return emptyList()
        val fmt = SimpleDateFormat("h:mm a", Locale.US)
        val lines = games.mapIndexed { i, m -> "$i|${m.league}|${m.away?.name} at ${m.home?.name}|${fmt.format(java.util.Date(m.start))}|${if (m.live) "live" else "upcoming"}" }
        val schema = schemaOf(mapOf("shelves" to mapOf("type" to "array", "items" to mapOf("type" to "object",
            "properties" to mapOf("title" to mapOf("type" to "string"), "ids" to mapOf("type" to "array", "items" to mapOf("type" to "integer"))),
            "required" to listOf("title", "ids"), "additionalProperties" to false))), listOf("shelves"))
        val params = MessageCreateParams.builder().forTask(AiModels.Task.SPORTS).maxTokens(1500L)
            .outputConfig(OutputConfig.builder().format(JsonOutputFormat.builder().schema(schema).build()).build())
            .system("You curate a sports TV guide. Group the notable games below into 2-4 themed shelves with short, punchy titles " +
                "(\"Prime-Time Rivalries\", \"Upset Watch\", \"Star Showdowns Tonight\", \"Title Race\"). Use only the game numbers given, " +
                "2-8 games per shelf, a game in one shelf at most. Base themes on what you know about the teams (rivalries, standings, stars). " +
                "Never mention scores or times. Titles in ${Locale.getDefault().getDisplayLanguage(Locale.ENGLISH)}.")
            .addUserMessage("GAMES (number|league|matchup|start|state)\n" + lines.joinToString("\n")).build()
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(java.util.Date())
        val text = runCatching { Ai.text(params, "storylines:$day:" + games.joinToString(",") { it.id }.hashCode(), 6 * 3_600_000L) }.getOrNull() ?: return emptyList()
        val a = runCatching { JSONObject(text).getJSONArray("shelves") }.getOrNull() ?: return emptyList()
        val used = HashSet<String>()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
            val ids = o.optJSONArray("ids") ?: return@mapNotNull null
            val ms = (0 until ids.length()).mapNotNull { games.getOrNull(ids.optInt(it, -1)) }.filter { used.add(it.id) }
            if (ms.size < 2 || o.optString("title").isBlank()) null else Shelf(o.optString("title").take(48), ms)
        }.take(4)
    }
}

/** "Catch me up on this game": three bullets on how it got here, from ESPN's scoring plays only. Saved per game and period. */
object GameCatchUp {
    fun make(m: Espn.Match): String {
        val key = "gamecatchup:${m.id}:${m.status}"
        MetaDb.peek(key)?.first?.let { return it }
        val plays = runCatching { Espn.recap(m, 15) }.getOrDefault("")
        if (plays.isBlank()) return Ui.tr("ESPN has no plays for this game yet.")
        val params = MessageCreateParams.builder().forTask(AiModels.Task.SPORTS).maxTokens(500L)
            .system("You catch a TV viewer up on a game in progress. Write exactly three short bullet points (start each with \"• \") on how " +
                "the game got to where it is now: key scores, momentum swings, standout players. Use only the plays given; never guess. " +
                "Plain text, in ${Locale.getDefault().getDisplayLanguage(Locale.ENGLISH)}.")
            .addUserMessage("${m.title} (${m.league}). Now: ${m.status}. " +
                "Score: ${m.away?.name} ${m.away?.score ?: "-"}, ${m.home?.name} ${m.home?.score ?: "-"}.\n\n$plays").build()
        val out = Ai.text(params, route = FreeAi.Route.QUICK).trim()
        if (out.isNotEmpty()) MetaDb.put(key, out)
        return out
    }
}

/**
 * Live game details from the leagues' own free stats services (no key): MLB (count, runners, pitcher vs batter, line
 * score) and NHL (shots on goal, power play, clock, scoring plays). Matched to the ESPN game by team names.
 */
object LeagueStats {
    private fun last(n: String) = n.trim().substringAfterLast(' ').lowercase()

    fun lines(m: Espn.Match): List<String> = runCatching {
        when {
            m.path.startsWith("baseball/mlb") -> mlb(m)
            m.path.startsWith("hockey/nhl") -> nhl(m)
            else -> emptyList()
        }
    }.getOrDefault(emptyList())

    private fun day(m: Espn.Match) = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date(m.start))

    private fun mlb(m: Espn.Match): List<String> {
        val a = last(m.away?.name ?: return emptyList()); val h = last(m.home?.name ?: return emptyList())
        val o = JSONObject(Net.cachedText("https://statsapi.mlb.com/api/v1/schedule?sportId=1&date=${day(m)}&hydrate=linescore", 30_000L, "MLB"))
        val games = o.optJSONArray("dates")?.optJSONObject(0)?.optJSONArray("games") ?: return emptyList()
        val g = (0 until games.length()).mapNotNull { games.optJSONObject(it) }.firstOrNull { g ->
            val t = g.optJSONObject("teams")
            last(t?.optJSONObject("away")?.optJSONObject("team")?.optString("name").orEmpty()) == a &&
                last(t?.optJSONObject("home")?.optJSONObject("team")?.optString("name").orEmpty()) == h
        } ?: return emptyList()
        val ls = g.optJSONObject("linescore") ?: return emptyList()
        val out = ArrayList<String>()
        val inning = ls.optString("inningState") + " " + ls.optString("currentInningOrdinal")
        if (inning.isNotBlank()) out += "⚾ " + inning.trim() + " · " + Ui.tr("{0}-{1} count, {2} out").replace("{0}", "${ls.optInt("balls")}")
            .replace("{1}", "${ls.optInt("strikes")}").replace("{2}", "${ls.optInt("outs")}")
        val off = ls.optJSONObject("offense"); val def = ls.optJSONObject("defense")
        val bases = listOf("first" to "1B", "second" to "2B", "third" to "3B").filter { off?.has(it.first) == true }.map { it.second }
        out += Ui.tr("On base: {0}").replace("{0}", bases.joinToString(" ").ifEmpty { Ui.tr("empty") })
        val pitcher = def?.optJSONObject("pitcher")?.optString("fullName").orEmpty()
        val batter = off?.optJSONObject("batter")?.optString("fullName").orEmpty()
        if (pitcher.isNotEmpty() && batter.isNotEmpty()) out += "$pitcher  vs  $batter"
        ls.optJSONArray("innings")?.let { inn ->
            val cells = (0 until inn.length()).mapNotNull { inn.optJSONObject(it) }
            if (cells.isNotEmpty()) {
                out += (m.away?.short?.ifEmpty { null } ?: "AWY") + "  " + cells.joinToString(" ") { it.optJSONObject("away")?.optString("runs")?.ifEmpty { "-" } ?: "-" }
                out += (m.home?.short?.ifEmpty { null } ?: "HOM") + "  " + cells.joinToString(" ") { it.optJSONObject("home")?.optString("runs")?.ifEmpty { "-" } ?: "-" }
            }
        }
        return out
    }

    private fun nhl(m: Espn.Match): List<String> {
        val a = last(m.away?.name ?: return emptyList()); val h = last(m.home?.name ?: return emptyList())
        val o = JSONObject(Net.cachedText("https://api-web.nhle.com/v1/score/${day(m)}", 30_000L, "NHL"))
        val games = o.optJSONArray("games") ?: return emptyList()
        fun name(t: JSONObject?) = t?.optJSONObject("name")?.optString("default").orEmpty()
        val g = (0 until games.length()).mapNotNull { games.optJSONObject(it) }.firstOrNull { g ->
            last(name(g.optJSONObject("awayTeam"))) == a && last(name(g.optJSONObject("homeTeam"))) == h
        } ?: return emptyList()
        val at = g.optJSONObject("awayTeam"); val ht = g.optJSONObject("homeTeam")
        val out = ArrayList<String>()
        val clock = g.optJSONObject("clock")
        val period = g.optJSONObject("periodDescriptor")?.optInt("number") ?: g.optInt("period")
        if (period > 0) out += "🏒 " + Ui.tr("Period {0}").replace("{0}", "$period") + (clock?.optString("timeRemaining")?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "") +
            (if (clock?.optBoolean("inIntermission") == true) " · " + Ui.tr("Intermission") else "")
        if (at?.has("sog") == true) out += Ui.tr("Shots on goal: {0} {1} – {2} {3}").replace("{0}", at.optString("abbrev")).replace("{1}", "${at.optInt("sog")}")
            .replace("{2}", "${ht?.optInt("sog") ?: 0}").replace("{3}", ht?.optString("abbrev").orEmpty())
        g.optJSONObject("situation")?.let { s ->
            val pp = listOf("awayTeam", "homeTeam").mapNotNull { k -> s.optJSONObject(k)?.takeIf { t ->
                t.optJSONArray("situationDescriptions")?.let { d -> (0 until d.length()).any { d.optString(it) == "PP" } } == true }?.optString("abbrev") }
            if (pp.isNotEmpty()) out += "⚡ " + Ui.tr("Power play: {0}").replace("{0}", pp.joinToString()) + (s.optString("timeRemaining").takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: "")
        }
        g.optJSONArray("goals")?.let { gs ->
            (0 until gs.length()).mapNotNull { gs.optJSONObject(it) }.takeLast(6).reversed().forEach { x ->
                out += "🚨 P${x.optJSONObject("periodDescriptor")?.optInt("number") ?: x.optInt("period")} ${x.optString("timeInPeriod")} " +
                    "${x.optString("teamAbbrev").let { t -> if (t.startsWith("{")) JSONObject(t).optString("default") else t }} · ${x.optJSONObject("name")?.optString("default").orEmpty()} " +
                    "(${x.optInt("awayScore")}-${x.optInt("homeScore")})"
            }
        }
        return out
    }
}

/**
 * Event and PPV channels ESPN doesn't cover (boxing, wrestling, MMA cards, motorsport): AI reads the channel names in
 * one batch and says what each event is and roughly when it runs. Asked at most once an hour; the guide marks these
 * times as estimated.
 */
object EventAi {
    data class Info(val sport: String, val title: String, val start: Long, val end: Long, val desc: String = "")
    private const val HOUR = 3_600_000L
    private val known = java.util.Collections.synchronizedMap(HashMap<String, Info?>())
    private val waiting = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
    /** Events whose lookup failed (no network, a limit, a garbled answer): asked again after this time, not given up on. */
    private val retryAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile private var job: kotlinx.coroutines.Job? = null
    private val bg = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    fun cached(event: String): Info? = known[event]

    /** Looks [event] up in the background: TheSportsDB's schedule first, then AI choosing from today's real events. */
    fun ask(event: String) {
        if (!Ai.any && !SportsDb.on) return
        if (known.containsKey(event) || (retryAt[event] ?: 0L) > System.currentTimeMillis()) return
        if (!waiting.add(event)) return
        synchronized(this) {
            if (job?.isActive == true) return
            // A short wait gathers the other event channels drawn at the same time into the same batch.
            job = bg.launch {
                kotlinx.coroutines.delay(4_000)
                while (true) {
                    val batch = synchronized(waiting) { waiting.take(40).also { waiting.removeAll(it.toSet()) } }
                    if (batch.isEmpty()) break
                    runCatching { run(batch) }.onFailure { batch.forEach { e -> retryAt[e] = System.currentTimeMillis() + 10 * 60_000L } }
                    kotlinx.coroutines.delay(2_000)
                }
            }
        }
    }

    private val stop = setOf("ppv", "event", "events", "live", "main", "card", "prelims", "early", "the", "and", "vs", "with", "fight", "night",
        "hd", "fhd", "uhd", "4k", "sd", "backup", "feed", "english", "spanish", "espanol", "replay", "channel", "stream", "tba", "today", "tonight")
    private val splitRx = Regex("[^\\p{L}\\p{N}]+")
    private fun words(t: String) = t.lowercase().split(splitRx).filter { it.length >= 3 && it !in stop }.toSet()

    /** The usual length of an event of this sport, in hours. */
    private fun hoursFor(sport: String) = when {
        sport.contains("fight", true) || sport.contains("mma", true) || sport.contains("box", true) || sport.contains("wrestl", true) -> 4.0
        sport.contains("motor", true) || sport.contains("racing", true) -> 3.0
        sport.contains("golf", true) || sport.contains("cricket", true) -> 6.0
        else -> 3.0
    }

    /** A TheSportsDB event this channel name is clearly about: two or more real words shared ("UFC" + "312", both fighters). */
    private fun scheduleMatch(event: String, day: List<SportsDb.DayEvent>, now: Long): SportsDb.DayEvent? {
        val w = words(event)
        if (w.isEmpty()) return null
        val written = EventEpg.startOf(event)
        return day.map { d -> d to (words(d.title) intersect w).size }.filter { it.second >= 2 }
            .filter { (d, _) -> written == null || kotlin.math.abs(d.start - written) < 4 * HOUR }
            .sortedWith(compareBy({ -it.second }, { kotlin.math.abs(it.first.start - (written ?: now)) })).firstOrNull()?.first
    }

    private fun run(batch: List<String>) {
        val now = System.currentTimeMillis()
        // 1. TheSportsDB's schedule (fights, wrestling, racing and more that ESPN doesn't list): no AI needed.
        val day = if (SportsDb.on) runCatching { SportsDb.dayEvents(now) }.getOrDefault(emptyList()) else emptyList()
        val left = ArrayList<String>()
        for (e in batch) {
            val d = scheduleMatch(e, day, now)
            if (d != null) known[e] = Info(d.sport.ifEmpty { d.league }, d.title, d.start, d.start + (hoursFor(d.sport) * HOUR).toLong())
            else left += e
        }
        if (left.isEmpty() || !Ai.any) { left.forEach { retryAt[it] = now + 30 * 60_000L }; finish(); return }

        // 2. AI picks from today's real events (numbered list) instead of guessing; only names it can't place get its own reading.
        val tz = java.util.TimeZone.getDefault()
        val hm = SimpleDateFormat("EEE HH:mm", Locale.US).apply { timeZone = tz }
        val espn = EventEpg.games.filter { (_, m) -> !m.ended && kotlin.math.abs(m.start - now) < 36 * HOUR }
            .map { (l, m) -> Triple(m.title, l.name, m.start) }
        val sdb = day.filter { kotlin.math.abs(it.start - now) < 36 * HOUR }.map { Triple(it.title, it.sport.ifEmpty { it.league }, it.start) }
        val refs = (espn + sdb).distinctBy { it.first.lowercase() }.sortedBy { it.third }.take(160)
        val schema = schemaOf(mapOf("events" to mapOf("type" to "array", "items" to mapOf("type" to "object", "properties" to mapOf(
            "i" to mapOf("type" to "integer"), "ref" to mapOf("type" to "integer"), "sport" to mapOf("type" to "string"),
            "title" to mapOf("type" to "string"), "start" to mapOf("type" to "string"), "hours" to mapOf("type" to "number"),
            "desc" to mapOf("type" to "string")),
            "required" to listOf("i", "ref", "sport", "title", "start", "hours", "desc"), "additionalProperties" to false))), listOf("events"))
        val params = MessageCreateParams.builder().forTask(AiModels.Task.EVENTS).maxTokens(3000L)
            .outputConfig(OutputConfig.builder().format(JsonOutputFormat.builder().schema(schema).build()).build())
            .system("You identify IPTV event channels. Now: " + SimpleDateFormat("EEEE d MMMM yyyy HH:mm", Locale.US).format(java.util.Date(now)) +
                ", time zone ${tz.id}.\n" +
                (if (refs.isEmpty()) "" else "Real events scheduled around now (number|event|sport|start):\n" +
                    refs.mapIndexed { k, (t, sp, st) -> "$k|$t|$sp|${hm.format(java.util.Date(st))}" }.joinToString("\n") + "\n") +
                "For each channel line (i|name): if it is clearly one of the real events, set ref to that event's number and copy its title. " +
                "Otherwise set ref to -1 and give the sport, a clean title from the name (\"UFC 312: Du Plessis vs Strickland 2\"; never invent " +
                "fighters or teams that aren't in the name), the start as HH:mm in time zone ${tz.id} only if the name gives a time (else empty), " +
                "and the usual length in hours. For every channel also write desc: one or two plain sentences for a TV guide saying what the event " +
                "is (the league or promotion, the kind of event, who is in it when the name or the real event says so). Only facts you are sure of; " +
                "never results, scores or predictions; empty if unsure. Skip placeholders (\"No event\", \"Offline\", bare numbers).")
            .addUserMessage(left.mapIndexed { i, e -> "$i|$e" }.joinToString("\n")).build()
        val text = runCatching { Ai.text(params, "eventai3:" + (left.joinToString("\n") + refs.size).hashCode(), HOUR) }.getOrNull()
        val a = text?.let { runCatching { JSONObject(it).getJSONArray("events") }.getOrNull() }
        if (a == null) {   // failed: try these again in 10 minutes rather than never
            left.forEach { retryAt[it] = now + 10 * 60_000L }
            finish(); return
        }
        val answered = HashSet<String>()
        for (k in 0 until a.length()) {
            val o = a.optJSONObject(k) ?: continue
            val event = left.getOrNull(o.optInt("i", -1)) ?: continue
            answered += event
            val ref = refs.getOrNull(o.optInt("ref", -1))
            val hours = o.optDouble("hours", 3.0).coerceIn(1.0, 8.0)
            val start = ref?.third ?: EventEpg.startOf(event) ?: Regex("^(\\d{1,2}):(\\d{2})$").find(o.optString("start").trim())?.let { m ->
                java.util.Calendar.getInstance().apply {
                    timeInMillis = now
                    set(java.util.Calendar.HOUR_OF_DAY, m.groupValues[1].toInt()); set(java.util.Calendar.MINUTE, m.groupValues[2].toInt())
                    set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
                    if (timeInMillis < now - 12 * HOUR) add(java.util.Calendar.DAY_OF_MONTH, 1)   // "1:00" late at night means tonight
                }.timeInMillis
            }
            if (start == null) { known[event] = null; continue }
            val title = ref?.first ?: o.optString("title").ifBlank { event }
            known[event] = Info(o.optString("sport").ifBlank { ref?.second.orEmpty() }, title, start, start + (hours * HOUR).toLong(),
                o.optString("desc").trim().take(400))
        }
        // Names the AI skipped as placeholders stay unknown; ask again later in case the provider renames the channel.
        left.filter { it !in answered }.forEach { retryAt[it] = now + 60 * 60_000L }
        finish()
    }

    private fun finish() {
        if (known.size > 3_000) known.clear()
        EventEpg.forget(); EventEpg.onGames?.invoke()
    }
}

/** Sports › Live Events & PPV: every active channel from your playlist's event categories, live ones first. */
@Composable
fun LiveEventsRow(live: LiveViewModel, onWatch: (Channel) -> Unit) {
    // In the background, and again when the list or guide changes (keyed on the list, not its size: event channels rename).
    val tick by produceState(0L) { while (true) { value = System.currentTimeMillis() / 300_000L; kotlinx.coroutines.delay(60_000) } }
    val ordered by produceState(emptyList<Pair<Channel, Boolean?>>(), live.channels, live.guideUpdatedAt, tick) {
        value = withContext(Dispatchers.Default) {
            runCatching {
                live.channels.distinctBy { it.key }.filter { EventName.isEventChannel(it) && EventName.title(it.name) != null && !EventName.past(it.name) }.take(200)
                    .map { it to EventEpg.onNow(it) }.sortedBy { (_, on) -> if (on == true) 0 else if (on == null) 1 else 2 }.take(40)
            }.getOrDefault(emptyList())
        }
    }
    if (ordered.isEmpty()) return
    Column {
        Text(Ui.tr("Live Events & PPV"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
            items(ordered.distinctBy { it.first.key }, key = { it.first.key }) { (ch, on) ->
                val game = EventEpg.gameOn(ch)
                val parts = EventName.split(ch.name)
                Column(Modifier.width(220.dp).focusRing(RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFF1E2A3A)).clickable { onWatch(ch) }.padding(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(model = game?.away?.logo ?: ch.logo, contentDescription = null, modifier = Modifier.size(34.dp))
                        if (game?.home?.logo != null) { Text(" vs ", color = Color(0xFFB0BEC5)); AsyncImage(model = game.home.logo, contentDescription = null, modifier = Modifier.size(34.dp)) }
                        Spacer(Modifier.weight(1f))
                        if (on == true) Text("● " + Ui.tr("LIVE"), color = Color(0xFFFF5252), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    }
                    Text(game?.title ?: EventAi.cached(parts.event.orEmpty())?.title ?: EventName.title(ch.name) ?: parts.event.orEmpty(), color = Color.White, fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
                    Text(parts.slot + EventName.quality(ch.name).joinToString("") { " · $it" }, color = Color(0xFFB0BEC5),
                        style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/**
 * Pro wrestling and combat sports (WWE, AEW, NXT, UFC, PFL, boxing): spotted on event channels and ordinary channels,
 * with art from TheSportsDB (event poster and backdrop) and TMDB as the fallback (backdrop, poster, synopsis).
 */
object Combat {
    private val words = Regex("(?i)\\b(WWE|AEW|NXT|UFC|PFL|Bellator|ONE Championship|boxing|WrestleMania|Royal Rumble|SummerSlam|Survivor Series|" +
        "All In|Dynamite|Collision|Rampage|SmackDown|Monday Night Raw|WWE Raw|Raw|Fight Night|Dana White|Top Rank|DAZN Boxing|PBC)\\b")
    // Show names that are also ordinary words ("Red Bull Rampage", "All In" poker) count only next to fight words.
    private val ambiguous = Regex("(?i)^(raw|all in|dynamite|collision|rampage)$")
    private val context = Regex("(?i)wwe|aew|monday night|wrestl|glory|kickbox|fight|boxing|ufc|ppv")
    fun matches(text: String?): Boolean = text != null && words.findAll(text).any { m ->
        !ambiguous.matches(m.value) || context.containsMatchIn(text.replace(m.value, " "))
    }

    data class Art(val poster: String?, val backdrop: String?, val overview: String)
    private val mem = java.util.concurrent.ConcurrentHashMap<String, Art>()
    private val bg = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** Art already found for [title] (never waits); starts a lookup otherwise. */
    fun cachedArt(title: String): Art? {
        val k = clean(title).lowercase().ifEmpty { return null } + ":" + (System.currentTimeMillis() / 86_400_000L)   // per day: tonight's episode changes
        mem[k]?.let { return it.takeIf { a -> a.poster != null || a.backdrop != null } }
        MetaDb.peek("combat:$k")?.first?.let { v -> runCatching { JSONObject(v) }.getOrNull()?.let { o ->
            val a = Art(o.optString("p").ifEmpty { null }, o.optString("b").ifEmpty { null }, o.optString("o")); mem[k] = a; return a } }
        mem[k] = Art(null, null, "")
        bg.launch { runCatching { lookup(title) }.getOrNull()?.let { a ->
            mem[k] = a
            MetaDb.put("combat:$k", JSONObject().put("p", a.poster.orEmpty()).put("b", a.backdrop.orEmpty()).put("o", a.overview).toString())
            EventEpg.forget()
        } }
        return null
    }

    /** "WWE Raw 12/8 8PM ET" → "WWE Raw". */
    private val timeDateRx = Regex("(?i)\\b\\d{1,2}(:\\d{2})?\\s*(am|pm)\\b.*$|\\b\\d{1,2}/\\d{1,2}(/\\d{2,4})?\\b|\\b(ET|PT|CT|GMT|UK)\\b")
    private val spaces2Rx = Regex("\\s{2,}")
    fun clean(t: String) = t.replace(timeDateRx, " ").replace(spaces2Rx, " ").trim(' ', '-', '|', ':')

    private fun lookup(title: String): Art? {
        val q = clean(title)
        var poster: String? = null; var backdrop: String? = null; var overview = ""
        // A search hit must share a real word with the event ("Raw" for "WWE Raw"), so a random film never becomes its picture.
        val want = q.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 && it !in setOf("the", "and", "live", "ppv", "event") }.toSet()
        fun related(name: String) = want.isEmpty() || name.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).any { it in want }
        // TMDB first: cleaner posters, widescreen backdrops and better descriptions; for a weekly show, tonight's episode.
        if (Tmdb.configured) {
            val img = "https://image.tmdb.org/t/p/"
            val y = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
            val enc = java.net.URLEncoder.encode(q, "UTF-8")
            fun first(path: String) = runCatching { Tmdb.get(path, 7 * 86_400_000L).optJSONArray("results") }.getOrNull()?.let { r ->
                (0 until r.length()).mapNotNull { r.optJSONObject(it) }.firstOrNull { it.optString("media_type") != "person" && related(it.optString("name") + " " + it.optString("title")) } }
            val r = first("/search/multi?query=$enc&year=$y") ?: first("/search/multi?query=$enc")
            if (r != null) {
                poster = r.optString("poster_path").ifEmpty { null }?.let { img + "w500" + it }
                backdrop = r.optString("backdrop_path").ifEmpty { null }?.let { img + "w1280" + it }
                overview = r.optString("overview")
                if (r.optString("media_type") == "tv") {
                    // Raw, SmackDown, Dynamite…: the episode airing today (or the latest), with its own title, description and still.
                    val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                    val show = runCatching { Tmdb.get("/tv/${r.optLong("id")}?language=" + Tmdb.lang(), 6 * 3_600_000L) }.getOrNull()
                    val ep = listOfNotNull(show?.optJSONObject("next_episode_to_air"), show?.optJSONObject("last_episode_to_air"))
                        .firstOrNull { it.optString("air_date") == today }
                    if (ep != null) {
                        val name = ep.optString("name"); val epText = ep.optString("overview")
                        overview = listOf(if (name.isNotBlank()) Ui.tr("Tonight: {0}.", name) else "", epText.ifBlank { overview }).filter { it.isNotBlank() }.joinToString(" ")
                        ep.optString("still_path").ifEmpty { null }?.let { backdrop = img + "w1280" + it }
                    }
                }
            }
        }
        // Then TheSportsDB (your key) for whatever TMDB didn't have: the event's own poster, backdrop and description.
        if ((poster == null || backdrop == null || overview.isBlank()) && SportsDb.on) SportsDb.searchEvents(q).firstOrNull()?.let { e ->
            if (poster == null) poster = e.first
            if (backdrop == null) backdrop = e.second
            if (overview.isBlank()) overview = e.third
        }
        return Art(poster, backdrop, overview)
    }
}

/** Sports › Combat Sports & Wrestling: WWE, AEW, UFC, boxing on your event channels and in the guide right now. */
@Composable
fun CombatRow(live: LiveViewModel, onWatch: (Channel) -> Unit) {
    val now = System.currentTimeMillis()
    // One card per fight night or show: its prelims, main card, Spanish and backup channels are pills on the card.
    val tick by produceState(System.currentTimeMillis() / 300_000L) { while (true) { kotlinx.coroutines.delay(60_000); value = System.currentTimeMillis() / 300_000L } }
    val cards by produceState(emptyList<FightNight.Card>(), live.channels, live.guideUpdatedAt, tick) {
        value = withContext(Dispatchers.Default) { runCatching { FightNight.cards(live, System.currentTimeMillis()) }.getOrDefault(emptyList()).take(20) }
    }
    if (cards.isEmpty()) return
    var pick by remember { mutableStateOf<FightNight.Card?>(null) }
    Column {
        Text(Ui.tr("Combat Sports & Wrestling"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 8.dp))
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
            items(cards.distinctBy { it.key }, key = { it.key }) { c ->
                val art = Combat.cachedArt(c.title)
                Box(Modifier.width(260.dp).aspectRatio(16f / 9f).focusRing(RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp))
                    .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF4A148C), Color(0xFFB71C1C))))
                    .clickable { if (c.feeds.size == 1) onWatch(c.feeds[0].ch) else pick = c }) {
                    (art?.backdrop ?: art?.poster)?.let { AsyncImage(model = it, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color(0xDD000000)))))
                    if (c.live(now)) Text("● " + Ui.tr("LIVE"), color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFFD32F2F)).padding(horizontal = 6.dp, vertical = 2.dp))
                    Column(Modifier.align(Alignment.BottomStart).padding(10.dp)) {
                        Text(c.title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(if (c.feeds.size > 1) Ui.tr("{0} feeds").replace("{0}", c.feeds.size.toString()) + " · " + c.feeds.take(3).joinToString(" · ") { it.label }
                            else live.nameOf(c.feeds[0].ch), color = Color(0xFFCFD8DC), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    pick?.let { c ->
        HubSheet({ pick = null }) {
            Text(c.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(16.dp))
            c.feeds.forEach { f -> SheetItem("▶", f.label + " · " + live.nameOf(f.ch)) { pick = null; onWatch(f.ch) } }
        }
    }
}


/**
 * The home team's stadium or arena photo for the big game cards: TheSportsDB's stadium picture (then the team's fanart),
 * else the venue photo in ESPN's game summary. Saved on the device per home team (misses retried after a week).
 */
object StadiumArt {
    fun get(m: Espn.Match): String? {
        val home = m.home?.name?.takeIf { it.isNotBlank() } ?: return null
        val key = "stadium:" + home.lowercase()
        MetaDb.peek(key)?.let { (v, at) -> if (v.isNotEmpty() || System.currentTimeMillis() - at < 7 * 86_400_000L) return v.ifEmpty { null } }
        val sdb = if (SportsDb.on) runCatching { SportsDb.searchTeam(home) }.getOrNull() else null
        val url = sdb?.stadium ?: sdb?.fanart ?: runCatching {
            if (m.path.isEmpty()) null else JSONObject(Net.cachedText("https://site.api.espn.com/apis/site/v2/sports/${m.path}/summary?event=${m.id}", 3_600_000L, "ESPN"))
                .optJSONObject("gameInfo")?.optJSONObject("venue")?.optJSONArray("images")?.optJSONObject(0)?.optString("href")?.ifEmpty { null }
        }.getOrNull()
        MetaDb.put(key, url.orEmpty())
        return url
    }
}
