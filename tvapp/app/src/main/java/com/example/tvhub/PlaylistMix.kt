package com.example.tvhub

import android.content.Context
import com.anthropic.core.JsonValue
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * Playlist manager extras, applied every time Live TV loads:
 * - Combine: other playlists you tick are loaded together with the active one (M3U links, files and Xtream logins).
 * - Merge duplicates: the same channel from several sources ("ESPN HD", "US: ESPN FHD", "ESPN (backup)") becomes one
 *   channel; the others are its backup links, tried in turn when a stream fails.
 * - Smart categories: groups sorted into Sports, News, Movies, Kids... by rules, or by Claude (your AI key) for the rest.
 * - Your edits: renamed groups, new categories and channels moved between them.
 */
object PlaylistMix {
    const val MERGE = "pl_merge"            // playlist ids combined with the active one
    const val DEDUP = "pl_dedup"            // merge duplicates into backup links (on by default)
    const val SMART = "pl_smart_cats"       // smart categories
    private const val RENAME = "pl_group_rename"   // {old group: new name}
    private const val MOVE = "pl_channel_group"    // {channel key: group}
    private const val CUSTOM = "pl_custom_groups"  // empty categories you made
    private const val AI = "pl_ai_cats"            // {playlist group: category} from Claude

    /** Stream link -> its backup links (other sources of the same channel). */
    @Volatile var backups: Map<String, List<String>> = emptyMap(); private set

    val categories = listOf("Sports", "Events & PPV", "News", "Movies", "Series", "Kids", "Music", "Documentary", "Entertainment",
        "Local", "Español", "International", "Religious", "24/7", "Adult")

    private fun map(key: String): Map<String, String> = runCatching { JSONObject(Opt.str(key, "{}")).let { o -> o.keys().asSequence().associateWith { o.getString(it) } } }.getOrDefault(emptyMap())
    private fun putMap(key: String, m: Map<String, String>) = Opt.set(key, JSONObject(m).toString())
    val customGroups: List<String> get() = runCatching { JSONArray(Opt.str(CUSTOM, "[]")).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())

    fun renameGroup(old: String, new: String) { val n = new.trim(); if (n.isEmpty()) return
        putMap(RENAME, map(RENAME).mapValues { if (it.value == old) n else it.value } + (old to n))
        if (old in customGroups) Opt.set(CUSTOM, JSONArray(customGroups.map { if (it == old) n else it }).toString())
        putMap(MOVE, map(MOVE).mapValues { if (it.value == old) n else it.value })
    }
    fun createGroup(name: String) { val n = name.trim(); if (n.isNotEmpty() && n !in customGroups) Opt.set(CUSTOM, JSONArray(customGroups + n).toString()) }
    /** Deletes a category you made: its channels go back to their own groups. */
    fun deleteGroup(name: String) {
        Opt.set(CUSTOM, JSONArray(customGroups - name).toString())
        putMap(MOVE, map(MOVE).filterValues { it != name })
        putMap(RENAME, map(RENAME).filterValues { it != name })
    }
    fun moveChannel(ch: Channel, group: String?) = putMap(MOVE, if (group == null) map(MOVE) - ch.key else map(MOVE) + (ch.key to group))
    fun isMoved(ch: Channel) = map(MOVE).containsKey(ch.key)

    /** The other playlists ticked for Live TV (blocking). Failures are skipped. */
    fun loadExtra(active: Playlist): List<Channel> {
        val ids = Opt.set(MERGE) - active.id
        return Playlists.all.filter { it.id in ids }.flatMap { pl ->
            runCatching {
                val list = if (pl.type == "xc") XtreamApi.liveChannels(XtreamApi.Account(pl.server.trim(), pl.user.trim(), pl.pass), Opt.bool(Opt.FORCE_HLS, false))
                    else M3uParser.fetch(pl.url.trim())
                list.map { it.copy(group = it.group.ifBlank { pl.name }) }
            }.getOrDefault(emptyList())
        }
    }

