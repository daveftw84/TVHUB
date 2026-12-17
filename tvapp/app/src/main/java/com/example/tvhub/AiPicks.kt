package com.example.tvhub

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import org.json.JSONObject

/**
 * AI picks: Claude looks at what you watch (your viewing habits on this TV, Trakt history and ratings, Plex Continue
 * Watching, the shows you watch on Live TV, what's trending online today, the time and season) and builds personal rows from what's on your Plex server, each with a
 * reason ("Because you binged Severance…"). Uses your own Anthropic API key (Settings > AI); off until you add one.
 * Only titles and viewing habits are sent, never sign-ins or addresses.
 */
object AiPicks {
    const val MODEL = "claude-opus-5-5"
    /** Prompt caching: the stable start of every request (instructions, tools, the conversation so far) is reused for
     *  up to 5 minutes, so repeat calls cost about a tenth and answer faster. Automatic: it caches up to the last block. */
    val CACHE: com.anthropic.models.messages.CacheControlEphemeral by lazy { com.anthropic.models.messages.CacheControlEphemeral.builder().build() }

    data class Candidate(val id: Int, val title: String, val year: Int, val type: String)
    /** [names]: more titles Claude knows fit (looked up in the whole library, not only the candidates). [kind]: movie, show or mixed. */
    /** [whys]: candidate id → one short line on why that title fits this viewer. */
    data class Row(val title: String, val reason: String, val ids: List<Int>, val names: List<String> = emptyList(), val kind: String = "mixed",
                   val whys: Map<Int, String> = emptyMap())

    /** Added to every request: rows aren't limited to the sample of titles sent. */
    private const val NAMES = " The CANDIDATES are only a sample of the library: in names, also list up to 30 more real titles (exact original " +
        "title, add the year in brackets only when several share the name) that you know fit the row; the app keeps the ones the viewer has. " +
        "For themes about episodes (holiday, Halloween, Thanksgiving), name the series known for such episodes. Set kind to movie or show when " +
        "every title is that kind, else mixed; prefer rows of a single kind."

    /** This TV's Anthropic key, or the PC hub's pairing token when Claude goes through TV Hub for Windows. */
    /** Android 7 and older (Fire TV Stick 2nd gen): the Claude library's JSON code needs Android 8, so Claude is off there
     *  and the free AI providers answer instead. */
    val apiKey: String get() = if (android.os.Build.VERSION.SDK_INT < 26) "" else if (PcHub.forAi) PcHub.token else Opt.str("anthropic_key", "").trim()

    /** A Claude client: straight to Anthropic, or through the PC hub (which adds the PC's key). */
    fun newClient(k: String): AnthropicClient =
        if (PcHub.forAi) AnthropicOkHttpClient.builder().apiKey(k).baseUrl(PcHub.base + "/claude").build()
        else AnthropicOkHttpClient.builder().apiKey(k).build()
    val on: Boolean get() = Ai.any && Opt.bool("ai_picks", true)

    private var client: AnthropicClient? = null
    private var clientKey = ""
    internal fun client(): AnthropicClient {
        val k = apiKey
        if (client == null || clientKey != k) {
            client = newClient(k)
            clientKey = k
        }
        return client!!
    }

    private val schema by lazy { JsonOutputFormat.Schema.builder()
        .putAdditionalProperty("type", JsonValue.from("object"))
        .putAdditionalProperty("properties", JsonValue.from(mapOf(
            "rows" to mapOf(
                "type" to "array",
                "items" to mapOf(
                    "type" to "object",
                    "properties" to mapOf(
                        "title" to mapOf("type" to "string"),
                        "reason" to mapOf("type" to "string"),
                        "ids" to mapOf("type" to "array", "items" to mapOf("type" to "integer")),
                        "names" to mapOf("type" to "array", "items" to mapOf("type" to "string")),
                        "whys" to mapOf("type" to "array", "items" to mapOf("type" to "string")),
                        "kind" to mapOf("type" to "string", "enum" to listOf("movie", "show", "mixed")),
                    ),
                    "required" to listOf("title", "reason", "ids", "names", "whys", "kind"),
                    "additionalProperties" to false,
                ),
            ),
        )))
        .putAdditionalProperty("required", JsonValue.from(listOf("rows")))
        .putAdditionalProperty("additionalProperties", JsonValue.from(false))
        .build() }

    /**
     * Asks Claude for rows. [profile] is a plain description of the viewer's taste; [candidates] are titles on
     * their Plex server (Claude may only pick from these). Blocking; call off the main thread.
     */
    fun build(profile: String, candidates: List<Candidate>): List<Row> = run(
        "You curate a personal home screen for one viewer. Study their viewing habits (what they finish, what they drop, " +
                "binges, the hours they watch, which rows they used last time) and make 6 rows of 25-35 titles each (some get filtered out later, so fill every row), picked only from the " +
                "CANDIDATES list (use their numeric ids). Make each row feel made for them: name it after something they really watched or a " +
                "taste they really show (\"Because you binged Severance\", \"More of the dark thrillers you finish\", \"Short comedies for " +
                "your late nights\"), with a one-sentence honest reason. Lean into the genres they finish and away from what they drop; fit " +
                "the time of day and season; give a row to titles trending online that suit their taste when there are some; mix favourites " +
                "with discoveries; prefer unwatched titles; never repeat a title across rows; steer clear of titles like the ones they rated " +
                "low, dropped or never came back to. Look past genre labels: find the hooks, tone and pacing their obsessions (binged, " +
                "rewatched, rated highly) share, and name rows after that (\"Escalating bad decisions\", \"Tight single-location mysteries\", " +
                "\"Dry workplace humor\"); match the lengths they finish. No hype, urgency or guilt in the wording. " +
                "For every id give, in \"whys\" in the same order, one short line (under 12 words) on why that title fits this viewer " +
                "(\"Same slow-burn dread as Severance\"), never spoiling the plot. Write titles, reasons and whys in the viewer's language.",
        "VIEWER\n$profile", candidates)

