package com.example.tvhub

import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.WebSearchTool20260209
import org.json.JSONArray
import org.json.JSONObject

/**
 * What's trending online right now: Claude searches the web (streaming charts, entertainment news, Reddit, TikTok,
 * X, YouTube) for the movies and shows people are talking about, and why. Done at most twice a day, only with AI
 * picks on; the result feeds AI picks and the "Trending online now" row (titles on your Plex only).
 */
object Trends {
    data class Title(val title: String, val year: Int, val type: String, val buzz: String, val tmdb: String? = null)

    private const val KEY = "trends_json2"
    private const val AT = "trends_at2"
    private const val TTL = 12 * 3_600_000L

    /** When the last scan worked (0 = never). */
    fun scannedAt(): Long = Opt.prefs()?.getLong(AT, 0) ?: 0

    fun cached(): List<Title> = parse(Opt.prefs()?.getString(KEY, null).orEmpty())

    /** Also scan the web and social media with Claude (needs your Anthropic key). Off: TMDB's chart only. */
    var social: Boolean
        get() = Opt.prefs()?.getBoolean("trends_social", false) ?: false
        set(v) { Opt.prefs()?.edit()?.putBoolean("trends_social", v)?.putLong(AT, 0)?.apply() }

    /** TMDB /trending/all/day: today's most-watched movies and shows. */
    private fun tmdbToday(): List<Title> {
        if (!Tmdb.configured) return emptyList()
        val out = ArrayList<Title>()
        // Today's movie and TV charts first, then this week's, a few pages each: enough that plenty are on your Plex.
        for (path in listOf("movie/day", "tv/day", "movie/week", "tv/week")) for (page in 1..3) {
            val r = runCatching { Tmdb.get("/trending/$path?page=$page&language=" + Tmdb.lang(), 3 * 3_600_000L).optJSONArray("results") }.getOrNull() ?: break
            for (i in 0 until r.length()) {
                val o = r.optJSONObject(i) ?: continue
                val show = path.startsWith("tv")
                val title = o.optString(if (show) "original_name" else "original_title").takeIf { o.optString("original_language") == "en" }
                    ?: o.optString(if (show) "name" else "title")
                val year = o.optString(if (show) "first_air_date" else "release_date").take(4).toIntOrNull() ?: 0
                if (title.isNotBlank()) out += Title(title, year, if (show) "show" else "movie",
                    Ui.tr(if (path.endsWith("day")) "Trending today" else "Trending this week"), o.optLong("id").takeIf { it > 0 }?.toString())
            }
        }
        return out.distinctBy { it.type + ":" + (it.tmdb ?: it.title.lowercase()) }.take(200)
    }

    /** Today's trending titles; reuses the last scan for 12 hours. Blocking. */
    fun get(force: Boolean = false): List<Title> {
        val p = Opt.prefs() ?: return emptyList()
        if (!force && System.currentTimeMillis() - p.getLong(AT, 0) < TTL) cached().let { if (it.isNotEmpty()) return it }
        // Default source: TMDB's trending-today chart (no AI). The Claude web and social media scan is opt-in (Settings > AI).
        if (!social || AiPicks.apiKey.isEmpty()) {
            val list = runCatching { tmdbToday() }.getOrDefault(emptyList())
            if (list.isNotEmpty()) p.edit().putString(KEY, toJson(list)).putLong(AT, System.currentTimeMillis()).apply()
            AiLog.note(AiModels.Task.TRENDS, if (list.isEmpty()) "TMDB trending: nothing (no TMDB key?)" else "TMDB trending today: " + list.take(5).joinToString(", ") { it.title })
            return list.ifEmpty { cached() }
        }
        val lang = java.util.Locale.getDefault()
        val country = lang.getDisplayCountry(java.util.Locale.ENGLISH).ifEmpty { "United States" }
        val history = ArrayList<MessageParam>()
        history += MessageParam.ofUser(com.anthropic.models.messages.UserMessageParam.builder().content(
            "Which movies and TV shows are people watching and talking about right now in $country? Check this week's streaming top-10 " +
                "charts and what's buzzing on social media (Reddit, TikTok, X, YouTube) and entertainment news. Include new releases and " +
                "older titles having a moment.").build())
        val out = StringBuilder()
        return try {
            for (round in 0 until 3) {
                val params = MessageCreateParams.builder().cacheControl(AiPicks.CACHE)
                    .forTask(AiModels.Task.TRENDS).maxTokens(6000L)
                    .outputConfig(OutputConfig.builder().effort(AiModels.effort(AiModels.Task.TRENDS)).build())
                    .system("Today is " + java.text.SimpleDateFormat("EEEE d MMMM yyyy", java.util.Locale.US).format(java.util.Date()) +
                        ". You report what's trending in film and TV. Search the web, then answer with ONLY a JSON array of up to 30 objects: " +
                        "{\"title\": original English title, \"year\": release year as a number, \"type\": \"movie\" or \"show\", " +
                        "\"buzz\": why people are talking about it, under 12 words, in ${lang.getDisplayLanguage(java.util.Locale.ENGLISH)}}. " +
                        "Most talked-about first. Real titles only, no commentary outside the JSON.")
                    .addTool(WebSearchTool20260209.builder().maxUses(4L).build())
                    .messages(history)
                    .build()
                val msg = AiPicks.client().messages().create(params)
                history += msg.toParam()
                msg.content().forEach { b -> b.text().ifPresent { t -> out.append(t.text()) } }
                if (msg.stopReason().orElse(null) != StopReason.PAUSE_TURN) break
            }
            val list = parse(out.toString())
            if (list.isNotEmpty()) p.edit().putString(KEY, toJson(list)).putLong(AT, System.currentTimeMillis()).apply()
            AiLog.note(AiModels.Task.TRENDS, if (list.isEmpty()) "Found nothing this time" else "Found ${list.size} trending titles: " + list.take(5).joinToString(", ") { it.title })
            list.ifEmpty { cached() }
        } catch (e: Exception) {
            AiLog.note(AiModels.Task.TRENDS, "Failed: " + (e.message ?: e.javaClass.simpleName))
            cached()
        }
    }

    private fun toJson(l: List<Title>) = JSONArray().also { a ->
        l.forEach { a.put(JSONObject().put("title", it.title).put("year", it.year).put("type", it.type).put("buzz", it.buzz).put("tmdb", it.tmdb ?: "")) }
    }.toString()

    /** The JSON array in Claude's answer (it may be wrapped in a sentence or a code fence). */
    private fun parse(text: String): List<Title> {
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start < 0 || end <= start) return emptyList()
        val a = runCatching { JSONArray(text.substring(start, end + 1)) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
            val t = o.optString("title").trim().ifEmpty { return@mapNotNull null }
            Title(t, o.optInt("year"), if (o.optString("type") == "show") "show" else "movie", o.optString("buzz").trim(), o.optString("tmdb").ifEmpty { null })
        }.distinctBy { it.type + ":" + (it.tmdb ?: it.title.lowercase()) }.take(200)
    }
}