    // ---------------------------------------------------------------- duplicates
    private val prefix = Regex("""^\s*(\[[^]]{1,12}]|\([^)]{1,12}\)|[A-Z]{2,4}\s*[:|\-]|[A-Z]{2,4}\s*»)\s*""")
    private val tags = Regex("""\b(uhd|fhd|hd|sd|4k|8k|hevc|h\.?26[45]|1080[pi]?|720p|50fps|60fps|backup|alt|raw|vip|\+1|ᴴᴰ|ʰᴰ|ᵁᴴᴰ|ᶠᴴᴰ|multi|direct)\b""", RegexOption.IGNORE_CASE)
    /** "US: ESPN FHD" and "ESPN (HD)" -> "espn". Empty when the name is too generic to merge safely. */
    fun dedupKey(name: String): String {
        var n = name
        repeat(2) { n = n.replace(prefix, "") }
        n = n.replace(tags, " ").lowercase().replace(nonWordRx, " ").trim()
        // Numbered event feeds ("ESPN+ 03", "PPV 12") and anything with a time in it are separate channels.
        if (n.length < 2 || clockRx.containsMatchIn(name)) return ""
        return n
    }
    private val nonWordRx = Regex("[^\\p{L}\\p{N}]+")
    private val clockRx = Regex("\\d{1,2}:\\d{2}")
    private val q4kRx = Regex("4k|uhd", RegexOption.IGNORE_CASE)
    private val qFhdRx = Regex("fhd|1080", RegexOption.IGNORE_CASE)
    private val qHdRx = Regex("\\bhd\\b|720", RegexOption.IGNORE_CASE)
    private fun quality(n: String) = when { q4kRx.containsMatchIn(n) -> 0; qFhdRx.containsMatchIn(n) -> 1; qHdRx.containsMatchIn(n) -> 2; else -> 3 }

