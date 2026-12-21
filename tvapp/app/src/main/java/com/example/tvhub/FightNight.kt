package com.example.tvhub

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Fight nights and wrestling PPVs (UFC, boxing, WWE, AEW, PFL…): the separate channels a provider gives one card
 * (Early prelims, Prelims, Main card, Spanish, 4K, backup) become one card with a pill per feed. Times come from the
 * event channels' guide (their name, ESPN, or AI estimates); the main event's ring walk is an estimate.
 */
object FightNight {
    data class Feed(val ch: Channel, val label: String, val rank: Int)
    data class Card(val key: String, val title: String, val feeds: List<Feed>, val start: Long?, val mainCard: Long?, val end: Long?) {
        fun live(now: Long = System.currentTimeMillis()) = start != null && now >= start && (end == null || now < end)
        fun ended(now: Long = System.currentTimeMillis()) = end != null && now >= end
        /** Estimated main-event ring walk: about 2 hours into the main card, else 3 hours after the card starts; never after the end. */
        val mainEvent: Long? get() {
            val est = mainCard?.plus(2 * HOUR) ?: start?.plus(3 * HOUR) ?: return null
            return end?.let { minOf(est, it - 30 * 60_000L) }?.coerceAtLeast(start ?: est) ?: est
        }
    }
    private const val HOUR = 3_600_000L

    // Big names: count only next to "vs", boxing or fight words, so "Paul" alone isn't a fight.
    private val headliners = Regex("(?i)\\b(Fury|Paul|Canelo|Joshua|Crawford|Usyk|Inoue|Haney|Stevenson|Bivol|Beterbiev|Garcia|Davis)\\b")
    private val fightWords = Regex("(?i)\\bvs?\\.?\\b|boxing|fight|ppv|\\bring\\b|title bout")
    fun marquee(text: String?): Boolean = text != null && (Combat.matches(text) || (headliners.containsMatchIn(text) && fightWords.containsMatchIn(text)))

    private val parts = listOf(
        "Main card" to Regex("(?i)\\bmain\\s*card\\b|\\bmain\\s*event\\b"),
        "Prelims" to Regex("(?i)(?<!early\\s)\\bprelim(inarie)?s?\\b|\\bpreliminary\\b"),
        "Early prelims" to Regex("(?i)\\bearly\\s*prelim(inarie)?s?\\b"),
        "Español" to Regex("(?i)\\bespa[nñ]ol\\b|\\bspanish\\b|\\bcastellano\\b"),
        "Alt cast" to Regex("(?i)\\balt\\s*cast\\b|\\bkids?\\s*cast\\b|\\bmanningcast\\b|\\bnick(elodeon)?\\b"),
        "Backup" to Regex("(?i)\\bbackup\\b|\\balt(ernate)?\\b(?!\\s*cast)|\\bfeed\\s*\\d+\\b"),
    )
    private val strip = Regex("(?i)\\b(early\\s*prelim(inarie)?s?|prelim(inarie)?s?|preliminary(\\s*card)?|main\\s*card|main\\s*event|espa[nñ]ol|en\\s*espa[nñ]ol|spanish|castellano|" +
        "backup|alt(ernate)?|feed\\s*\\d+|ppv\\s*\\d+|event\\s*\\d+|4k|uhd|fhd|hd|sd|1080p?|720p?|60\\s*fps|live|en\\s*vivo)\\b")

    fun labelOf(name: String): Pair<String, Int> {
        val found = parts.withIndex().filter { (_, p) -> p.second.containsMatchIn(name) }
        val q = EventName.quality(name).firstOrNull()
        val base = found.firstOrNull()?.value?.first ?: Ui.tr("Live")
        val label = (listOf(base) + found.drop(1).map { it.value.first } + listOfNotNull(q)).distinct().joinToString(" · ")
        // Main card first, then prelims, Spanish, backups.
        val rank = when (found.firstOrNull()?.value?.first) { "Main card" -> 0; null -> 1; "Prelims" -> 2; "Early prelims" -> 3; "Español" -> 4; else -> 5 }
        return label to rank
    }

