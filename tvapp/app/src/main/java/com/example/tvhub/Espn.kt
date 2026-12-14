package com.example.tvhub

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Sports schedules and scores from ESPN's public scoreboard feed (no key needed; it's what ESPN's own
 * site uses, so it isn't an official, documented API and could change).
 */
object Espn {
    data class League(val name: String, val path: String, val extra: String = "")
    data class Sport(val name: String, val emoji: String, val leagues: List<League>)

    val SPORTS = listOf(
        Sport("Football", "⚽", listOf(
            League("Premier League", "soccer/eng.1"), League("MLS", "soccer/usa.1"), League("Champions League", "soccer/uefa.champions"),
            League("La Liga", "soccer/esp.1"), League("Serie A", "soccer/ita.1"), League("Bundesliga", "soccer/ger.1"),
            League("Ligue 1", "soccer/fra.1"), League("Liga MX", "soccer/mex.1"), League("Europa League", "soccer/uefa.europa"),
            League("FA Cup", "soccer/eng.fa"), League("NWSL", "soccer/usa.nwsl"),
            League("Conference League", "soccer/uefa.europa.conf"), League("Championship", "soccer/eng.2"),
            League("Carabao Cup", "soccer/eng.league_cup"), League("Eredivisie", "soccer/ned.1"), League("Primeira Liga", "soccer/por.1"),
            League("Scottish Premiership", "soccer/sco.1"), League("Saudi Pro League", "soccer/ksa.1"), League("Brasileirão", "soccer/bra.1"),
            League("Argentina", "soccer/arg.1"), League("Copa Libertadores", "soccer/conmebol.libertadores"),
            League("Club World Cup", "soccer/fifa.cwc"), League("Friendlies", "soccer/fifa.friendly"),
            League("World Cup Qualifying", "soccer/fifa.worldq.uefa"), League("Liga MX Femenil", "soccer/mex.w.1"),
        )),
        Sport("American Football", "🏈", listOf(
            League("NFL", "football/nfl"), League("College Football", "football/college-football", "&groups=80&limit=400"),
            League("College Football (FCS)", "football/college-football", "&groups=81&limit=400"),
            League("CFL", "football/cfl"), League("UFL", "football/ufl"),
        )),
        Sport("Basketball", "🏀", listOf(
            League("NBA", "basketball/nba"), League("WNBA", "basketball/wnba"),
            League("NCAA Men", "basketball/mens-college-basketball", "&groups=50&limit=400"),
            League("NCAA Women", "basketball/womens-college-basketball", "&groups=50&limit=400"),
            League("G League", "basketball/nba-development"),
        )),
        Sport("Baseball", "⚾", listOf(League("MLB", "baseball/mlb"), League("College Baseball", "baseball/college-baseball", "&limit=400"))),
        Sport("Hockey", "🏒", listOf(League("NHL", "hockey/nhl"), League("College Hockey", "hockey/mens-college-hockey", "&limit=200"))),
        Sport("Fighting", "🥊", listOf(League("UFC", "mma/ufc"), League("PFL", "mma/pfl"))),
        Sport("Motorsport", "🏎️", listOf(League("Formula 1", "racing/f1"), League("NASCAR", "racing/nascar-premier"), League("IndyCar", "racing/irl"))),
        Sport("Rugby", "🏉", listOf(League("Six Nations", "rugby/180659"), League("Rugby Championship", "rugby/244293"), League("Premiership Rugby", "rugby/267979"), League("Top 14", "rugby/270559"))),
        Sport("Volleyball", "🏐", listOf(League("NCAA Women's Volleyball", "volleyball/womens-college-volleyball", "&limit=300"))),
        Sport("Golf", "⛳", listOf(League("PGA Tour", "golf/pga"), League("LPGA", "golf/lpga"))),
        Sport("Tennis", "🎾", listOf(League("ATP", "tennis/atp"), League("WTA", "tennis/wta"))),
    )

    /** [color]: the team colour as hex ("002244"); [short]: "KC", [nick]: "Chiefs". */
    data class Team(val name: String, val logo: String?, val score: String?, val color: String? = null, val short: String = "", val nick: String = "")