    // ---------------------------------------------------------------- categories
    private val rules = listOf(
        "Adult" to Regex("xxx|adult|18\\+|for adults", RegexOption.IGNORE_CASE),
        "Events & PPV" to Regex("\\bppv\\b|pay.?per.?view|\\bevents?\\b|espn\\+|dazn|flo ?sports|league pass|sunday ticket|nfl\\+|peacock events|fite|ufc fight pass|mlb\\.?tv|nhl\\.?tv|live event", RegexOption.IGNORE_CASE),
        "Sports" to Regex("sport|espn|fox ?sports|\\bnfl\\b|\\bnba\\b|\\bmlb\\b|\\bnhl\\b|golf|tennis|soccer|futbol|fútbol|football|bein|sky ?sports|tsn|sportsnet|\\bufc\\b|wwe|boxing|racing|f1|nascar|cricket|rugby", RegexOption.IGNORE_CASE),
        "News" to Regex("news|noticias|cnn|msnbc|fox news|bbc world|weather|cnbc|bloomberg|c-span|sky news|al jazeera", RegexOption.IGNORE_CASE),
        "Kids" to Regex("kids|cartoon|disney|nick|junior|boomerang|baby|infantil|pbs kids|toon", RegexOption.IGNORE_CASE),
        "24/7" to Regex("24/7|24-7|\\b247\\b", RegexOption.IGNORE_CASE),
        "Movies" to Regex("movie|cinema|cine|film|hbo|showtime|starz|cinemax|\\bmgm|\\btcm\\b|epix|paramount\\+", RegexOption.IGNORE_CASE),
        "Series" to Regex("series|sitcom|\\bshows?\\b", RegexOption.IGNORE_CASE),
        "Music" to Regex("music|musica|música|\\bmtv\\b|vh1|\\bcmt\\b|radio|hits|karaoke", RegexOption.IGNORE_CASE),
        "Documentary" to Regex("docu|discovery|history|nat ?geo|national geographic|animal planet|science|smithsonian", RegexOption.IGNORE_CASE),
        "Religious" to Regex("relig|church|gospel|christian|catholic|islam|quran|god tv|tbn|ewtn", RegexOption.IGNORE_CASE),
        "Local" to Regex("local|\\babc\\b|\\bcbs\\b|\\bnbc\\b|\\bfox\\b \\d|\\bpbs\\b|\\bcw\\b|affiliates?", RegexOption.IGNORE_CASE),
        "Español" to Regex("españ|espan|spanish|latino|latin|mexic|telemundo|univision|\\bes\\b|\\bmx\\b|hispan", RegexOption.IGNORE_CASE),
        // Countries are handled by regionOf() first; this only catches groups that say so in words.
        "International" to Regex("international|\\bex-?yu\\b|\\barab|\\basia\\b|\\bafrica\\b|caribbean", RegexOption.IGNORE_CASE),
        "Entertainment" to Regex("entertain|general|variety|lifestyle|reality|comedy|drama|\\bamc\\b|\\btnt\\b|\\btbs\\b|usa network|bravo|\\bfx\\b", RegexOption.IGNORE_CASE),
    )
    // ---------------------------------------------------------------- countries
    // "BIH: RTV Zenica", "|UK| Sky One", "USA - Sports", "[FR] TF1": the country code in front of the group or name.
    private val regionRx = Regex("""^\s*[\[|(]?\s*([A-Z]{2,3}|EX-?YU|LATAM|ARAB)\s*[\]|:)\-–]""")
    private val notCountry = setOf("TV", "HD", "SD", "FHD", "UHD", "VIP", "PPV", "NEW", "THE", "ALL", "BOX", "MIX", "ESP", "NBA", "NFL", "NHL", "MLB", "UFC", "WWE", "AEW", "MLS", "EPL", "NCAA", "F1")
    private val iso2: Set<String> by lazy { java.util.Locale.getISOCountries().toSet() }
    private val iso3 by lazy { java.util.Locale.getISOCountries().associateBy { runCatching { java.util.Locale("", it).isO3Country }.getOrDefault("") } }
    private val spanishCountries = setOf("ES", "MX", "AR", "CO", "CL", "PE", "VE", "EC", "GT", "CU", "BO", "DO", "HN", "PY", "SV", "NI", "CR", "PA", "UY", "PR")
    /** Your country's codes ("US", "USA", plus "EN"): channels with these, or with none, are yours. */
    private val home: Set<String> by lazy {
        val c = java.util.Locale.getDefault().country.uppercase().ifEmpty { "US" }
        setOfNotNull(c, runCatching { java.util.Locale("", c).isO3Country.uppercase() }.getOrNull(), "EN", "ENG") +
            (if (c == "US") setOf("US", "USA", "AM") else emptySet())
    }
    /** The country code in front of a channel's group or name ("BA" for "BIH:"), or null for none or your own. */
    fun regionOf(ch: Channel): String? {
        for (text in listOfNotNull(ch.origGroup ?: ch.group, ch.name)) {
            val raw = regionRx.find(text)?.groupValues?.get(1)?.uppercase()?.replace("-", "") ?: continue
            if (raw in notCountry) continue
            if (raw in home) return null
            when (raw) { "EXYU" -> return "EXYU"; "LATAM" -> return "LATAM"; "ARAB" -> return "ARAB"; "UK" -> return "GB" }
            if (raw.length == 2 && raw in iso2) return raw
            iso3[raw]?.let { return if (it in home) null else it }
        }
        return null
    }
    /** "International · Bosnia" style group for a foreign channel; Spanish-speaking countries go to Español. */
    private fun foreignGroup(region: String): String = when {
        region in spanishCountries || region == "LATAM" -> "Español"
        region == "EXYU" -> "International · Ex-Yu"
        region == "ARAB" -> "International · Arabic"
        else -> "International · " + java.util.Locale("", region).getDisplayCountry(java.util.Locale.US).ifEmpty { region }
    }

    fun categoryOf(ch: Channel, ai: Map<String, String> = map(AI)): String {
        val g = ch.origGroup ?: ch.group
        // Foreign channels first: never in your Sports or Entertainment, one group per country instead.
        if (rules[0].second.containsMatchIn(g)) return "Adult"
        regionOf(ch)?.let { return foreignGroup(it) }
        ai[g]?.let { if (it in categories && it != "International") return it }
        rules.firstOrNull { it.second.containsMatchIn(g) }?.let { return it.first }
        rules.firstOrNull { it.second.containsMatchIn(ch.name) }?.let { return it.first }
        return "Entertainment"
    }

