package com.example.tvhub

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * TheSportsDB v2 (premium key, sent in the X-API-KEY header). Everything the Sports section uses from it: TV listings,
 * live scores for every sport, match centre (timeline, stats, lineups, highlights) and your teams' next and last games.
 *
 * Answers are cached; at most 90 calls a minute (the premium limit is 100), and an HTTP 429 pauses calls for a minute.
 */
object SportsDb {
    private const val BASE = "https://www.thesportsdb.com/api/v2/json"

    /** Your key from Settings › Sports, else the one built in (Actions secret THESPORTSDB_API_KEY). */
    val key: String get() = Opt.prefs()?.getString("sportsdb_key", "")?.trim().orEmpty().ifEmpty { BuiltInKeys.sportsdb }
    val on: Boolean get() = key.isNotEmpty()

    /** The last problem TheSportsDB reported ("Invalid Premium API key"...), for Settings. Null when calls work. */
    @Volatile var lastError: String? = null
        private set

    /** Calls that worked since the app started, and when the last one did (shown in Sports and Settings). */
    @Volatile var okCalls = 0
        private set
    @Volatile var lastOkAt = 0L
        private set

    /** One line for the Sports header: "TheSportsDB ✓ 12 live · 40 TV listings", or the problem. */
    fun statusLine(live: Int, listings: Int): String? = when {
        !on -> null
        lastError != null && okCalls == 0 -> Ui.tr("TheSportsDB: {0}", lastError.orEmpty())
        okCalls == 0 -> Ui.tr("TheSportsDB: connecting…")
        else -> Ui.tr("TheSportsDB ✓ {0} live · {1} TV listings today", live, listings)
    }

    /** Settings › Test key: makes real calls now and says what came back. */
    fun test(): String {
        if (!on) return Ui.tr("Add a key first.")
        cache.keys.removeIf { it.startsWith("/livescore") || it.startsWith("/filter/tv") }
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val live = liveAll().size
        val tv = tvDay(day).size
        val err = lastError
        return if (err != null && live == 0 && tv == 0) Ui.tr("Not working: {0}", err)
        else Ui.tr("Working ✓ {0} live games worldwide right now, {1} TV listings today.", live, tv)
    }

    private val cache = ConcurrentHashMap<String, Pair<Long, String>>()
    /** Lookups TheSportsDB said no to (404 and the like): not asked again for 10 minutes (each try used one of the 90 a minute). */
    private val refused = ConcurrentHashMap<String, Long>()
    private val calls = ArrayDeque<Long>()
    @Volatile private var pausedUntil = 0L

    private fun slot(): Boolean = synchronized(calls) {
        val now = System.currentTimeMillis()
        if (now < pausedUntil) return false
        while (calls.isNotEmpty() && now - calls.first() > 60_000) calls.removeFirst()
        if (calls.size >= 90) return false
        calls.addLast(now); true
    }

