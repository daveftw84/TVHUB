package com.example.tvhub

import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * What you actually watch, kept only on this device: each play's title, kind, genres, how much you watched and when.
 * AI picks reads a short summary of it (favourite genres, what you finish and what you drop, binges, the hours you
 * watch) so its rows follow your habits. Settings > AI > "Learn from what I watch" turns it off; "Forget" clears it.
 */
object Habits {
    private const val KEY = "habits_log"
    private const val PICKED = "habits_picked"
    const val LEARN = "habits_learn"
    private const val MAX = 400

    val on: Boolean get() = Opt.bool(LEARN, true) && !Profiles.kids

    data class Play(val at: Long, val title: String, val show: String, val kind: String, val genres: List<String>, val pct: Int, val minutes: Int)

    private fun load(key: String): JSONArray = runCatching { JSONArray(Opt.prefs()?.getString(key, null) ?: "[]") }.getOrDefault(JSONArray())

    private fun save(key: String, a: JSONArray, max: Int) {
        val trimmed = if (a.length() <= max) a else JSONArray().also { o -> for (i in a.length() - max until a.length()) o.put(a.get(i)) }
        Opt.prefs()?.edit()?.putString(key, trimmed.toString())?.apply()
    }

    /** A finished or stopped play. [kind]: movie, episode, live, youtube. Under 2 minutes isn't counted. */
    @Synchronized
    fun record(title: String, kind: String, genres: List<String> = emptyList(), watchedMs: Long, durationMs: Long, show: String = "") {
        if (!on || title.isBlank() || watchedMs < 120_000) return
        val pct = if (durationMs > 0) (watchedMs * 100 / durationMs).toInt().coerceIn(0, 100) else -1
        val a = load(KEY)
        a.put(JSONObject().put("at", System.currentTimeMillis()).put("t", title).put("s", show).put("k", kind)
            .put("g", JSONArray(genres.take(4))).put("p", pct).put("m", (watchedMs / 60_000).toInt()))
        save(KEY, a, MAX)
    }

    /** A title opened from one of the AI rows: the rows that get used shape the next ones. */
    @Synchronized
    fun picked(row: String, title: String) {
        if (!on) return
        val a = load(PICKED)
        a.put(JSONObject().put("at", System.currentTimeMillis()).put("r", row).put("t", title))
        save(PICKED, a, 60)
    }

    fun plays(): List<Play> {
        val a = load(KEY)
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { o ->
            Play(o.optLong("at"), o.optString("t"), o.optString("s"), o.optString("k"),
                o.optJSONArray("g")?.let { g -> (0 until g.length()).map { g.optString(it) } }.orEmpty(), o.optInt("p", -1), o.optInt("m"))
        }
    }

    fun playsSince(t: Long): Int = plays().count { it.at > t }

    fun forget() { Opt.prefs()?.edit()?.remove(KEY)?.remove(PICKED)?.apply() }

    /** A few plain lines for AI picks. Empty when there's nothing yet. */
    fun summary(): String {
        if (!on) return ""
        val all = plays().filter { System.currentTimeMillis() - it.at < 90L * 86_400_000L }
        if (all.isEmpty()) return ""
        val out = StringBuilder()
        val vod = all.filter { it.kind == "movie" || it.kind == "episode" }
        val finished = vod.filter { it.pct >= 85 }
        val dropped = vod.filter { it.pct in 0..30 && it.minutes >= 5 }
        fun topGenres(l: List<Play>) = l.flatMap { it.genres }.filter { it.isNotBlank() }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.take(6).joinToString(", ") { "${it.key} (${it.value})" }
        topGenres(finished).ifEmpty { topGenres(vod) }.takeIf { it.isNotEmpty() }?.let { out.appendLine("Genres they finish: $it") }
        topGenres(dropped).takeIf { it.isNotEmpty() }?.let { out.appendLine("Genres they often stop early: $it") }
        if (finished.isNotEmpty()) out.appendLine("Recently finished: " + finished.takeLast(12).reversed().map { it.show.ifEmpty { it.title } }.distinct().joinToString("; "))
        if (dropped.isNotEmpty()) out.appendLine("Started but dropped: " + dropped.takeLast(8).reversed().map { it.show.ifEmpty { it.title } }.distinct().joinToString("; "))
        // Binges: 3+ episodes of one show in a day.
        val binges = all.filter { it.kind == "episode" && it.show.isNotEmpty() }
            .groupBy { it.show to it.at / 86_400_000L }.filter { it.value.size >= 3 }.keys.map { it.first }.distinct()
        if (binges.isNotEmpty()) out.appendLine("Binged: " + binges.take(8).joinToString("; "))
        val movies = vod.count { it.kind == "movie" }
        val eps = vod.count { it.kind == "episode" }
        if (movies + eps >= 5) out.appendLine("Mix: $movies movies, $eps episodes")
        // When they watch.
        val cal = Calendar.getInstance()
        val parts = all.groupingBy { p ->
            cal.timeInMillis = p.at
            when (cal.get(Calendar.HOUR_OF_DAY)) { in 5..11 -> "mornings"; in 12..16 -> "afternoons"; in 17..21 -> "evenings"; else -> "late nights" }
        }.eachCount().entries.sortedByDescending { it.value }
        parts.firstOrNull()?.let { out.appendLine("Watches mostly in the ${it.key}") }
        val avg = vod.map { it.minutes }.filter { it > 0 }.takeIf { it.size >= 5 }?.average()?.toInt()
        if (avg != null) out.appendLine("Typical sitting: about $avg minutes")
        val live = all.filter { it.kind == "live" }.groupingBy { it.title }.eachCount().entries.sortedByDescending { it.value }.take(6)
        if (live.isNotEmpty()) out.appendLine("Live TV they return to: " + live.joinToString("; ") { it.key })
        val tube = all.filter { it.kind == "youtube" }.map { it.show.ifEmpty { it.title } }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(5)
        if (tube.isNotEmpty()) out.appendLine("YouTube channels: " + tube.joinToString("; ") { it.key })
        val p = load(PICKED)
        val usedRows = (0 until p.length()).mapNotNull { p.optJSONObject(it)?.optString("r") }.groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }.take(5)
        if (usedRows.isNotEmpty()) out.appendLine("Rows they used last time: " + usedRows.joinToString("; ") { "${it.key} (${it.value})" })
        return out.toString().trim()
    }
}