    /** Applies duplicates, categories and your edits (blocking: big playlists take a moment). */
    fun apply(list: List<Channel>): List<Channel> {
        var out = list
        if (Opt.bool(DEDUP, true)) {
            // Only the same channel in the same country merges: US CNN and UK CNN are different channels (merging them
            // hid whichever came second).
            val keyed = out.withIndex().groupBy { iv -> dedupKey(iv.value.name).let { k -> if (k.isEmpty()) "#" + iv.index else (regionOf(iv.value) ?: "") + "|" + k } }
            val bk = HashMap<String, List<String>>()
            out = keyed.values.map { dupes ->
                val sorted = dupes.sortedWith(compareBy({ quality(it.value.name) }, { it.index }))
                val keep = dupes.first().value   // keep the first one's place, name and key; best quality plays first
                val best = sorted.first().value
                val urls = sorted.map { it.value.url }.distinct()
                if (urls.size > 1) bk[best.url] = urls.drop(1)
                (dupes.first().index) to keep.copy(url = best.url, logo = keep.logo ?: sorted.firstNotNullOfOrNull { it.value.logo },
                    tvgId = keep.tvgId ?: sorted.firstNotNullOfOrNull { it.value.tvgId })
            }.sortedBy { it.first }.map { it.second }
            backups = bk
        } else backups = emptyMap()
        val ai = map(AI)
        val smart = Opt.bool(SMART, false)
        val rename = map(RENAME); val move = map(MOVE)
        out = out.map { ch ->
            val g = move[ch.key] ?: (if (smart) categoryOf(ch, ai) else ch.group).let { rename[it] ?: it }
            if (g == ch.group) ch else ch.copy(group = g, origGroup = ch.origGroup ?: ch.group)
        }
        return out
    }

    // ---------------------------------------------------------------- Claude
    private val schema = JsonOutputFormat.Schema.builder()
        .putAdditionalProperty("type", JsonValue.from("object"))
        .putAdditionalProperty("properties", JsonValue.from(mapOf("c" to mapOf("type" to "array", "items" to mapOf("type" to "string", "enum" to categories)))))
        .putAdditionalProperty("required", JsonValue.from(listOf("c")))
        .putAdditionalProperty("additionalProperties", JsonValue.from(false))
        .build()

    /**
     * Claude sorts your playlist's groups into categories (one request per 150 groups, with a few channel names each so
     * "VIP 3" style groups can be understood). Turns smart categories on. Returns how many groups it sorted.
     */
    fun aiSort(list: List<Channel>): Int {
        if (!Ai.any) throw Exception("Add your AI key in Settings > Accounts > Services first.")
        val groups = list.groupBy { it.origGroup ?: it.group }
        val result = HashMap(map(AI))
        for (chunk in groups.keys.toList().chunked(150)) {
            val lines = chunk.map { g -> g + " — e.g. " + groups[g].orEmpty().take(4).joinToString(", ") { it.name } }
            val params = MessageCreateParams.builder().cacheControl(AiPicks.CACHE)
                .forTask(AiModels.Task.PLAYLIST).maxTokens(8000L)
                .outputConfig(OutputConfig.builder().effort(AiModels.effort(AiModels.Task.PLAYLIST)).format(JsonOutputFormat.builder().schema(schema).build()).build())
                .system("You organize IPTV playlists. For each input line (a group name and some of its channels) pick the best category. " +
                    "Return one category per line, same order, in the array c. Events & PPV is for event-only feeds (PPV, ESPN+, DAZN, league passes, numbered event channels).")
                .addUserMessage(JSONArray(lines).toString())
                .build()
            val text = Ai.text(params)
            val a = JSONObject(text).getJSONArray("c")
            if (a.length() == chunk.size) chunk.forEachIndexed { i, g -> result[g] = a.getString(i) }
        }
        putMap(AI, result); Opt.set(SMART, true)
        return result.size
    }
    fun clearAi() = Opt.set(AI, "{}")
}
