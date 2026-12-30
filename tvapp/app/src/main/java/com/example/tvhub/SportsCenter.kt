package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The Sports Center's shared pieces: spoiler-free scores, the "Live & Marquee" order (your teams, then close games),
 * close-game detection from ESPN's clock, and what a feed is (4K, 60 FPS, a country, the home or away broadcast).
 */
object SportsCenter {
    /** Hide scores everywhere (Sports, Home, alerts): for games you're recording or watching later. */
    const val SPOILER_FREE = "sports_spoiler_free"
    /** Close-game alerts: a game in its last minutes and within a score. */
    const val CLOSE_ALERTS = "alerts_close_games"

    val spoilerFree: Boolean get() = Opt.bool(SPOILER_FREE, false)

    /** Your favourite teams (Settings > Sports) in this game. */
    fun isFavorite(m: Espn.Match, favs: List<String>): Boolean =
        favs.any { f -> f.isNotBlank() && (m.title.contains(f, true) || m.away?.name?.contains(f, true) == true || m.home?.name?.contains(f, true) == true) }

    private fun regulation(path: String): Int = when {
        // Two halves is the college men's game only: women play four quarters, like the NBA.
        path == "basketball/mens-college-basketball" -> 2
        path.startsWith("basketball/") || path.startsWith("football/") -> 4
        path.startsWith("hockey/") -> 3
        path.startsWith("soccer/") -> 2
        path.startsWith("baseball/") -> 9
        else -> 0
    }

    /**
     * Why this live game is worth jumping to, or null: overtime, or the last two minutes within one score
     * (basketball 5, football 8, hockey 1), the last minutes of a one-goal soccer game, a one-run game from the 9th.
     */
    fun clutch(m: Espn.Match): String? {
        if (!m.live) return null
        val a = m.away?.score?.toIntOrNull() ?: return null
        val h = m.home?.score?.toIntOrNull() ?: return null
        val diff = kotlin.math.abs(a - h)
        val sport = m.path.substringBefore('/')
        val reg = regulation(m.path)
        if (reg == 0 || m.period <= 0) return null
        val lastTwo = m.clock in 0.0..120.0
        val ot = m.period > reg && sport != "baseball" && sport != "soccer"
        val late = when (sport) {
            "basketball" -> m.period >= reg && lastTwo && diff <= 5
            "football" -> m.period >= reg && lastTwo && diff <= 8
            "hockey" -> m.period >= reg && lastTwo && diff <= 1
            "soccer" -> m.period >= 2 && m.clock >= 85 * 60 && diff <= 1
            "baseball" -> m.period >= 9 && diff <= 1
            else -> false
        }
        if (!ot && !late) return null
        if (spoilerFree) return if (ot) "Overtime" else "Close game near the end"
        val lead = if (a > h) m.away?.short?.ifEmpty { null } ?: m.away?.name else m.home?.short?.ifEmpty { null } ?: m.home?.name
        return (if (ot) "Overtime · " else "") + (if (diff == 0) "Tied" else "$lead by $diff") + " · " + m.status
    }

    /** Live games for the top row: your teams first, then by excitement, then by start. */
    fun marquee(games: List<Espn.Match>, favs: List<String>): List<Espn.Match> =
        games.filter { it.live }.distinctBy { it.id }
            .sortedWith(compareBy({ if (isFavorite(it, favs)) 0 else 1 }, { -excitement(it, favs) }, { it.start }))