    fun keyOf(title: String) = Combat.clean(title).replace(strip, " ").lowercase()
        .replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** Tonight's fight nights from the playlist: event channels and regular channels whose current show is one. */
    fun cards(live: LiveViewModel, now: Long = System.currentTimeMillis()): List<Card> {
        data class Hit(val ch: Channel, val title: String, val start: Long?, val end: Long?)
        val hits = live.channels.distinctBy { it.key }.mapNotNull { ch ->
            val ev = EventName.event(ch.name)
            if (ev != null) {
                if (!marquee(ev) || EventName.isOffline(ch.name)) return@mapNotNull null
                val l = runCatching { EventEpg.programmes(ch) }.getOrDefault(emptyList())
                val p = if (l.size == 3) l[1] else null
                if (p != null && p.end < now - 2 * HOUR) return@mapNotNull null      // over for a while
                Hit(ch, ev, p?.start, p?.end)
            } else live.programmesFor(ch).firstOrNull { it.end > now && it.start < now + 6 * HOUR && marquee(it.title) }
                ?.let { Hit(ch, it.title, it.start, it.end) }
        }.take(120)
        return hits.groupBy { keyOf(it.title) }.filterKeys { it.isNotEmpty() }.map { (k, list) ->
            val feeds = list.map { h -> labelOf(h.ch.name).let { (lbl, r) -> Feed(h.ch, lbl, r) } }.sortedBy { it.rank }
            val main = list.filter { labelOf(it.ch.name).second == 0 }.mapNotNull { it.start }.minOrNull()
            Card(k, Combat.clean(list.maxBy { it.title.length }.title).replace(strip, " ").replace(Regex("\\s{2,}"), " ").trim(' ', '-', '|', ':', '·'),
                feeds, list.mapNotNull { it.start }.minOrNull(), main, list.mapNotNull { it.end }.maxOrNull())
        }.sortedWith(compareBy({ if (it.live(now)) 0 else if (it.ended(now)) 2 else 1 }, { it.start ?: Long.MAX_VALUE }))
    }

    // Results like "KO", "TKO R3", "def. by submission", "wins by decision": hidden when scores are hidden.
    private val result = Regex("(?i)\\b(T?KO|submission|sub|dec(ision)?|unanimous|split|majority|stoppage|DQ|disqualified|no contest|wins? by|def(eated|\\.)?|" +
        "retains?|new champion|round \\d+[:,]?\\s*(T?KO|sub|dec))\\b[^\\n]*")
    fun mask(text: String): String = if (!SportsCenter.spoilerFree) text else text.replace(result, "🙈")

    /** Highlights once it's over: TheSportsDB's official clip for the event, then a YouTube search. Blocking. */
    fun highlights(c: Card): TubeVideo? {
        if (SportsDb.on) runCatching { SportsDb.eventIdByName(c.title) }.getOrNull()?.let { id ->
            SportsDb.highlightsUrl(id).takeIf { it.startsWith("http") }?.let {
                return TubeVideo(it, c.title + " · " + Ui.tr("Highlights"), "TheSportsDB", null, null, 0, 0, null, false, false)
            }
        }
        return TubeClips.search(c.title + " highlights", 8, "medium").firstOrNull()
    }
}

private val fmtTime = SimpleDateFormat("EEE h:mm a", Locale.getDefault())