    data class Match(
        val id: String,
        val league: String,
        val title: String,           // "Pittsburgh Steelers vs Denver Broncos" (or the event name)
        val start: Long,
        val state: String,           // pre, in, post
        val status: String,          // "Final", "Q3 5:12", "7:00 PM"...
        val away: Team?,
        val home: Team?,
        val channels: List<String>,  // TV networks / streaming services
        val path: String = "",       // league path, for the play-by-play
        val note: String = "",       // venue or headline
        val period: Int = 0,         // quarter, period, half or inning (live games)
        val clock: Double = -1.0,    // seconds left in the period (seconds played, for soccer)
        val lastPlay: String = "",   // the latest play ("Mahomes pass short right to Kelce for 14 yds")
        val situation: String = "",  // "3rd & 7 at KC 28", "Bases loaded, 3-2", "Power play"
        val homeWin: Double = -1.0,  // home team's chance to win, 0..1 (-1: unknown)
        val leverage: Int = 0,       // extra drama right now: red zone, bases loaded, full count, power play
        val odds: String = "",       // "LAL -4.5 · O/U 228.5"
        val favorite: String = "",   // the betting favourite's abbreviation ("LAL")
        val leaders: List<String> = emptyList(),   // "Passing · P. Mahomes · 245 YDS, 2 TD"
        val halftime: Boolean = false,
    ) {
        val live: Boolean get() = state == "in"
        val ended: Boolean get() = state == "post"
    }

