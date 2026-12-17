package com.example.tvhub

import com.anthropic.core.JsonValue
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * Channels TV Hub makes by itself (they show up in My Channels and in Live TV under 📺 My Channels):
 * - Each profile's favorite shows: kids get "<Name>'s Favorites" from the shows they watch a lot, grown-ups get
 *   "Your Favorite Shows".
 * - Your own Plex videos by theme: fights (UFC, boxing, wrestling), learning (courses, lectures, documentaries),
 *   sports replays; and with the AI key, Claude reads your library names and titles and suggests more.
 */
object AutoChannels {
    private const val PLAYS = "auto_show_plays"     // {profileId: {showKey: count}}
    private const val DONE = "auto_lib_channels_v1"

    fun profileId() = Profiles.active?.id ?: "me"

    /** Plex play of an episode or movie: counts its show for this profile. */
    fun played(item: PlexItem) {
        val key = (if (item.type == "episode") item.showKey else if (item.type == "show") item.ratingKey else null) ?: return
        runCatching {
            val all = JSONObject(Opt.str(PLAYS, "{}"))
            val mine = all.optJSONObject(profileId()) ?: JSONObject()
            mine.put(key, mine.optInt(key) + 1)
            all.put(profileId(), mine)
            Opt.set(PLAYS, all.toString())
        }
    }

    /** This profile's show plays: show key -> times watched. */
    fun playCounts(): Map<String, Int> = runCatching {
        val mine = JSONObject(Opt.str(PLAYS, "{}")).optJSONObject(profileId()) ?: return emptyMap()
        mine.keys().asSequence().associateWith { mine.optInt(it) }
    }.getOrDefault(emptyMap())

    private fun topShows(n: Int = 12): List<String> = runCatching {
        val mine = JSONObject(Opt.str(PLAYS, "{}")).optJSONObject(profileId()) ?: return emptyList()
        mine.keys().asSequence().map { it to mine.optInt(it) }.filter { it.second >= 2 }.sortedByDescending { it.second }.take(n).map { it.first }.toList()
    }.getOrDefault(emptyList())

    /** Keeps this profile's favorites channel up to date (3+ shows watched at least twice). */
    fun updateFavorites(plex: PlexViewModel) {
        val shows = topShows()
        if (shows.size < 3) return
        val p = Profiles.active
        val name = if (p?.kids == true) "🧒 ${p.name}'s Favorites" else if (p != null && Profiles.all.size > 1) "⭐ ${p.name}'s Favorite Shows" else "⭐ Your Favorite Shows"
        val titles = shows.mapNotNull { k -> runCatching { plex.listing("/library/metadata/$k", 1).firstOrNull()?.title }.getOrNull() }
        val src = shows.mapIndexed { i, k -> MyChannels.Source("plex", "/library/metadata/$k/allLeaves", titles.getOrNull(i) ?: "Show") }
        val id = "fav_" + profileId()
        val old = MyChannels.all.firstOrNull { it.id == id }
        if (old == null || old.sources.map { it.value }.toSet() != src.map { it.value }.toSet() || old.name != name)
            MyChannels.upsert(MyChannels.Def(id, name, src, shuffle = true, created = old?.created ?: System.currentTimeMillis()))
    }

    // ---------------------------------------------------------------- themes from your Plex libraries
    data class Idea(val name: String, val regex: String)
    private val rules = listOf(
        Idea("🥊 Fight Night", "\\bufc\\b|\\bmma\\b|bellator|\\bpfl\\b|boxing|fight night|\\bwwe\\b|wrestl|kickbox|\\bppv\\b|\\bone championship\\b|dana white"),
        Idea("🎓 Learning Channel", "educat|lecture|course|tutorial|lesson|learn|masterclass|crash course|\\bted\\b|khan academy|how to|science|documentar"),
        Idea("🏆 Sports Replays", "\\bnfl\\b|\\bnba\\b|\\bmlb\\b|\\bnhl\\b|super bowl|world cup|premier league|olympic|grand prix|\\bf1\\b|highlights|full game|replay"),
    )