    /**
     * How exciting a live game is right now, 0–100: how close the score is (judged per sport), late-game pressure,
     * overtime, a big moment (red zone, bases loaded, full count, power play), an upset in progress, and +25 for
     * your teams. Halftime and blowouts score low. 0 for games that aren't live.
     */
    fun excitement(m: Espn.Match, favs: List<String> = emptyList()): Int {
        if (!m.live) return 0
        var s = 20
        val a = m.away?.score?.toIntOrNull()
        val h = m.home?.score?.toIntOrNull()
        val sport = m.path.substringBefore('/')
        val reg = regulation(m.path)
        if (a != null && h != null) {
            val diff = kotlin.math.abs(a - h)
            s += when (sport) {
                "soccer", "hockey" -> when { diff == 0 -> 40; diff == 1 -> 30; diff >= 3 -> -15; else -> 0 }
                "baseball" -> when { diff == 0 -> 35; diff == 1 -> 30; diff == 2 -> 20; diff >= 6 -> -15; else -> 0 }
                "football" -> when { diff <= 3 -> 40; diff <= 8 -> 25; diff <= 14 -> 10; diff >= 21 -> -15; else -> 0 }
                "basketball" -> when { diff <= 3 -> 40; diff <= 7 -> 25; diff <= 12 -> 10; diff >= 20 -> -15; else -> 0 }
                else -> 10
            }
            val late = reg > 0 && when (sport) {
                "soccer" -> m.period >= 2 && m.clock >= 80 * 60
                "baseball" -> m.period >= 8
                else -> m.period >= reg && m.clock in 0.0..180.0
            }
            val close = when (sport) { "football" -> diff <= 8; "basketball" -> diff <= 8; "baseball" -> diff <= 2; else -> diff <= 1 }
            if (late) s += if (close) 30 else 5
            if (reg > 0 && m.period > reg && sport != "baseball" && sport != "soccer") s += 30   // overtime
            // An upset: the betting underdog leads in the second half.
            val leader = if (a > h) m.away?.short else if (h > a) m.home?.short else null
            if (m.favorite.isNotEmpty() && leader != null && leader.isNotEmpty() && leader != m.favorite && reg > 0 && m.period * 2 > reg) s += 10
        }
        s += m.leverage
        if (isFavorite(m, favs)) s += 25
        if (m.halftime) s = minOf(s, 15)
        return s.coerceIn(0, 100)
    }

    // --- Auto-switch ("whip-around") ---

    /** Old on/off switch (kept so "on" carries over as Auto-switch). */
    const val AUTOPILOT = "sports_autopilot"
    /** Settings › Sports and the player menu: "off", "ask" (default) or "auto". */
    const val SWITCH = "sports_switch_mode"
    /** Settings › Playback › Background motion: the slow zoom on game cards. */
    const val MOTION = "background_motion"
    fun switchMode(): String = Opt.str(SWITCH, if (Opt.bool(AUTOPILOT, false)) "auto" else "ask")
    fun cycleSwitchMode(): String {
        val next = when (switchMode()) { "off" -> "ask"; "ask" -> "auto"; else -> "off" }
        Opt.set(SWITCH, next); return next
    }
    fun switchLabel(): String = Ui.tr(when (switchMode()) { "off" -> "Game switching: off"; "auto" -> "Game switching: automatic"; else -> "Game switching: ask first" })

    @Volatile private var lastSwitch = 0L
    /** True while a Live TV channel plays, so score pop-ups don't repeat the kickoff banner. */
    @Volatile var watchingLive = false
    /** Each game's last seen state ("pre", "in", "inh" at halftime, "post"), to catch kickoffs and final whistles. */
    private val seen = HashMap<String, String>()