/** The big Fight night card at the top of Sports: art, start and estimated main event, a pill per feed, the reminder. */
@Composable
fun FightHero(card: FightNight.Card, onWatch: (Channel) -> Unit, onHighlights: (TubeVideo) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val art = Combat.cachedArt(card.title)
    val now = System.currentTimeMillis()
    val remindId = "mainevent:" + card.key
    var reminded by remember(card.key) { mutableStateOf(Reminders.list(ctx).any { it.id == remindId }) }
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF1A1020))) {
        Box(Modifier.fillMaxWidth().height(190.dp)
            .background(Brush.linearGradient(listOf(Color(0xFF4A148C), Color(0xFFB71C1C))))) {
            (art?.backdrop ?: art?.poster)?.let { url -> KenBurns(focused) { AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) } }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.2f), Color.Black.copy(alpha = 0.75f)))))
            Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
                Text((if (card.live(now)) "● " + Ui.tr("LIVE") + " · " else "") + Ui.tr("Fight night"),
                    color = if (card.live(now)) Color(0xFFFF8A80) else Color(0xFFFFD54F), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Text(card.title, color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val times = listOfNotNull(
                    card.start?.let { Ui.tr("Card starts {0}").replace("{0}", fmtTime.format(java.util.Date(it))) },
                    card.mainEvent?.let { Ui.tr("Main event ≈ {0} (est.)").replace("{0}", fmtTime.format(java.util.Date(it))) },
                ).joinToString("  ·  ")
                if (times.isNotEmpty()) Text(times, color = Color(0xFFE0E0E0), style = MaterialTheme.typography.labelMedium)
                art?.overview?.takeIf { it.isNotBlank() }?.let { Text(FightNight.mask(it), color = Color(0xFFBDBDBD), style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        }
        // One pill per feed: Main card, Prelims, Español, 4K, Backup.
        LazyRow(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!card.ended(now)) item {
                Text("▶ " + Ui.tr("Watch live"), color = Color.White, fontWeight = FontWeight.Bold,
                    modifier = Modifier.onFocusChanged { focused = it.hasFocus }.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).background(Color(0xFFD32F2F))
                        .clickable { card.feeds.firstOrNull()?.let { onWatch(it.ch) } }.padding(horizontal = 14.dp, vertical = 8.dp))
            }
            if (card.feeds.size > 1 || card.ended(now)) items(card.feeds.distinctBy { it.ch.key }, key = { it.ch.key }) { f ->
                PillChip(f.label, false) { onWatch(f.ch) }
            }
            val main = card.mainEvent
            if (main != null && main > now) item {
                PillChip(if (reminded) "🔔 " + Ui.tr("Main event alert on") else "🔔 " + Ui.tr("Alert before main event"), reminded) {
                    if (reminded) Reminders.cancel(ctx, remindId)
                    else Reminders.set(ctx, remindId, card.title, Ui.tr("Main event (estimated)"), main)
                    reminded = !reminded
                }
            }
            if (card.ended(now)) item {
                PillChip("🎬 " + Ui.tr("Watch highlights"), false) {
                    scope.launch {
                        val v = withContext(Dispatchers.IO) { runCatching { FightNight.highlights(card) }.getOrNull() }
                        if (v != null) onHighlights(v) else Toast.makeText(ctx, Ui.tr("No highlights found yet."), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }
}


/**
 * Championship tentpoles (Super Bowl, NBA Finals, World Series, Stanley Cup Final, Champions League Final, World Cup
 * Final): found in ESPN's game title and headline. Live or later today, one takes over the top of Sports and Home.
 */
object Tentpole {
    private val rx = Regex("(?i)super\\s*bowl|nba\\s*finals|world\\s*series|stanley\\s*cup\\s*final|champions\\s*league\\s*final|" +
        "world\\s*cup\\s*final|uefa\\s*final|wnba\\s*finals|mls\\s*cup|college\\s*football\\s*playoff\\s*national|national\\s*championship")
    fun matches(text: String?) = text != null && rx.containsMatchIn(text)
    fun of(m: Espn.Match) = matches(m.title) || matches(m.note) || matches(m.status)

    /** Today's tentpole: live first, else the next one today. */
    fun today(games: List<Espn.Match>, now: Long = System.currentTimeMillis()): Espn.Match? {
        val c = java.util.Calendar.getInstance().apply { timeInMillis = now; set(java.util.Calendar.HOUR_OF_DAY, 23); set(java.util.Calendar.MINUTE, 59) }
        return games.filter { of(it) && (it.live || (it.state == "pre" && it.start <= c.timeInMillis) || (it.ended && now - it.start < 6 * 3_600_000L)) }
            .distinctBy { it.id }.sortedWith(compareBy({ if (it.live) 0 else if (it.state == "pre") 1 else 2 }, { it.start })).firstOrNull()
    }
}

/** The tentpole's big card: stadium photo with the slow zoom, Watch live, Watch party, and a pill per broadcast (checked feeds first). */
@Composable
fun TentpoleHero(m: Espn.Match, live: LiveViewModel, onWatch: (Channel) -> Unit) {
    val ctx = LocalContext.current
    var focused by remember { mutableStateOf(false) }
    val feeds = remember(m.id, live.channels.size) { SportsCenter.rankFeeds(knownChannels(live, m)) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF101820))) {
        Box(Modifier.onFocusChanged { focused = it.hasFocus }) {
            MatchHero(m, null, focused)
            // Before kickoff: a countdown clock, ticking every second.
            if (m.state == "pre" && m.start > System.currentTimeMillis()) {
                val left by produceState(m.start - System.currentTimeMillis(), m.id) {
                    while (value > 0) { kotlinx.coroutines.delay(1_000); value = m.start - System.currentTimeMillis() }
                }
                if (left > 0) {
                    val sec = left / 1000; val d = sec / 86_400; val h = (sec % 86_400) / 3600; val mi = (sec % 3600) / 60; val se = sec % 60
                    val clock = (if (d > 0) "${d}d " else "") + "%d:%02d:%02d".format(h, mi, se)
                    Column(Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xCC000000))
                        .padding(horizontal = 10.dp, vertical = 4.dp), horizontalAlignment = Alignment.End) {
                        Text(Ui.tr("Kickoff in"), color = Color(0xFFFFD54F), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        Text(clock, color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Black)
                    }
                }
            }
            Text(if (m.halftime) "🎤 " + Ui.tr("Halftime Show") else "🏆 " + Ui.tr("Championship"), color = Color.Black, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelMedium, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                    .clip(RoundedCornerShape(6.dp)).background(Color(0xFFFFD54F)).padding(horizontal = 8.dp, vertical = 2.dp))
        }
        LazyRow(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (feeds.isNotEmpty() && !m.ended) {
                item {
                    Text("▶ " + Ui.tr("Watch live"), color = Color.White, fontWeight = FontWeight.Bold,
                        modifier = Modifier.onFocusChanged { focused = it.hasFocus }.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).background(Color(0xFFD32F2F))
                            .clickable { live.watchGame(m.title, feeds, start = false); onWatch(feeds[0]) }.padding(horizontal = 14.dp, vertical = 8.dp))
                }
                item {
                    PillChip("👥 " + Ui.tr("Watch party"), false) { live.watchGame(m.title, feeds, start = false); Party.watchTogether(ctx) { onWatch(feeds[0]) } }
                }
                if (feeds.size > 1) items(feeds.distinctBy { it.key }.take(10), key = { it.key }) { ch ->
                    val ok = SportsCenter.health[ch.url]?.ok == true
                    PillChip((if (ok) "✓ " else "") + FightNight.labelOf(ch.name).first.replace(Ui.tr("Live"), Ui.tr("Main broadcast")) + " · " + live.nameOf(ch), false) {
                        live.watchGame(m.title, feeds, start = false); onWatch(ch)
                    }
                }
            } else if (feeds.isEmpty()) item { Text(Ui.tr("No channel in your playlist matched yet."), color = Color(0xFFB0BEC5), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(8.dp)) }
        }
    }
}

/** Home's spotlight: today's tentpole, when there is one. */
@Composable
fun TentpoleSpot(live: LiveViewModel, onWatch: (Channel) -> Unit) {
    val now = System.currentTimeMillis()
    val m by produceState<Espn.Match?>(null, now / 300_000L) {
        value = withContext(Dispatchers.IO) { runCatching { Tentpole.today(Espn.todayCached().values.flatten().flatMap { it.second }) }.getOrNull() }
    }
    m?.let { Box(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) { TentpoleHero(it, live, onWatch) } }
}