    private fun get(url: String): String {
        // Past days and team lists rarely change; today's scores are kept 20 seconds.
        val ttl = when {
            "/teams?" in url -> 7 * 86_400_000L
            "/schedule" in url -> 3_600_000L
            "/standings" in url -> 3_600_000L
            Regex("dates=(\\d{8})").find(url)?.groupValues?.get(1)?.let { it < java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date(System.currentTimeMillis() - 86_400_000L)) } == true -> 30L * 86_400_000L
            else -> 20_000L
        }
        return MetaDb.cached("espn:$url", ttl) { fetch(url) }
    }

    /** Leagues ESPN said don't exist (HTTP 4xx): not asked again until the app restarts. */
    private val dead = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun fetch(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 12_000
        c.readTimeout = 20_000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 TVHub")
        val code = c.responseCode
        if (code in 400..499) {
            Regex("/sports/([^/]+/[^/]+)/").find(url)?.groupValues?.get(1)?.let { dead += it }
            throw java.io.IOException("ESPN returned HTTP $code")
        }
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    private val notNumberRx = Regex("[^0-9.\\-]")
    private fun parseTime(iso: String): Long = try {
        val f = java.text.SimpleDateFormat(if (iso.length > 17) "yyyy-MM-dd'T'HH:mm:ss" else "yyyy-MM-dd'T'HH:mm", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        f.parse(iso.removeSuffix("Z").take(19))?.time ?: 0
    } catch (_: Exception) { 0 }

    /** One league's games on a day (yyyyMMdd, US Eastern days as ESPN counts them). */
    fun scoreboard(league: League, day: String): List<Match> {
        if (league.path in dead) return emptyList()
        val o = JSONObject(get("https://site.api.espn.com/apis/site/v2/sports/${league.path}/scoreboard?dates=$day${league.extra}"))
        val events = o.optJSONArray("events") ?: return emptyList()
        return (0 until events.length()).mapNotNull { i ->
            val e = events.optJSONObject(i) ?: return@mapNotNull null
            val comp = e.optJSONArray("competitions")?.optJSONObject(0)
            val st = comp?.optJSONObject("status") ?: e.optJSONObject("status")
            val type = st?.optJSONObject("type")
            val teams = comp?.optJSONArray("competitors")
            var home: Team? = null
            var away: Team? = null
            if (teams != null && teams.length() == 2) {
                for (k in 0 until 2) {
                    val c = teams.optJSONObject(k) ?: continue
                    val t = c.optJSONObject("team") ?: c.optJSONObject("athlete")
                    val team = Team(t?.optString("displayName").orEmpty().ifEmpty { t?.optString("fullName").orEmpty() },
                        t?.optString("logo")?.ifEmpty { null } ?: t?.optJSONObject("flag")?.optString("href"),
                        c.optString("score").ifEmpty { null }, t?.optString("color")?.ifEmpty { null },
                        t?.optString("abbreviation").orEmpty(), t?.optString("shortDisplayName").orEmpty().ifEmpty { t?.optString("name").orEmpty() })
                    if (c.optString("homeAway") == "home") home = team else away = team
                }
            }
            val nets = LinkedHashSet<String>()
            comp?.optJSONArray("broadcasts")?.let { b ->
                for (k in 0 until b.length()) b.optJSONObject(k)?.optJSONArray("names")?.let { n -> for (m in 0 until n.length()) nets += n.optString(m) }
            }
            comp?.optJSONArray("geoBroadcasts")?.let { b ->
                for (k in 0 until b.length()) b.optJSONObject(k)?.optJSONObject("media")?.optString("shortName")?.takeIf { it.isNotEmpty() }?.let { nets += it }
            }
            val title = if (home != null && away != null) "${away.name} vs ${home.name}" else e.optString("name")
            val note = comp?.optJSONArray("headlines")?.optJSONObject(0)?.optString("shortLinkText")?.ifEmpty { null }
                ?: comp?.optJSONArray("notes")?.optJSONObject(0)?.optString("headline")?.ifEmpty { null }
                ?: comp?.optJSONObject("venue")?.optString("fullName").orEmpty()
            // Live situation: last play, down & distance or runners and count, win probability.
            val sit = comp?.optJSONObject("situation")
            val last = sit?.optJSONObject("lastPlay")
            val parts = ArrayList<String>()
            var lev = 0
            sit?.optString("downDistanceText")?.takeIf { it.isNotEmpty() }?.let { parts += it }
            if (sit?.optBoolean("isRedZone") == true) { lev += 20; parts += "Red zone" }
            val on = listOf("onFirst", "onSecond", "onThird").count { sit?.optBoolean(it) == true }
            if (on == 3) { lev += 20; parts += "Bases loaded" } else if (on > 0) parts += if (on == 2) "2 on" else "Runner on"
            if (sit != null && sit.has("balls")) {
                val b = sit.optInt("balls"); val k = sit.optInt("strikes")
                if (b == 3 && k == 2) lev += 15
                parts += "$b-$k, ${sit.optInt("outs")} out"
            }
            if (sit?.optBoolean("isPowerPlay") == true || last?.optJSONObject("type")?.optString("text")?.contains("Power Play", true) == true) { lev += 10; parts += "Power play" }
            val prob = last?.optJSONObject("probability")?.optDouble("homeWinPercentage", -1.0) ?: -1.0
            // Pregame line, and leaders (team-level for basketball and hockey, game-level for football).
            val oddsO = comp?.optJSONArray("odds")?.optJSONObject(0)
            val details = oddsO?.optString("details").orEmpty()
            val ou = oddsO?.optDouble("overUnder", 0.0)?.takeIf { it > 0 }
            val odds = listOfNotNull(details.ifEmpty { null }, ou?.let { "O/U " + (if (it % 1.0 == 0.0) it.toInt().toString() else it.toString()) }).joinToString(" · ")
            val fav = Regex("^([A-Z]{2,5})\\s*-").find(details)?.groupValues?.get(1).orEmpty()
            val leaders = ArrayList<String>()
            fun readLeaders(a: org.json.JSONArray?, team: String) {
                if (a == null) return
                for (k in 0 until minOf(a.length(), 3)) a.optJSONObject(k)?.let { cat ->
                    val top = cat.optJSONArray("leaders")?.optJSONObject(0) ?: return@let
                    val who = top.optJSONObject("athlete")?.optString("shortName").orEmpty().ifEmpty { top.optJSONObject("athlete")?.optString("displayName").orEmpty() }
                    if (who.isNotEmpty()) leaders += listOf(cat.optString("shortDisplayName").ifEmpty { cat.optString("displayName") }, who + (if (team.isNotEmpty()) " ($team)" else ""), top.optString("displayValue"))
                        .filter { it.isNotEmpty() }.joinToString(" · ")
                }
            }
            readLeaders(comp?.optJSONArray("leaders"), "")
            if (leaders.isEmpty()) teams?.let { t -> for (k in 0 until t.length()) t.optJSONObject(k)?.let { c ->
                readLeaders(c.optJSONArray("leaders"), c.optJSONObject("team")?.optString("abbreviation").orEmpty()) } }
            Match(e.optString("id"), league.name, title, parseTime(e.optString("date")), type?.optString("state") ?: "pre",
                type?.optString("shortDetail").orEmpty(), away, home, nets.filter { it.isNotBlank() }, league.path, note,
                st?.optInt("period") ?: 0, st?.optDouble("clock", -1.0) ?: -1.0,
                lastPlay = last?.optString("text").orEmpty(), situation = parts.joinToString(" · "), homeWin = prob, leverage = lev,
                odds = odds, favorite = fav, leaders = leaders.take(6),
                halftime = type?.optString("name") == "STATUS_HALFTIME" || type?.optString("shortDetail").orEmpty().startsWith("Half", true))
        }.sortedBy { it.start }
    }

    /** Every league of a sport on a day: league -> games (leagues without games left out). */
    fun sportDay(sport: Sport, day: String): List<Pair<League, List<Match>>> {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val futures = sport.leagues.map { l -> l to pool.submit<List<Match>> { runCatching { scoreboard(l, day) }.getOrDefault(emptyList()) } }
            return futures.map { (l, f) -> l to f.get() }.filter { it.second.isNotEmpty() }
        } finally {
            pool.shutdown()
        }
    }

    @Volatile private var todayCache: Pair<Long, Map<Sport, List<Pair<League, List<Match>>>>>? = null
    /** [today] for now, kept a minute. */
    fun todayCached(): Map<Sport, List<Pair<League, List<Match>>>> {
        todayCache?.let { (at, m) -> if (System.currentTimeMillis() - at < 60_000L) return m }
        val day = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
        return today(day).also { todayCache = System.currentTimeMillis() to it }
    }

    /** Every sport today (for the Live now menu and live counts on the sport pills). */
    fun today(day: String): Map<Sport, List<Pair<League, List<Match>>>> {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val f = SPORTS.flatMap { s -> s.leagues.map { l -> Triple(s, l, pool.submit<List<Match>> { runCatching { scoreboard(l, day) }.getOrDefault(emptyList()) }) } }
            return f.map { (s, l, x) -> Triple(s, l, x.get()) }.filter { it.third.isNotEmpty() }.groupBy({ it.first }, { it.second to it.third })
        } finally { pool.shutdown() }
    }

    /** One group of a league table ("AFC East", "Eastern Conference", or the whole league). */
    data class Table(val name: String, val headers: List<String>, val rows: List<Pair<Team, List<String>>>)

    /** The league's standings (kept an hour). Columns depend on the sport: points for soccer and hockey, win % and games behind for the rest. */
    fun standings(league: League): List<Table> {
        val o = JSONObject(get("https://site.api.espn.com/apis/v2/sports/${league.path}/standings?schedule=standings"))
        val sport = league.path.substringBefore('/')
        val want = when (sport) {
            "soccer" -> listOf("gamesPlayed", "wins", "ties", "losses", "pointDifferential", "points")
            "hockey" -> listOf("gamesPlayed", "wins", "losses", "otLosses", "points")
            "football" -> listOf("wins", "losses", "ties", "winPercent", "pointDifferential")
            else -> listOf("wins", "losses", "winPercent", "gamesBehind", "streak")
        }
        val out = ArrayList<Table>()
        fun read(node: JSONObject) {
            val entries = node.optJSONObject("standings")?.optJSONArray("entries")
            if (entries != null && entries.length() > 0) {
                var headers = want.map { it }
                val rows = (0 until entries.length()).mapNotNull { i ->
                    val e = entries.optJSONObject(i) ?: return@mapNotNull null
                    val t = e.optJSONObject("team") ?: return@mapNotNull null
                    val stats = e.optJSONArray("stats")
                    val byName = HashMap<String, Pair<String, String>>()
                    if (stats != null) for (k in 0 until stats.length()) stats.optJSONObject(k)?.let { st ->
                        byName[st.optString("name")] = st.optString("abbreviation").ifEmpty { st.optString("shortDisplayName") } to st.optString("displayValue")
                    }
                    headers = want.map { byName[it]?.first?.ifEmpty { null } ?: it.take(3).uppercase() }
                    Team(t.optString("displayName"), t.optJSONArray("logos")?.optJSONObject(0)?.optString("href"), null, null,
                        t.optString("abbreviation"), t.optString("shortDisplayName")) to want.map { byName[it]?.second ?: "" }
                }
                // Best first: points, then wins.
                val pi = want.indexOf("points").takeIf { it >= 0 } ?: want.indexOf("winPercent").takeIf { it >= 0 } ?: want.indexOf("wins")
                out += Table(node.optString("name").ifEmpty { league.name }, headers,
                    rows.sortedByDescending { it.second.getOrNull(pi)?.replace(notNumberRx, "")?.toDoubleOrNull() ?: 0.0 })
            }
            node.optJSONArray("children")?.let { c -> for (i in 0 until c.length()) c.optJSONObject(i)?.let { read(it) } }
        }
        read(o)
        return out
    }

    /**
     * A game's latest plays and leaders (for "what did I miss?"): the last [n] plays with the clock, newest last.
     */
    fun recap(m: Match, n: Int = 25): String {
        if (m.path.isEmpty()) return ""
        val o = JSONObject(get("https://site.api.espn.com/apis/site/v2/sports/${m.path}/summary?event=${m.id}"))
        val out = StringBuilder()
        // Scoring plays (football and others), then the latest plays.
        o.optJSONArray("scoringPlays")?.let { a ->
            if (a.length() > 0) out.append("Scoring plays:\n")
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { p ->
                out.append("- Q").append(p.optJSONObject("period")?.optInt("number") ?: 0).append(' ').append(p.optJSONObject("clock")?.optString("displayValue").orEmpty())
                    .append(" ").append(p.optJSONObject("team")?.optString("abbreviation").orEmpty()).append(": ").append(p.optString("text"))
                    .append(" (").append(p.optInt("awayScore")).append('-').append(p.optInt("homeScore")).append(")\n")
            }
        }
        val plays = o.optJSONArray("plays")
        if (plays != null && plays.length() > 0) {
            out.append("Latest plays:\n")
            for (i in maxOf(0, plays.length() - n) until plays.length()) plays.optJSONObject(i)?.let { p ->
                out.append("- ").append(p.optJSONObject("period")?.optString("displayValue").orEmpty()).append(' ')
                    .append(p.optJSONObject("clock")?.optString("displayValue").orEmpty()).append(": ").append(p.optString("text")).append('\n')
            }
        } else o.optJSONObject("drives")?.let { d ->
            // Football: drives → plays.
            val prev = d.optJSONArray("previous") ?: return@let
            out.append("Recent drives:\n")
            for (i in maxOf(0, prev.length() - 4) until prev.length()) prev.optJSONObject(i)?.let { dr ->
                out.append("Drive (").append(dr.optJSONObject("team")?.optString("abbreviation").orEmpty()).append("): ").append(dr.optString("description"))
                    .append(" — ").append(dr.optString("displayResult")).append('\n')
                dr.optJSONArray("plays")?.let { ps -> for (k in maxOf(0, ps.length() - 6) until ps.length()) ps.optJSONObject(k)?.let { p ->
                    out.append("  - ").append(p.optString("text")).append('\n') } }
            }
        }
        o.optJSONObject("drives")?.let { d -> d.optJSONObject("current")?.let { c ->
            out.append("Current drive: ").append(c.optJSONObject("team")?.optString("abbreviation").orEmpty()).append(' ').append(c.optString("description")).append('\n') } }
        return out.toString().take(6000)
    }

    // ---- Followed teams (Home > Sports > Followed Sport Teams) ----
    data class TeamInfo(val league: String, val path: String, val id: String, val name: String, val logo: String?, val color: String? = null) {
        fun encode() = listOf(league, path, id, name, logo.orEmpty(), color.orEmpty()).joinToString("|")
        companion object {
            fun decode(s: String): TeamInfo? = s.split("|").takeIf { it.size >= 4 }?.let { TeamInfo(it[0], it[1], it[2], it[3], it.getOrNull(4)?.ifEmpty { null }, it.getOrNull(5)?.ifEmpty { null }) }
        }
    }

    /** Every team in a league (for the "Follow a Team" list). */
    fun teams(league: League): List<TeamInfo> {
        val o = JSONObject(get("https://site.api.espn.com/apis/site/v2/sports/${league.path}/teams?limit=500"))
        val arr = o.optJSONArray("sports")?.optJSONObject(0)?.optJSONArray("leagues")?.optJSONObject(0)?.optJSONArray("teams") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optJSONObject("team") }.map { t ->
            TeamInfo(league.name, league.path, t.optString("id"), t.optString("displayName"),
                t.optJSONArray("logos")?.optJSONObject(0)?.optString("href"), t.optString("color").ifEmpty { null })
        }.sortedBy { it.name }
    }

    /** A team's next game (or the one being played now), from its schedule. */
    fun nextGame(t: TeamInfo): Match? {
        val o = JSONObject(get("https://site.api.espn.com/apis/site/v2/sports/${t.path}/teams/${t.id}/schedule"))
        val events = o.optJSONArray("events") ?: return null
        val now = System.currentTimeMillis()
        val all = (0 until events.length()).mapNotNull { events.optJSONObject(it) }.map { e ->
            val comp = e.optJSONArray("competitions")?.optJSONObject(0)
            val type = comp?.optJSONObject("status")?.optJSONObject("type")
            val nets = LinkedHashSet<String>()
            comp?.optJSONArray("broadcasts")?.let { b ->
                for (k in 0 until b.length()) b.optJSONObject(k)?.optJSONObject("media")?.optString("shortName")?.takeIf { it.isNotEmpty() }?.let { nets += it }
            }
            Match(e.optString("id"), t.league, e.optString("name"), parseTime(e.optString("date")), type?.optString("state") ?: "pre",
                type?.optString("shortDetail").orEmpty(), null, null, nets.toList())
        }
        return all.firstOrNull { it.live } ?: all.filter { it.start > now - 3 * 3_600_000L && !it.ended }.minByOrNull { it.start }
    }
}