    /**
     * Runs every 45 s. While a Live TV channel plays (unless game switching is off):
     *  1. Kickoff: one of your teams' games goes live → a 10 s banner, OK switches to it.
     *  2. Halftime or a blowout (below 25) while another game is at 75+ and 30 higher → Auto: 5 s countdown, OK to stay;
     *     Ask: a 10 s banner, OK switches.
     *  3. Final whistle on the game you're watching → the best live game with your channels (Auto: switches after 10 s
     *     unless OK; Ask: OK switches), or its highlights, or Sports when nothing else is live.
     * The game you're watching is the one opened from Sports, else the one an event channel's name matches.
     */
    suspend fun autopilot(live: LiveViewModel, favs: List<String>) {
        val mode = switchMode()
        val ch = live.current
        val playing = live.player.isPlaying && ch != null
        watchingLive = playing && mode != "off"
        val games = withContext(Dispatchers.IO) { runCatching { Espn.todayCached() }.getOrNull() }?.values?.flatten()?.flatMap { it.second }
            ?.distinctBy { it.id } ?: return
        val prev = HashMap(seen)
        games.forEach { seen[it.id] = it.state + if (it.halftime) "h" else "" }
        if (mode == "off" || !playing || ch == null) return
        val cur = live.gameTitle?.let { t -> games.firstOrNull { it.title == t } }
            ?: withContext(Dispatchers.IO) { runCatching { EventEpg.gameOn(ch) }.getOrNull() }?.let { g -> games.firstOrNull { it.id == g.id } }
        // Off the main thread: matching a game to your channels reads the whole lineup and guide.
        suspend fun feedsOf(g: Espn.Match) = withContext(Dispatchers.Default) { rankFeeds(knownChannels(live, g)) }
        suspend fun best(except: String?): Triple<Espn.Match, Int, List<Channel>>? = games.filter { it.live && it.id != except }
            .map { it to excitement(it, favs) }.sortedByDescending { it.second }.take(6)
            .firstNotNullOfOrNull { (g, sc) -> feedsOf(g).takeIf { it.isNotEmpty() }?.let { Triple(g, sc, it) } }
        fun name(g: Espn.Match) = listOfNotNull(g.away?.nick?.ifEmpty { null } ?: g.away?.name, g.home?.nick?.ifEmpty { null } ?: g.home?.name)
            .joinToString(" vs ").ifEmpty { g.title }

        // 1. Kickoff of one of your teams' games (not the one on screen).
        for (g in games) {
            if (prev[g.id]?.startsWith("pre") != true || !g.live || g.id == cur?.id || !isFavorite(g, favs)) continue
            val feeds = feedsOf(g)
            if (feeds.isEmpty()) continue
            Alerts.post("🔴", Ui.tr("{0} just started").replace("{0}", name(g)), Ui.tr("Press OK to switch"), seconds = 10) { live.watchGame(g.title, feeds) }
        }

        // 3. Final whistle on the game you're watching.
        if (cur != null && prev[cur.id]?.startsWith("in") == true && cur.ended) {
            val b = best(cur.id)
            if (b != null) {
                val (g, _, feeds) = b
                if (mode == "auto") {
                    var stay = false
                    Alerts.post("🏁", Ui.tr("Final · switching to {0} in 10 s").replace("{0}", name(g)), Ui.tr("Press OK to stay"), seconds = 10) { stay = true }
                    delay(10_500)
                    if (!stay && live.current?.key == ch.key) { lastSwitch = System.currentTimeMillis(); live.watchGame(g.title, feeds) }
                } else Alerts.post("🏁", Ui.tr("Final · {0}").replace("{0}", name(cur)), "▶ " + Ui.tr("Press OK to switch to {0}").replace("{0}", name(g)), seconds = 10) {
                    live.watchGame(g.title, feeds)
                }
            } else {
                val clip = withContext(Dispatchers.IO) { runCatching { highlights(cur) }.getOrNull() }
                if (clip != null) Alerts.post("🏁", Ui.tr("Final · {0}").replace("{0}", name(cur)), "🎬 " + Ui.tr("No other games are live. Press OK for highlights"), seconds = 10) { TubeClips.open = clip }
                else Alerts.post("🏁", Ui.tr("Final · {0}").replace("{0}", name(cur)), Ui.tr("No other games are live. Press OK for Sports"), seconds = 10) { Alerts.openSports?.invoke() }
            }
            return
        }

        // 2. Halftime or a blowout, while another game is heating up.
        if (cur == null || !cur.live || System.currentTimeMillis() - lastSwitch < 4 * 60_000L) return
        if (Tentpole.of(cur)) return          // never switch away from a championship (halftime is the show)
        val now = excitement(cur, favs)
        if (!cur.halftime && now >= 25) return
        val (g, score, feeds) = best(cur.id) ?: return
        if (score < 75 || score - now < 30) return
        lastSwitch = System.currentTimeMillis()
        val why = Ui.tr(if (cur.halftime) "Your game is at halftime." else "Your game is one-sided.")
        if (mode == "auto") {
            var stay = false
            Alerts.post("🔁", Ui.tr("Switching to {0} in 5 s").replace("{0}", name(g)), why + " " + Ui.tr("Press OK to stay."), seconds = 6) { stay = true }
            delay(5_500)
            if (!stay && live.current?.key == ch.key) live.watchGame(g.title, feeds)
        } else Alerts.post("🔁", Ui.tr("{0} is heating up").replace("{0}", name(g)), why + " " + Ui.tr("Press OK to switch."), seconds = 10) { live.watchGame(g.title, feeds) }
    }

