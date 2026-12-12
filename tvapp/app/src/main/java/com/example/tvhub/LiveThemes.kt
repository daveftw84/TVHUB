package com.example.tvhub

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.anthropic.core.JsonValue
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * Dynamic Live TV categories made from the guide: what's on right now and in the next hours, grouped by what's
 * happening (🏅 Olympics, 🗳 Election Results, 🚨 Breaking News, 🎄 Christmas Spirit, 🏈 Football Sunday...).
 * Built-in themes follow the calendar and big events; with the AI key Claude reads the guide and adds the themes it
 * sees today. A category only shows when 2+ channels have it, and disappears when it's over.
 */
object LiveThemes {
    const val KEY = "live_themes"         // on by default
    private const val AI_CACHE = "live_themes_ai"
    /** [sports]: games may count (Olympics, World Cup). Other themes skip sports, so the Carolina Hurricanes aren't a storm. */
    data class Theme(val name: String, val keywords: List<String>, val sports: Boolean = false)
    /** A theme needs this many channels, or it isn't worth a category. */
    private const val MIN_CHANNELS = 4
    private val sportyRx = Regex("(?i)sport|espn|\\bppv\\b|event|\\b(nfl|nba|nhl|mlb|ahl|ncaa\\w*|ufc|wwe)\\b|golf|deporte")
    const val TOP_RATED = "⭐ Top Rated On Now"

    /** Theme name -> channels airing it (now first). */
    var groups by mutableStateOf<Map<String, List<Channel>>>(emptyMap()); private set

    private fun builtIn(): List<Theme> {
        val m = java.util.Calendar.getInstance().get(java.util.Calendar.MONTH)
        val seasonal = when (m) {
            11 -> listOf(Theme("🎄 Christmas Spirit", listOf("christmas", "xmas", "holiday", "santa", "grinch", "rudolph", "frosty", "nutcracker", "elf", "home alone", "navidad", "noel", "snowman", "a christmas carol", "polar express", "jingle")))
            9 -> listOf(Theme("🎃 Halloween", listOf("halloween", "horror", "haunted", "zombie", "vampire", "witch", "ghost", "scream", "monster", "pumpkin")))
            10 -> listOf(Theme("🦃 Thanksgiving", listOf("thanksgiving", "turkey", "macy's parade", "dog show")), Theme("🎄 Christmas Spirit", listOf("christmas", "xmas", "santa", "grinch", "holiday")))
            1 -> listOf(Theme("❤️ Valentine's", listOf("valentine", "romance", "love story", "rom-com")), Theme("🏈 Super Bowl", listOf("super bowl")))
            else -> emptyList()
        }
        return seasonal + listOf(
            Theme("🏅 Olympics", listOf("olympic", "olympics", "paralympic", "juegos olímpicos"), sports = true),
            Theme("🗳 Election Results", listOf("election", "elections", "decision 20", "america votes", "results night", "primary results", "midterm", "elecciones")),
            Theme("🚨 Breaking News", listOf("breaking news", "special report", "breaking:", "live coverage", "developing story", "última hora")),
            Theme("🏆 World Cup", listOf("world cup", "copa mundial", "copa del mundo"), sports = true),
            Theme("🎬 Awards Night", listOf("oscars", "academy awards", "golden globes", "grammy", "emmy", "red carpet")),
            Theme("🌀 Storm Watch", listOf("hurricane coverage", "tornado warning", "severe weather", "storm coverage", "blizzard warning")),
        )
    }

    private val schema = JsonOutputFormat.Schema.builder()
        .putAdditionalProperty("type", JsonValue.from("object"))
        .putAdditionalProperty("properties", JsonValue.from(mapOf("themes" to mapOf("type" to "array", "items" to mapOf("type" to "object",
            "properties" to mapOf("name" to mapOf("type" to "string"), "keywords" to mapOf("type" to "array", "items" to mapOf("type" to "string"))),
            "required" to listOf("name", "keywords"), "additionalProperties" to false)))))
        .putAdditionalProperty("required", JsonValue.from(listOf("themes")))
        .putAdditionalProperty("additionalProperties", JsonValue.from(false))
        .build()