    /** One call's JSON, cached for [ttlMs]. Null without a key, over the limit, or on an error. */
    private fun call(path: String, ttlMs: Long): JSONObject? {
        val k = key.ifEmpty { return null }
        cache[path]?.let { (at, body) -> if (System.currentTimeMillis() - at < ttlMs) return runCatching { JSONObject(body) }.getOrNull() }
        refused[path]?.let { if (System.currentTimeMillis() - it < 10 * 60_000L) return null else refused.remove(path) }
        if (!slot()) return cache[path]?.second?.let { runCatching { JSONObject(it) }.getOrNull() }
        return try {
            val c = URL(BASE + path).openConnection() as HttpURLConnection
            c.connectTimeout = 12_000
            c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", "TVHub")
            c.setRequestProperty("X-API-KEY", k)
            val code = c.responseCode
            if (code == 429) { pausedUntil = System.currentTimeMillis() + 60_000; lastError = "Too many requests: paused for a minute"; return null }
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                if (code in 400..499 && code != 401 && code != 403) { if (refused.size > 2000) refused.clear(); refused[path] = System.currentTimeMillis() }
                lastError = runCatching { JSONObject(body).optString("Message") }.getOrNull()?.ifEmpty { null } ?: "HTTP $code"
                return null
            }
            lastError = null
            okCalls++
            lastOkAt = System.currentTimeMillis()
            if (cache.size > 1500) cache.entries.removeIf { System.currentTimeMillis() - it.value.first > 6 * 3_600_000L }   // kept from growing all day
            cache[path] = System.currentTimeMillis() to body
            JSONObject(body)
        } catch (e: Exception) {
            lastError = e.message; null
        }
    }

    private fun list(path: String, wrapper: String, ttlMs: Long): List<JSONObject> {
        val o = call(path, ttlMs) ?: return emptyList()
        val a: JSONArray = o.optJSONArray(wrapper) ?: o.keys().asSequence().mapNotNull { o.optJSONArray(it) }.firstOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }

    private fun seg(s: String) = URLEncoder.encode(s.trim().replace(' ', '_'), "UTF-8")
    private fun JSONObject.s(k: String): String = optString(k).takeIf { it.isNotEmpty() && it != "null" }.orEmpty()
    private fun img(u: String, size: String = "medium"): String? = u.ifEmpty { null }?.let { if (it.endsWith("/$size")) it else "$it/$size" }

    // --- Data ---

    data class Event(
        val id: String, val title: String, val sport: String, val league: String, val leagueBadge: String?,
        val home: String, val away: String, val homeBadge: String?, val awayBadge: String?,
        val homeScore: String, val awayScore: String, val start: Long, val status: String,
        val venue: String, val thumb: String?, val video: String, val description: String,
    ) {
        val played get() = homeScore.isNotEmpty() && awayScore.isNotEmpty()
    }

    data class Live(
        val eventId: String, val sport: String, val league: String, val home: String, val away: String,
        val homeBadge: String?, val awayBadge: String?, val homeScore: String, val awayScore: String,
        val status: String, val progress: String,
    )

    data class Moment(val minute: String, val kind: String, val detail: String, val player: String, val assist: String, val home: Boolean)
    data class Stat(val name: String, val home: String, val away: String)
    data class Player(val name: String, val position: String, val number: String, val home: Boolean, val sub: Boolean)
    data class Team(val id: String, val name: String, val badge: String?, val league: String, val sport: String,
                    val stadium: String? = null, val fanart: String? = null)

    private fun event(e: JSONObject): Event? {
        val title = e.s("strEvent").ifEmpty { return null }
        val stamp = e.s("strTimestamp").ifEmpty { e.s("dateEvent") + "T" + e.s("strTime").ifEmpty { "00:00:00" } }
        return Event(e.s("idEvent"), title, e.s("strSport"), e.s("strLeague"), img(e.s("strLeagueBadge"), "small"),
            e.s("strHomeTeam"), e.s("strAwayTeam"), img(e.s("strHomeTeamBadge"), "small"), img(e.s("strAwayTeamBadge"), "small"),
            e.s("intHomeScore"), e.s("intAwayScore"), utc(stamp) ?: 0L, e.s("strStatus"), e.s("strVenue"),
            img(e.s("strThumb").ifEmpty { e.s("strPoster") }), e.s("strVideo"), e.s("strDescriptionEN"))
    }

    fun utc(s: String): Long? = try {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        f.parse(s.take(19))?.time
    } catch (_: Exception) { null }

    // --- Calls ---

    /** Every TV listing for a day (all countries), raw rows as Sports.fromListings reads them. */
    fun tvDay(date: String): List<JSONObject> = list("/filter/tv/day/$date", "filter", 30 * 60_000L)

    /** A scheduled event from the day's TV listings: what it is and when it starts (for matching event channels). */
    data class DayEvent(val id: String, val title: String, val sport: String, val league: String, val start: Long, val poster: String?)

    /** Every event on TV yesterday, today and tomorrow (all countries), one row per event. Blocking; cached 30 minutes. */
    fun dayEvents(now: Long = System.currentTimeMillis()): List<DayEvent> {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        return listOf(-1, 0, 1).flatMap { d -> runCatching { tvDay(f.format(java.util.Date(now + d * 86_400_000L))) }.getOrDefault(emptyList()) }
            .mapNotNull { e ->
                val title = e.s("strEvent").ifEmpty { return@mapNotNull null }
                val stamp = e.s("strTimestamp").ifEmpty { e.s("strTimeStamp") }.ifEmpty { e.s("dateEvent") + "T" + e.s("strTime").ifEmpty { "00:00:00" } }
                DayEvent(e.s("idEvent").ifEmpty { title }, title, e.s("strSport"), e.s("strLeague"), utc(stamp) ?: return@mapNotNull null,
                    img(e.s("strEventPoster").ifEmpty { e.s("strEventThumb") }.ifEmpty { e.s("strThumb") }))
            }.distinctBy { it.id }
    }

    /** Live scores for every sport TheSportsDB follows (soccer, rugby, cricket, motorsport...). */
    fun liveAll(): List<Live> = list("/livescore/all", "livescore", 60_000L).mapNotNull { e ->
        val home = e.s("strHomeTeam").ifEmpty { return@mapNotNull null }
        Live(e.s("idEvent"), e.s("strSport"), e.s("strLeague"), home, e.s("strAwayTeam"),
            img(e.s("strHomeTeamBadge"), "small"), img(e.s("strAwayTeamBadge"), "small"),
            e.s("intHomeScore"), e.s("intAwayScore"), e.s("strStatus"), e.s("strProgress"))
    }

    fun lookup(id: String): Event? = list("/lookup/event/$id", "lookup", 5 * 60_000L).firstOrNull()?.let(::event)

    fun timeline(id: String): List<Moment> = list("/lookup/event_timeline/$id", "lookup", 2 * 60_000L).map { e ->
        Moment(e.s("intTime"), e.s("strTimeline"), e.s("strTimelineDetail"), e.s("strPlayer"), e.s("strAssist"), e.s("strHome") == "Yes")
    }.sortedBy { it.minute.filter(Char::isDigit).toIntOrNull() ?: 0 }

    fun stats(id: String): List<Stat> = list("/lookup/event_stats/$id", "lookup", 2 * 60_000L).mapNotNull { e ->
        Stat(e.s("strStat").ifEmpty { return@mapNotNull null }, e.s("intHome"), e.s("intAway"))
    }

    fun lineup(id: String): List<Player> = list("/lookup/event_lineup/$id", "lookup", 30 * 60_000L).mapNotNull { e ->
        Player(e.s("strPlayer").ifEmpty { return@mapNotNull null }, e.s("strPositionShort").ifEmpty { e.s("strPosition") },
            e.s("intSquadNumber"), e.s("strHome") == "Yes", e.s("strSubstitute") == "Yes")
    }

    /** The official highlights video (usually YouTube), or empty. */
    fun highlightsUrl(id: String): String =
        list("/lookup/event_highlights/$id", "lookup", 30 * 60_000L).firstNotNullOfOrNull { it.s("strVideo").ifEmpty { null } }
            ?: lookup(id)?.video.orEmpty()

    private val teamIds = java.util.Collections.synchronizedMap(HashMap<String, Team?>())

    fun searchTeam(name: String): Team? {
        val n = name.trim().lowercase().ifEmpty { return null }
        if (teamIds.containsKey(n)) return teamIds[n]
        val t = list("/search/team/${seg(name)}", "search", 24 * 3_600_000L).firstOrNull()?.let { e ->
            Team(e.s("idTeam"), e.s("strTeam"), img(e.s("strBadge"), "small"), e.s("strLeague"), e.s("strSport"),
                e.s("strStadiumThumb").ifEmpty { null }, e.s("strFanart1").ifEmpty { null })
        }?.takeIf { it.id.isNotEmpty() }
        teamIds[n] = t
        return t
    }

    /** The broadcasters TheSportsDB lists for one event ("ESPN", "Sky Sports Main Event"), cached 6 hours. */
    fun eventTv(id: String): List<String> = list("/lookup/event_tv/$id", "lookup", 6 * 3_600_000L)
        .mapNotNull { it.s("strChannel").ifEmpty { null } }.distinct()

    /** Events by name (fight cards, wrestling shows): poster, backdrop (fanart, thumb or banner) and description. */
    /** The newest matching event's id (for its official highlights). */
    fun eventIdByName(name: String): String? =
        list("/search/event/${seg(name)}", "search", 24 * 3_600_000L).firstNotNullOfOrNull { it.s("idEvent").ifEmpty { null } }

    fun searchEvents(name: String): List<Triple<String?, String?, String>> =
        list("/search/event/${seg(name)}", "search", 24 * 3_600_000L).map { e ->
            Triple(e.s("strPoster").ifEmpty { null }, (e.s("strFanart").ifEmpty { e.s("strThumb") }.ifEmpty { e.s("strBanner") }).ifEmpty { null },
                e.s("strDescriptionEN"))
        }

    fun nextGames(teamId: String): List<Event> = list("/schedule/next/team/$teamId", "schedule", 30 * 60_000L).mapNotNull(::event)
    fun lastGames(teamId: String): List<Event> = list("/schedule/previous/team/$teamId", "schedule", 30 * 60_000L).mapNotNull(::event)

    /** TheSportsDB's id for an ESPN game: looked up through the home team's recent and upcoming games. */
    fun findEvent(m: Espn.Match): Event? {
        val home = m.home ?: return null
        val away = m.away ?: return null
        val team = searchTeam(home.name) ?: searchTeam(home.nick).takeIf { home.nick.length >= 3 } ?: return null
        fun word(t: Espn.Team) = (t.nick.ifEmpty { t.name.substringAfterLast(' ') }).lowercase()
        return (lastGames(team.id) + nextGames(team.id)).firstOrNull { e ->
            kotlin.math.abs(e.start - m.start) < 18 * 3_600_000L &&
                (e.title.lowercase().contains(word(away)) || e.away.lowercase().contains(word(away)) || e.home.lowercase().contains(word(away)))
        }
    }

    /** Match centre for one game: what TheSportsDB has (each part may be empty). */
    data class Centre(val event: Event, val timeline: List<Moment>, val stats: List<Stat>, val lineup: List<Player>, val video: String)

    fun centre(m: Espn.Match): Centre? {
        if (!on) return null
        val e = findEvent(m) ?: return null
        val started = m.state != "pre"
        return Centre(e,
            if (started) timeline(e.id) else emptyList(),
            if (started) stats(e.id) else emptyList(),
            lineup(e.id),
            if (m.ended) highlightsUrl(e.id) else "")
    }

    /** Your followed teams (Settings > Sports favourites) with their next game and last result. */
    data class Followed(val team: Team, val next: Event?, val last: Event?)

    fun followed(favorites: List<String>): List<Followed> = favorites.filter { it.isNotBlank() }.take(12).mapNotNull { f ->
        val t = searchTeam(f) ?: return@mapNotNull null
        val now = System.currentTimeMillis()
        Followed(t, nextGames(t.id).filter { it.start > now - 3 * 3_600_000L }.minByOrNull { it.start },
            lastGames(t.id).filter { it.played }.maxByOrNull { it.start })
    }
}