    // --- Feed check before kickoff ---

    data class Health(val ok: Boolean, val ms: Long, val at: Long)
    /** Feed address -> last check. */
    val health = androidx.compose.runtime.mutableStateMapOf<String, Health>()

    /** Opens the feed, reads a little and closes it (3 s at most). Blocking. */
    fun probe(ch: Channel): Health {
        val t0 = System.currentTimeMillis()
        val ok = runCatching {
            val req = okhttp3.Request.Builder().url(ch.url).header("Range", "bytes=0-65535").build()
            Net.client(4).newBuilder().callTimeout(4, java.util.concurrent.TimeUnit.SECONDS).build().newCall(req).execute().use { r ->
                if (!r.isSuccessful) return@use false
                val buf = ByteArray(4096)
                val n = r.body?.byteStream()?.read(buf) ?: -1
                n > 0 && (!ch.url.contains(".m3u8") || String(buf, 0, n).contains("#EXTM3U"))
            }
        }.getOrDefault(false)
        return Health(ok, System.currentTimeMillis() - t0, System.currentTimeMillis())
    }

    /**
     * Ten minutes before kickoff of your teams' games (and the next few others), checks the two best feeds of each, one
     * at a time, so the first click plays. Only while nothing is playing in TV Hub, so it never takes a stream your
     * provider counts against you mid-watch.
     */
    suspend fun pregameCheck(live: LiveViewModel, favs: List<String>) {
        if (withContext(Dispatchers.Main) { RingDoor.anyPlaying() || SportMix.active }) return
        val now = System.currentTimeMillis()
        val soon = withContext(Dispatchers.IO) { runCatching { Espn.todayCached() }.getOrNull() }?.values?.flatten()?.flatMap { it.second }
            ?.filter { it.state == "pre" && it.start - now in 0..10 * 60_000L }?.distinctBy { it.id }
            ?.sortedBy { if (Tentpole.of(it)) 0 else if (isFavorite(it, favs)) 1 else 2 }?.take(4) ?: return
        for (m in soon) for (ch in withContext(Dispatchers.Default) { rankFeeds(knownChannels(live, m)) }.take(2)) {
            if (health[ch.url]?.let { now - it.at < 20 * 60_000L } == true) continue
            if (withContext(Dispatchers.Main) { RingDoor.anyPlaying() }) return
            health[ch.url] = withContext(Dispatchers.IO) { probe(ch) }
        }
    }

    // --- Highlights and your Plex ---

    /** A finished game's highlights on YouTube: a 3–25 minute video named after both teams. Blocking. */
    fun highlights(m: Espn.Match): TubeVideo? {
        val a = m.away?.nick?.ifEmpty { null } ?: m.away?.name ?: return null
        val h = m.home?.nick?.ifEmpty { null } ?: m.home?.name ?: return null
        val day = java.text.SimpleDateFormat("MMMM d yyyy", java.util.Locale.US).format(java.util.Date(m.start))
        // YouTube Data API (medium-length videos only) with a key, else the keyless search. Saved for a day.
        val vids = TubeClips.search("$a vs $h full game highlights $day", 10, "medium")
        // Both teams in the title, so it's this game and not a preview or a single team's clip.
        fun named(v: TubeVideo) = listOf(a, h).all { v.title.contains(it.substringAfterLast(' '), true) }
        return vids.firstOrNull { !it.isShort && !it.isLive && (it.durationSec == 0L || it.durationSec in 180..1500) && named(it) }
    }