    /** Library items matching a theme (title, genre, or the library's own name). */
    fun matches(plex: PlexViewModel, regex: String, libs: List<PlexLibrary>): Int {
        val rx = Regex(regex, RegexOption.IGNORE_CASE)
        return libs.sumOf { l -> plex.listing("/library/sections/${l.id}/all", 3000).count { i -> rx.containsMatchIn(i.title + " " + i.genres.joinToString(" ") + " " + l.title) } }
    }

    private val schema by lazy { JsonOutputFormat.Schema.builder()
        .putAdditionalProperty("type", JsonValue.from("object"))
        .putAdditionalProperty("properties", JsonValue.from(mapOf("ideas" to mapOf("type" to "array", "items" to mapOf("type" to "object",
            "properties" to mapOf("name" to mapOf("type" to "string"), "keywords" to mapOf("type" to "array", "items" to mapOf("type" to "string"))),
            "required" to listOf("name", "keywords"), "additionalProperties" to false)))))
        .putAdditionalProperty("required", JsonValue.from(listOf("ideas")))
        .putAdditionalProperty("additionalProperties", JsonValue.from(false))
        .build() }

    /** Claude's channel ideas from your library names and a sample of titles (blocking). */
    private fun aiIdeas(plex: PlexViewModel, libs: List<PlexLibrary>): List<Idea> {
        if (!Ai.any) return emptyList()
        val sample = libs.joinToString("\n") { l -> "Library \"${l.title}\" (${l.type}): " +
            plex.listing("/library/sections/${l.id}/all", 3000).shuffled().take(60).joinToString("; ") { it.title } }
        return runCatching {
            val params = MessageCreateParams.builder().cacheControl(AiPicks.CACHE).forTask(AiModels.Task.AUTO_CHANNELS).maxTokens(6000L)
                .outputConfig(OutputConfig.builder().effort(AiModels.effort(AiModels.Task.AUTO_CHANNELS)).format(JsonOutputFormat.builder().schema(schema).build()).build())
                .system("You make 24/7 TV channels out of someone's own video library. Suggest up to 5 channels built around clear themes in these titles " +
                    "(a sport or promotion, a subject they study, a franchise, an era, a genre they have lots of). Name each like a real channel, starting " +
                    "with one emoji. keywords: 3-12 lowercase words or short phrases found in the matching titles or library names.")
                .addUserMessage(sample.take(30000)).build()
            val o = JSONObject(Ai.text(params))
            val a = o.getJSONArray("ideas")
            (0 until a.length()).map { a.getJSONObject(it) }.mapNotNull { x ->
                val kw = x.getJSONArray("keywords").let { k -> (0 until k.length()).map { Regex.escape(k.getString(it).trim()) } }.filter { it.length > 3 }
                if (kw.isEmpty()) null else Idea(x.getString("name"), kw.joinToString("|"))
            }
        }.getOrDefault(emptyList())
    }

    /** Ideas with how many of your videos each would play (only ones with 5+). Blocking. */
    fun suggest(plex: PlexViewModel): List<Pair<Idea, Int>> {
        val libs = plex.libraries.filter { it.type == "movie" || it.type == "show" }
        if (libs.isEmpty()) return emptyList()
        return (rules + aiIdeas(plex, libs)).map { it to runCatching { matches(plex, it.regex, libs) }.getOrDefault(0) }.filter { it.second >= 5 }
    }

    fun add(plex: PlexViewModel, idea: Idea): MyChannels.Def {
        val libs = plex.libraries.filter { it.type == "movie" || it.type == "show" }
        val src = MyChannels.Source("plex_match", libs.joinToString(",") { it.id } + "|" + idea.regex, idea.name)
        return MyChannels.all.firstOrNull { it.sources == listOf(src) } ?: MyChannels.quick(idea.name, listOf(src))
    }

    /** Once (after Plex is connected): make the theme channels your library has enough videos for. */
    fun firstRun(plex: PlexViewModel) {
        if (Opt.bool(DONE, false) || plex.libraries.isEmpty()) return
        Opt.set(DONE, true)
        suggest(plex).forEach { (idea, _) -> add(plex, idea) }
    }
}
