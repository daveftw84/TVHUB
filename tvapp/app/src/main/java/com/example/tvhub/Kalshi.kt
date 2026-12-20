package com.example.tvhub

import org.json.JSONArray
import org.json.JSONObject

/**
 * Kalshi live odds (public market data, no account): the "who wins" market for a game, shown as each team's
 * chance (the price of "yes", in cents = percent). Settings > Sports: "Show Kalshi odds". Hidden in Kid Mode.
 */
object Kalshi {
    const val KEY = "kalshi_odds"
    private const val BASE = "https://api.elections.kalshi.com/trade-api/v2"
    data class Odds(val sides: List<Pair<String, Int>>, val ticker: String) {   // team label -> chance %
        fun label() = sides.joinToString(" · ") { "${it.first} ${it.second}%" }
    }
    val on: Boolean get() = Opt.bool(KEY, true) && !Profiles.kids

    @Volatile private var series: List<Pair<String, String>>? = null    // ticker, title
    @Volatile private var seriesAt = 0L
    private val events = HashMap<String, Pair<Long, List<JSONObject>>>()

    private fun get(path: String) = JSONObject(Net.text(BASE + path, USER_AGENT, 15, "Kalshi"))

    /** Game-winner series ("Pro Football Game", ticker ending in GAME) (cached a day). */
    private fun gameSeries(): List<Pair<String, String>> {
        series?.let { if (System.currentTimeMillis() - seriesAt < 86_400_000L) return it }
        val a = JSONObject(Net.cachedText("$BASE/series?category=Sports", 86_400_000L, "Kalshi")).optJSONArray("series") ?: JSONArray()
        val l = (0 until a.length()).map { a.getJSONObject(it) }.map { it.optString("ticker") to it.optString("title") }
            .filter { (t, _) -> t.endsWith("GAME") }
        series = l; seriesAt = System.currentTimeMillis()
        return l
    }

    /** Which series fit a league (by the league's words in the series title / ticker). */
    private fun seriesFor(league: String): List<String> {
        val words = when (league) {
            "NFL" -> listOf("NFL", "PRO FOOTBALL"); "College Football" -> listOf("NCAAF", "COLLEGE FOOTBALL")
            "NBA" -> listOf("NBA", "PRO BASKETBALL"); "WNBA" -> listOf("WNBA"); "NCAA Men" -> listOf("NCAAMB", "COLLEGE BASKETBALL", "MEN'S COLLEGE")
            "NCAA Women" -> listOf("NCAAWB", "WOMEN'S COLLEGE"); "MLB" -> listOf("MLB", "PRO BASEBALL"); "NHL" -> listOf("NHL", "HOCKEY")
            "Premier League" -> listOf("EPL", "PREMIER LEAGUE"); "MLS" -> listOf("MLS"); "Champions League" -> listOf("UCL", "CHAMPIONS LEAGUE")
            "La Liga" -> listOf("LALIGA", "LA LIGA"); "Serie A" -> listOf("SERIEA", "SERIE A"); "Bundesliga" -> listOf("BUNDESLIGA")
            "Ligue 1" -> listOf("LIGUE1", "LIGUE 1"); "UFC" -> listOf("UFC"); else -> listOf(league.uppercase())
        }
        return gameSeries().filter { (t, title) -> words.any { w -> t.contains(w.replace(" ", "")) || title.uppercase().contains(w) } }
            .filter { (t, _) -> league != "NBA" || !t.contains("WNBA") }.map { it.first }
    }

    private fun openEvents(ticker: String): List<JSONObject> {
        synchronized(events) { events[ticker]?.let { (at, l) -> if (System.currentTimeMillis() - at < 60_000L) return l } }
        val out = ArrayList<JSONObject>()
        var cursor = ""
        for (page in 0 until 3) {   // stops when there's no next page (it used to fetch page 1 three times)
            val o = get("/events?series_ticker=$ticker&status=open&with_nested_markets=true&limit=200" +
                (if (cursor.isNotEmpty()) "&cursor=" + java.net.URLEncoder.encode(cursor, "UTF-8") else ""))
            o.optJSONArray("events")?.let { a -> for (i in 0 until a.length()) out += a.getJSONObject(i) }
            cursor = o.optString("cursor")
            if (cursor.isEmpty()) break
        }
        synchronized(events) { events[ticker] = System.currentTimeMillis() to out }
        return out
    }

    /** "yes" price in cents (0-100): last trade, else the middle of bid/ask. Handles cents and dollar-string fields. */
    private fun price(m: JSONObject): Int? {
        fun cents(k: String): Int? = when {
            m.has(k) && !m.isNull(k) -> m.optInt(k).takeIf { it > 0 }
            m.has(k + "_dollars") -> m.optString(k + "_dollars").toDoubleOrNull()?.let { (it * 100).toInt() }?.takeIf { it > 0 }
            else -> null
        }
        cents("last_price")?.let { return it }
        val b = cents("yes_bid"); val a = cents("yes_ask")
        return if (b != null && a != null) (a + b) / 2 else b ?: a
    }

    private fun words(t: Espn.Team) = listOf(t.nick, t.short, t.name.substringBeforeLast(' '), t.name).filter { it.length >= 2 }.map { it.lowercase() }

    /** The game's odds, or null (blocking; quietly null when Kalshi has no market or can't be reached). */
    fun odds(m: Espn.Match): Odds? {
        if (!on || m.ended) return null
        val a = m.away ?: return null; val h = m.home ?: return null
        return runCatching {
            for (t in seriesFor(m.league)) {
                val ev = openEvents(t).firstOrNull { e ->
                    val title = (e.optString("title") + " " + e.optString("sub_title")).lowercase()
                    words(a).any { title.contains(it) } && words(h).any { title.contains(it) }
                } ?: continue
                val markets = ev.optJSONArray("markets") ?: continue
                val sides = (0 until markets.length()).map { markets.getJSONObject(it) }.mapNotNull { mk ->
                    val who = mk.optString("yes_sub_title").ifEmpty { mk.optString("subtitle") }.lowercase()
                    val team = listOf(a, h).firstOrNull { tm -> words(tm).any { who.contains(it) } }
                    val label = team?.short?.ifEmpty { team.nick } ?: (if ("tie" in who || "draw" in who) "Draw" else return@mapNotNull null)
                    price(mk)?.let { label to it }
                }.distinctBy { it.first }
                if (sides.isNotEmpty()) return Odds(sides, ev.optString("event_ticker"))
            }
            null
        }.getOrNull()
    }
}