    private val sportTitles = mapOf(
        "Football" to listOf("Premier League", "World Cup", "Wrexham", "Sunderland", "Ted Lasso", "Bend It Like Beckham", "Goal", "Soccer", "FIFA", "Football Club", "Maradona", "Pelé", "Messi", "Ronaldo"),
        "American Football" to listOf("NFL", "Super Bowl", "Hard Knocks", "Quarterback", "Receiver", "Friday Night Lights", "Any Given Sunday", "Remember the Titans",
            "The Blind Side", "Rudy", "Waterboy", "Draft Day", "All or Nothing", "Last Chance U", "30 for 30"),
        "Basketball" to listOf("NBA", "Basketball", "The Last Dance", "Hoosiers", "Space Jam", "Hustle", "Air", "Coach Carter", "He Got Game", "Starting 5", "30 for 30"),
        "Baseball" to listOf("Baseball", "MLB", "World Series", "Moneyball", "Field of Dreams", "A League of Their Own", "42", "Major League", "The Sandlot", "Bull Durham", "Fever Pitch"),
        "Hockey" to listOf("Hockey", "NHL", "Miracle", "Slap Shot", "Mighty Ducks", "Goon", "Stanley Cup"),
        "Fighting" to listOf("UFC", "Boxing", "Rocky", "Creed", "Raging Bull", "Warrior", "Cinderella Man", "The Fighter", "Million Dollar Baby", "Ali", "Tyson", "The Smashing Machine"),
        "Motorsport" to listOf("Formula 1", "Drive to Survive", "F1", "Rush", "Senna", "Ford v Ferrari", "Le Mans", "Grand Prix", "NASCAR", "Days of Thunder", "Talladega", "Gran Turismo"),
        "Golf" to listOf("Golf", "Full Swing", "Tin Cup", "Happy Gilmore", "Caddyshack", "The Legend of Bagger Vance", "The Greatest Game Ever Played", "Masters"),
        "Tennis" to listOf("Tennis", "Break Point", "King Richard", "Challengers", "Battle of the Sexes", "Borg", "Wimbledon"),
    )

    /** Your Plex sports films, documentaries and classic games for a sport (and your teams), from the saved library. */
    suspend fun plexPicks(plex: PlexViewModel, sport: String?, favs: List<String>): List<PlexItem> {
        val words = (favs.map { it.trim() }.filter { it.length >= 3 } + (sport?.let { sportTitles[it] } ?: sportTitles.values.flatten().take(0))).distinct()
        val out = LinkedHashMap<String, PlexItem>()
        for (w in words) {
            val re = Regex("(?i)(^|\\W)" + Regex.escape(w) + "(\\W|$)")
            plex.quickSearch(w).filter { re.containsMatchIn(it.title) && (it.type == "movie" || it.type == "show") }.forEach { i -> i.ratingKey?.let { out.putIfAbsent(it, i) } }
            if (out.size >= 30) break
        }
        return out.values.toList()
    }

    // --- Feeds ---

    private val regions = mapOf("US" to "US", "USA" to "US", "UK" to "UK", "GB" to "UK", "CA" to "CA", "ES" to "ES", "MX" to "MX",
        "FR" to "FR", "DE" to "DE", "IT" to "IT", "PT" to "PT", "BR" to "BR", "AR" to "AR", "AU" to "AU", "IE" to "IE", "NL" to "NL",
        "LAT" to "LATAM", "LATAM" to "LATAM", "IN" to "IN")