    /**
     * Rows for a child, picked only from titles already approved for their age. [profile] holds only that child's own
     * favourites and what they watch on this device, plus the grown-up's rules. Blocking.
     */
    fun kids(profile: String, candidates: List<Candidate>): List<Row> = run(
        "You make the home screen for a young child. Make 4 rows of 8-15 titles each, picked only from the CANDIDATES list (use " +
                "their numeric ids; every candidate is already approved for this child's age). Build rows around what this child loves " +
                "and keeps watching (their favourite characters, the kind of shows they replay), plus a gentle row of something new that " +
                "fits. Follow the grown-up's rules exactly. Short, cheerful, simple row titles a child can read (\"More silly animal " +
                "friends\"), a one-sentence reason, and in \"whys\" in the same order one short, simple line per title. Never mention " +
                "ratings, scary themes or anything grown-up. Never repeat a title across rows. Write in the child's language.",
        "CHILD\n$profile", candidates)

    /**
     * One row that answers the viewer's own request ("Find me top-rated crime dramas this year"), picked from
     * their Plex. Null when nothing fits. Blocking.
     */
    fun ask(question: String, profile: String, candidates: List<Candidate>): Row? = run(
        "The viewer asked for something to watch. Answer with ONE row of 8-20 titles picked only from the CANDIDATES list (use their " +
            "numeric ids) that best fit the request, best first, using what you know about each title (genre, ratings, year, mood) and " +
            "their habits for ties. Title the row as a short answer to the request and give a one-sentence reason. For every id give, in " +
            "\"whys\" in the same order, one short line on why that title fits the request. If nothing fits, return no rows. Write in the " +
            "viewer's language.",
        "REQUEST\n$question\n\nVIEWER\n$profile", candidates, minIds = 1,
        // The same request within a day reuses the answer (saves a call; a shared free key lasts longer).
        cache = "ask:" + Profiles.activeId + ":" + question.trim().lowercase()).firstOrNull()

    private fun run(system: String, intro: String, candidates: List<Candidate>, minIds: Int = 3, cache: String? = null): List<Row> {
        val list = candidates.joinToString("\n") { "${it.id}|${it.type}|${it.title}${if (it.year > 0) " (${it.year})" else ""}" }
        val params = MessageCreateParams.builder().cacheControl(AiPicks.CACHE)
            .forTask(AiModels.Task.PICKS)
            .maxTokens(16000L)
            .outputConfig(OutputConfig.builder()
                .effort(AiModels.effort(AiModels.Task.PICKS))
                .format(JsonOutputFormat.builder().schema(schema).build())
                .build())
            .system(system + NAMES)
            .addUserMessage("$intro\n\nCANDIDATES (id|type|title)\n$list")
            .build()
        val text = try {
            Ai.text(params, cache, if (cache != null) 86_400_000L else 0L, if (cache != null) FreeAi.Route.SEARCH else FreeAi.Route.ROWS)
        } catch (e: UnauthorizedException) {
            throw IllegalStateException("Your Anthropic API key wasn't accepted. Check it in Settings > AI.")
        } catch (e: RateLimitException) {
            throw IllegalStateException("Claude is busy (rate limit). TV Hub will try again later.")
        } catch (e: AnthropicServiceException) {
            throw IllegalStateException("Claude couldn't make picks right now (${e.statusCode()}).")
        }
        val rows = runCatching { JSONObject(text) }.getOrNull()?.optJSONArray("rows") ?: return emptyList()
        val valid = candidates.map { it.id }.toSet()
        return (0 until rows.length()).mapNotNull { i ->
            val o = rows.optJSONObject(i) ?: return@mapNotNull null
            val rawIds = o.optJSONArray("ids")?.let { a -> (0 until a.length()).map { a.optInt(it) } }.orEmpty()
            val whyList = o.optJSONArray("whys")?.let { a -> (0 until a.length()).map { a.optString(it).trim() } }.orEmpty()
            val whys = rawIds.mapIndexedNotNull { k, id -> whyList.getOrNull(k)?.takeIf { it.isNotEmpty() && id in valid }?.let { id to it.take(120) } }.toMap()
            val ids = rawIds.filter { it in valid }.distinct()
            val names = o.optJSONArray("names")?.let { a -> (0 until a.length()).map { a.optString(it).trim() } }.orEmpty().filter { it.isNotEmpty() }.distinct()
            if (ids.size + names.size < minIds) null else Row(o.optString("title"), o.optString("reason"), ids, names, o.optString("kind", "mixed"), whys)
        }
    }
}
