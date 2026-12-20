package com.example.tvhub

import com.anthropic.core.JsonValue
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import org.json.JSONArray
import org.json.JSONObject

/**
 * Claude picks the channels in the user's own lineup that show a game: it reads the networks ESPN lists, the
 * channel names (local affiliates, event channels like "NFL 04: Chiefs vs Bills", regional sports networks) and
 * what the guide says is on at game time. Uses the user's Anthropic key; without one the name rules are used.
 */
object SportsAi {
    private val sportsGroupRx = Regex("(?i)sport|espn|fox ?sports|bein|dazn|nfl|nba|mlb|nhl|ppv|event")

    data class Pick(val channel: Channel, val why: String)
    private val cache = HashMap<String, Pair<Long, List<Pick>>>()

    private val schema by lazy { JsonOutputFormat.Schema.builder()
        .putAdditionalProperty("type", JsonValue.from("object"))
        .putAdditionalProperty("properties", JsonValue.from(mapOf("picks" to mapOf("type" to "array", "items" to mapOf("type" to "object",
            "properties" to mapOf("i" to mapOf("type" to "integer"), "why" to mapOf("type" to "string")), "required" to listOf("i", "why"), "additionalProperties" to false)))))
        .putAdditionalProperty("required", JsonValue.from(listOf("picks")))
        .putAdditionalProperty("additionalProperties", JsonValue.from(false))
        .build() }

    /** Likely channels, a few hundred at most: network names, team/league words, event channels, guide hits. */
    private fun candidates(live: LiveViewModel, m: Espn.Match): List<Channel> {
        val lineup = live.allChannels.distinctBy { it.key }
        val words = (m.channels.map { normalizeChannelName(it) } + listOfNotNull(m.away, m.home).flatMap { listOf(it.nick, it.short, it.name.substringBeforeLast(' ')) } +
            listOf(m.league, m.league.substringBefore(' '))).map { it.lowercase().filter { c -> c.isLetterOrDigit() } }.filter { it.length >= 2 }.toSet()
        val byName = lineup.filter { ch -> val n = normalizeChannelName(ch.name).lowercase().filter { it.isLetterOrDigit() } + " " + ch.group.lowercase()
            words.any { w -> n.contains(w) } }
        val sportsGroups = lineup.filter { sportsGroupRx.containsMatchIn(it.group + " " + it.name) }
        val guide = listOfNotNull(m.away?.nick, m.home?.nick).filter { it.length > 2 }.flatMap { live.searchLive(it).second }
            .filter { kotlin.math.abs(it.programme.start - m.start) < 4 * 3_600_000L }.map { it.channel }
        return (knownChannels(live, m) + guide + byName + sportsGroups).distinctBy { it.key }.take(250)
    }

    /** Best channels for [m], best first (blocking). Falls back to the name rules without a key or on error. */
    fun channels(live: LiveViewModel, m: Espn.Match): List<Pick> {
        synchronized(cache) { cache[m.id]?.let { (at, l) -> if (System.currentTimeMillis() - at < 30 * 60_000L) return l } }
        // TheSportsDB's TV listings (with your key) come first: they name the broadcaster.
        val official = if (SportsDb.on) runCatching {
            val nets = SportsDb.findEvent(m)?.id?.let { SportsDb.eventTv(it) }.orEmpty().map { normalizeChannelName(it) }.filter { it.length >= 2 }
            live.channels.distinctBy { it.key }.filter { ch -> normalizeChannelName(ch.name).let { n -> nets.any { it == n } } }
                .map { Pick(it, "Official TV listing (TheSportsDB)") }
        }.getOrDefault(emptyList()) else emptyList()
        val listed = official + Sports.listedChannels(live, m).map { Pick(it, "TV listings (TheSportsDB)") }
        val rules = (listed + knownChannels(live, m).map { Pick(it, "Listed network or matching name") }).distinctBy { it.channel.key }
        if (!Ai.any) return rules
        val cands = candidates(live, m)
        if (cands.isEmpty()) return rules
        val fmt = java.text.SimpleDateFormat("EEE MMM d, h:mm a z", java.util.Locale.US)
        val lines = cands.mapIndexed { i, ch ->
            val now = live.programmesFor(ch).firstOrNull { it.start <= m.start + 30 * 60_000L && it.end > m.start }?.title
            "$i | ${ch.name} | ${ch.group}" + (now?.let { " | at game time: $it" } ?: "")
        }
        val prompt = "Game: ${m.title} (${m.league}), starts ${fmt.format(java.util.Date(m.start))}, status ${m.status}. " +
            "TV networks: ${m.channels.joinToString().ifEmpty { "unknown" }}. Device region: ${java.util.Locale.getDefault().country}.\n" +
            "Channels (index | name | group | guide):\n" + lines.joinToString("\n")
        val picks = runCatching {
            val params = MessageCreateParams.builder().cacheControl(AiPicks.CACHE)
                .forTask(AiModels.Task.SPORTS).maxTokens(8000L)
                .outputConfig(OutputConfig.builder().effort(AiModels.effort(AiModels.Task.SPORTS)).format(JsonOutputFormat.builder().schema(schema).build()).build())
                .system("You find which IPTV channels show a sports game. Pick only channels that will really carry it: the listed national networks " +
                    "(match names like 'US: ESPN 2 HD' to ESPN2), the local affiliate of a broadcast network for the user's region or the teams' markets, " +
                    "regional sports networks of either team, league channels, and event/PPV channels whose name or guide entry is this game. " +
                    "Never pick a different sport's or league's channel, kids or entertainment channels with similar words, or 'Disney+'/'Peacock'-style " +
                    "streaming names. Best first; at most 8. 'why' is 3-8 words. Return an empty list when none fit.")
                .addUserMessage(prompt).build()
            val text = Ai.text(params)
            val a = JSONObject(text).getJSONArray("picks")
            (0 until a.length()).map { a.getJSONObject(it) }.mapNotNull { o -> cands.getOrNull(o.optInt("i", -1))?.let { Pick(it, o.optString("why")) } }
        }.getOrNull() ?: return rules
        val out = picks.ifEmpty { rules }
        synchronized(cache) { cache[m.id] = System.currentTimeMillis() to out }
        return out
    }
}