    /** Claude's themes for today from a sample of the guide (cached 3 hours). Blocking. */
    private fun aiThemes(lines: List<String>): List<Theme> {
        if (AiPicks.apiKey.isEmpty()) return emptyList()
        runCatching { JSONObject(Opt.str(AI_CACHE, "{}")) }.getOrNull()?.takeIf { System.currentTimeMillis() - it.optLong("at") < 3 * 3_600_000L }?.let { return parse(it) }
        return runCatching {
            val date = java.text.SimpleDateFormat("EEEE d MMMM yyyy", java.util.Locale.US).format(java.util.Date())
            val params = MessageCreateParams.builder().cacheControl(AiPicks.CACHE).forTask(AiModels.Task.THEMES).maxTokens(6000L)
                .outputConfig(OutputConfig.builder().effort(AiModels.effort(AiModels.Task.THEMES)).format(JsonOutputFormat.builder().schema(schema).build()).build())
                .system("Today is $date. From this TV guide sample (channel | on now | next), find up to 6 timely themes many channels share today: " +
                    "big events (Olympics, an election night, a royal wedding, a launch), breaking stories, holidays and seasons, a sport's big day. " +
                    "Only themes most viewers would care about and that at least 4 channels share; no marathons of one show. Name each like a TV category starting with one emoji (\"🗳 2026 Election Results\"). keywords: 3-12 " +
                    "lowercase words or phrases that appear in those programme titles. Skip themes that are only one channel.")
                .addUserMessage(lines.joinToString("\n").take(40000)).build()
            val o = JSONObject(AiPicks.client().messages().create(params).content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString(""))
            Opt.set(AI_CACHE, o.put("at", System.currentTimeMillis()).toString())
            parse(o)
        }.getOrDefault(emptyList())
    }
    private fun parse(o: JSONObject): List<Theme> = (o.optJSONArray("themes") ?: JSONArray()).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { x -> Theme(x.getString("name"), x.getJSONArray("keywords").let { k -> (0 until k.length()).map { k.getString(it).lowercase().trim() } }.filter { it.length >= 3 }) }
    }

    /** Rebuilds the categories from the guide (blocking: run off the main thread). */
    fun rebuild(live: LiveViewModel) {
        if (!Opt.bool(KEY, true)) { groups = emptyMap(); return }
        val now = System.currentTimeMillis()
        // Your own country's channels only (foreign channels made themes nobody here can follow).
        val chans = live.channels.distinctBy { it.key }.filter { PlaylistMix.regionOf(it) == null }
        // What's on each channel from 30 minutes ago to 4 hours from now.
        val window = chans.associateWith { ch -> live.programmesFor(ch).filter { it.end > now - 30 * 60_000L && it.start < now + 4 * 3_600_000L } }
        val lines = window.entries.filter { it.value.isNotEmpty() }.shuffled(java.util.Random(now / 3_600_000L)).take(500)
            .map { (ch, p) -> live.nameOf(ch) + " | " + p.take(2).joinToString(" | ") { it.title } }
        val themes = (builtIn() + aiThemes(lines)).distinctBy { it.name.lowercase() }
        val out = LinkedHashMap<String, List<Channel>>()
        for (t in themes) {
            if (t.keywords.isEmpty()) continue
            val rx = Regex("(?i)(" + t.keywords.joinToString("|") { "\\b" + Regex.escape(it) } + ")")
            val hits = window.mapNotNull { (ch, ps) ->
                if (!t.sports && (EventName.event(ch.name) != null || sportyRx.containsMatchIn(ch.group + " " + ch.name))) return@mapNotNull null
                val p = ps.firstOrNull { p -> (t.sports || p.categories.none { it.contains("sport", true) }) &&
                    rx.containsMatchIn(p.title + " " + p.subTitle + " " + p.categories.joinToString(" ")) } ?: return@mapNotNull null
                Triple(ch, p.start <= now, p.start)
            }.sortedWith(compareBy({ !it.second }, { it.third })).map { it.first }
            if (hits.size >= MIN_CHANNELS) out[t.name] = hits
        }
        // ⭐ Movies and shows on now with an IMDb rating of 7.5 or more (ratings saved by the guide's lookups), best first.
        val rated = window.mapNotNull { (ch, ps) ->
            val p = ps.firstOrNull { it.start <= now && it.end > now } ?: return@mapNotNull null
            val r = GuideMeta.cachedRating(p) ?: return@mapNotNull null
            if (r >= 7.5) ch to r else null
        }.sortedByDescending { it.second }.map { it.first }
        if (rated.size >= MIN_CHANNELS) out[TOP_RATED] = rated
        groups = out
    }
}