    /** What a feed is, from its channel name: quality, frame rate, country, home or away broadcast, language, backup. */
    private val q4k = Regex("\\b(4K|UHD|2160P?)\\b"); private val qFhd = Regex("\\b(FHD|1080P?)\\b")
    private val qHd = Regex("\\b(HD|720P?)\\b"); private val qSd = Regex("\\bSD\\b")
    private val fpsRx = Regex("\\b(60|50)\\s?FPS\\b"); private val hevcRx = Regex("\\b(HEVC|H\\.?265)\\b")
    private val regionRx = Regex("^\\W*([A-Z]{2,5})\\s*[:|\\-]")
    private val homeRx = Regex("\\bHOME\\b"); private val awayRx = Regex("\\bAWAY\\b")
    private val spanishRx = Regex("ESPAÑOL|ESPANOL|SPANISH|\\bESP\\b"); private val backupRx = Regex("\\b(BACKUP|ALT|RAW)\\b")
    private val tagMemo = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
    fun feedTags(name: String): List<String> = tagMemo[name] ?: computeTags(name).also { if (tagMemo.size > 20_000) tagMemo.clear(); tagMemo[name] = it }
    private fun computeTags(name: String): List<String> {
        val n = name.uppercase()
        val out = ArrayList<String>()
        when {
            q4k.containsMatchIn(n) -> out += "4K"
            qFhd.containsMatchIn(n) -> out += "FHD"
            qHd.containsMatchIn(n) -> out += "HD"
            qSd.containsMatchIn(n) -> out += "SD"
        }
        if (fpsRx.containsMatchIn(n)) out += "60 FPS"
        if (hevcRx.containsMatchIn(n)) out += "HEVC"
        regionRx.find(n)?.groupValues?.get(1)?.let { regions[it] }?.let { out += it }
        if (homeRx.containsMatchIn(n)) out += "Home feed"
        if (awayRx.containsMatchIn(n)) out += "Away feed"
        if (spanishRx.containsMatchIn(n)) out += "Español"
        if (backupRx.containsMatchIn(n)) out += "Backup"
        return out.distinct()
    }

    /** Best feed first: 4K, then FHD, HD, the rest; backups last; a feed that failed its check before kickoff after those. Checked feeds lead their rank. */
    fun rankFeeds(chs: List<Channel>): List<Channel> = chs.withIndex().sortedWith(compareBy({ (_, c) ->
        val t = feedTags(c.name)
        (if ("Backup" in t) 10 else 0) + (if (health[c.url]?.ok == false) 20 else 0) + when { "4K" in t -> 0; "FHD" in t -> 1; "HD" in t -> 2; "SD" in t -> 4; else -> 3 }
    }, { (_, c) -> if (health[c.url]?.ok == true) 0 else 1 }, { it.index })).map { it.value }
}

/** Little labels on a feed: 4K, 60 FPS, UK, Home feed... and ✓ Checked / ✗ Down from the check before kickoff. */
@Composable
fun FeedTags(name: String, url: String? = null) {
    val h = url?.let { SportsCenter.health[it] }
    val tags = SportsCenter.feedTags(name) + listOfNotNull(h?.let { if (it.ok) Ui.tr("✓ Checked") else Ui.tr("✗ Down") })
    if (tags.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        tags.forEach { t ->
            Text(t, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(when { t == "4K" -> Color(0xFF6A1B9A); t.startsWith("✓") -> Color(0xFF2E7D32); t.startsWith("✗") -> Color(0xFFC62828); else -> Color(0x55FFFFFF) })
                    .padding(horizontal = 5.dp, vertical = 1.dp))
        }
    }
}

/** "Live & Marquee": the big matchup cards across the top of Sports. */
@Composable
fun MarqueeRow(games: List<Espn.Match>, card: @Composable (Espn.Match) -> Unit) {
    if (games.isEmpty()) return
    Column(Modifier.padding(top = 4.dp, bottom = 6.dp)) {
        Text("Live & Marquee", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 20.dp, bottom = 8.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(games.distinctBy { it.id }, key = { it.id }) { m -> Box(Modifier.width(420.dp)) { card(m) } }
        }
    }
}
