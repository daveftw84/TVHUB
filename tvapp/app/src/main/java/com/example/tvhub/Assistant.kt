package com.example.tvhub

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.ToolResultBlockParam
import com.anthropic.models.messages.WebSearchTool20260209
import com.anthropic.models.messages.TextBlockParam
import com.anthropic.models.messages.CacheControlEphemeral
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The TV Hub assistant (Claude, with your own Anthropic API key): ask for anything in plain words and it
 * acts in the app. "Let's binge The Boys", "what channel is the Dodgers game on?", "play every football game
 * right now", "make me a playlist of every Disney movie and show and keep it updated", "party mode, 90s hip hop",
 * "what else has this actor been in?", "how is Kid Mode set up?". It plays things, finds live games, makes and
 * edits Trakt lists and Home rows, runs party mode as the DJ, moves around the menus and looks after Kid Mode.
 * TV Hub runs the conversation loop itself because every action happens on this device.
 */
object Assistant {
    /** [actions]: buttons under an answer ("▶ Tune in: ESPN"). */
    data class Line(val fromUser: Boolean, val text: String, val actions: List<Pair<String, suspend () -> Unit>> = emptyList())

    val chat = mutableStateListOf<Line>()
    var busy by mutableStateOf(false)
        private set
    var open by mutableStateOf(false)

    /** The app guide and every setting (assets), so technical questions and settings are answered from what the app really has. */
    var knowledge: String = ""

    /** Runs a tool on the device (set by the app). Returns text for Claude. */
    var actions: (suspend (name: String, input: JSONObject) -> String)? = null

    private val history = ArrayList<MessageParam>()
    /** Where each of your requests starts in [history], so old turns are dropped whole (never cutting a tool call from its result). */
    private val turnStarts = ArrayList<Int>()
    private var client: AnthropicClient? = null
    private var clientKey = ""
    private fun client(): AnthropicClient {
        val k = AiPicks.apiKey
        if (client == null || clientKey != k) { client = AiPicks.newClient(k); clientKey = k }
        return client!!
    }

    fun clear() { chat.clear(); history.clear(); turnStarts.clear() }

    private fun prop(type: String, desc: String, extra: Map<String, Any> = emptyMap()) = JsonValue.from(mapOf("type" to type, "description" to desc) + extra)
    private fun tool(name: String, desc: String, props: Map<String, JsonValue>, required: List<String>): Tool =
        Tool.builder().name(name).description(desc).inputSchema(Tool.InputSchema.builder()
            .properties(Tool.InputSchema.Properties.builder().apply { props.forEach { (k, v) -> putAdditionalProperty(k, v) } }.build())
            .required(required).build()).build()

    private val tools: List<Tool> by lazy {
        val titleItem = mapOf("type" to "object", "properties" to mapOf(
            "title" to mapOf("type" to "string"), "year" to mapOf("type" to "integer"), "type" to mapOf("type" to "string", "enum" to listOf("movie", "show"))),
            "required" to listOf("title"))
        listOf(
            tool("navigate", "Open a screen in TV Hub.", mapOf(
                "screen" to prop("string", "Where to go", mapOf("enum" to listOf("home", "live", "guide", "library", "trakt", "youtube", "music", "games", "sports", "recordings", "files", "web", "settings")))), listOf("screen")),
            tool("search_media", "Search the user's Plex libraries (and Live TV channel names). Returns rating keys, titles, years, types and whether watched.",
                mapOf("query" to prop("string", "Title or words to search")), listOf("query")),
            tool("play_plex", "Play something from Plex. For a show, mode next_episode plays the next unwatched episode (use it for 'binge'); resume continues; start plays from the beginning; a season/episode can be given.",
                mapOf("rating_key" to prop("string", "From search_media"), "mode" to prop("string", "How to play", mapOf("enum" to listOf("next_episode", "resume", "start"))),
                    "season" to prop("integer", "Season number (optional)"), "episode" to prop("integer", "Episode number (optional)")), listOf("rating_key", "mode")),
            tool("find_live", "Find what's on Live TV now and soon: games (team, league like NFL, NBA, Premier League, 'football'), shows, news. Searches the TV guide and the event channels' names. Returns channel keys.",
                mapOf("query" to prop("string", "What to look for, e.g. 'Dodgers', 'football', 'Sky News'")), listOf("query")),
            tool("play_channels", "Play one or more Live TV channels. With 2 or more they play side by side (picture-in-picture / multiview).",
                mapOf("channel_keys" to JsonValue.from(mapOf("type" to "array", "items" to mapOf("type" to "string"), "description" to "Channel keys from find_live"))), listOf("channel_keys")),
            tool("play_youtube", "Search YouTube and play the best match.", mapOf("query" to prop("string", "What to play")), listOf("query")),
            tool("play_music", "Search YouTube Music and play songs (a song, artist, album or mood).", mapOf("query" to prop("string", "What to play")), listOf("query")),
            tool("party_mode", "Start or stop party mode: you are the DJ. Pick the songs yourself (\"Artist - Title\", 15-30 of them, flowing well), and write a short, fun DJ intro to be spoken. Shows full-screen visuals and lyrics.",
                mapOf("action" to prop("string", "start or stop", mapOf("enum" to listOf("start", "stop"))), "vibe" to prop("string", "The party's mood"),
                    "songs" to JsonValue.from(mapOf("type" to "array", "items" to mapOf("type" to "string"))), "dj_intro" to prop("string", "What the DJ says first (1-2 sentences)")), listOf("action")),
            tool("trakt_list", "Create, add to, remove from or show the user's Trakt lists (their playlists).",
                mapOf("action" to prop("string", "What to do", mapOf("enum" to listOf("create", "add", "remove", "show", "list_all"))), "list_name" to prop("string", "The list's name"),
                    "titles" to JsonValue.from(mapOf("type" to "array", "items" to titleItem))), listOf("action")),
            tool("auto_playlist", "Make a self-updating playlist from the user's Plex: every title whose studio or network matches a word (e.g. 'Disney', 'Marvel', 'HBO', 'Pixar'), and/or a genre. Shows as a Home row and, if sync_to_trakt, is kept in a Trakt list of the same name. It updates itself whenever new titles arrive.",
                mapOf("name" to prop("string", "Playlist name"), "studio_or_network" to prop("string", "Word to match (optional)"), "genre" to prop("string", "Genre (optional)"),
                    "sync_to_trakt" to prop("boolean", "Also keep a Trakt list updated")), listOf("name")),
            tool("home_rows", "Show, hide or list the rows on the Home screen.",
                mapOf("action" to prop("string", "What to do", mapOf("enum" to listOf("list", "show", "hide"))), "row" to prop("string", "Row name, as listed")), listOf("action")),
            tool("kid_mode", "See or change Kid Mode for the family: start Kid Mode now (switches to the kids profile; value = an optional focus like 'PBS' so live channels, Plex cartoons and YouTube are only that), set or clear the focus, status, recent activity (what the kids watched), set the age level, allow or block a source, approve a YouTube channel for kids. (Kid Mode's PIN can only be changed in Settings.)",
                mapOf("action" to prop("string", "What to do", mapOf("enum" to listOf("start", "set_focus", "status", "activity", "set_age", "allow_source", "block_source", "approve_youtube"))),
                    "value" to prop("string", "Focus word (e.g. PBS, Disney), age (little, kids, preteen, teen), source (plex, live, youtube, games, music) or YouTube channel name")), listOf("action")),
            tool("set_reminder", "Remind the user when a show, movie or game starts on Live TV (a notification on the TV and phone). Give the title; optionally the channel key from find_live.",
                mapOf("title" to prop("string", "Programme or game title as in the guide"), "channel_key" to prop("string", "Channel key (optional)")), listOf("title")),
            tool("record", "Record from Live TV: now (what's on a channel), a future programme (scheduled; records start to end with the user's padding), or a series (every airing, including episodes that haven't aired yet, checked as the guide grows). list shows what's scheduled and the series rules; stop_series removes a rule.",
                mapOf("action" to prop("string", "What to do", mapOf("enum" to listOf("record", "series", "stop_series", "list"))), "title" to prop("string", "Programme or game title (omit to record what's on now)"),
                    "channel_key" to prop("string", "Channel key from find_live (optional: only that channel)")), listOf("action")),
            tool("auto_download", "Favorite shows on Plex downloaded automatically: every episode now and each new episode when it arrives (also added to the Trakt collection). add/remove need the show's rating_key from search_media; run downloads anything missing now.",
                mapOf("action" to prop("string", "What to do", mapOf("enum" to listOf("add", "remove", "list", "run"))), "rating_key" to prop("string", "The show's rating key"),
                    "title" to prop("string", "The show's title")), listOf("action")),
            tool("change_setting", "Change one TV Hub setting. Use the exact key and an allowed value from the settings list in your instructions (value \"?\" just reads the current value). Player settings apply after restart_player.",
                mapOf("key" to prop("string", "Setting key"), "value" to prop("string", "New value (a choice id, true/false, a number, or text)")), listOf("key", "value")),
            tool("diagnose_playback", "Check what's playing now for buffering and stutter: stalls, seconds stalled, buffer ahead, a 5-second connection speed test vs the stream's bitrate, dropped frames, decoder, resolution, current player settings, and the recommended buffer size for this device and connection.",
                emptyMap(), emptyList()),
            tool("restart_player", "Restart TV Hub's player so changed player settings take effect, coming back to the same channel (Live TV) or the library. Takes a few seconds.",
                mapOf("screen" to prop("string", "Where to come back", mapOf("enum" to listOf("live", "library")))), emptyList()),
            tool("whats_on", "What the user is watching or listening to right now, and their Continue Watching.", emptyMap(), emptyList()),
            tool("scene", "What's on screen right now with the dialogue: the Plex title, episode and position with the last minutes of dialogue (subtitles), the live channel and programme with captions, and for a live game the score and the latest plays (scoring plays, drives). Use it for 'what did she say?', 'who is that?', 'where is Luke during all this?', 'what did I miss?', 'how did the Raiders score?'. Answer from it plus what you know of the movie/show (avoid spoilers past the current point unless asked).",
                mapOf("minutes" to prop("integer", "How many minutes of dialogue to read back (default 4; up to 30 for 'what did I miss')")), emptyList()),
            tool("game_setup", "Game setup: the device, GPU (OpenGL ES, Vulkan), RAM, detected power tier, connected controllers and the custom button map, the game graphics settings (game_tier, game_upscale, player_picture) and installed emulator cores. Use it to recommend and then change_setting the right controller, core and graphics settings (and to explain drivers).",
                emptyMap(), emptyList()),
            tool("friends", "TV Hub friends: list them with who is online and what they're watching or playing, add one by friend code, show this device's invite (QR + messaging apps), open the Friends panel, invite a friend (by name) to the current watch party or online game, or join what a friend is doing.",
                mapOf("action" to prop("string", "What to do", mapOf("enum" to listOf("list", "add", "share", "open", "invite", "join"))),
                    "code" to prop("string", "Friend code, for add"), "name" to prop("string", "Friend's name, for invite / join")), listOf("action")),
            tool("watch_party", "Watch party (up to 3 people, anywhere): start one with what's playing, invite friends (WhatsApp, Telegram, Discord, Messenger, Signal, SMS or a QR code), join with a code, share what's playing now, or leave. Each person plays it from their own Plex / channels / YouTube; play, pause and seeking stay together.",
                mapOf("action" to prop("string", "What to do", mapOf("enum" to listOf("start", "invite", "join", "share", "leave", "status"))),
                    "code" to prop("string", "Party code to join")), listOf("action")),
            tool("network_check", "Network check: compares the internet provider's DNS with Cloudflare DNS (1.1.1.1) for the IPTV/Plex server, tries connecting straight to it, and measures speed to Cloudflare and to the stream. Returns a verdict: whether turning on Cloudflare DNS fixes it, whether a VPN is needed, or neither. Use it for 'channels won't load', 'will 1.1.1.1 help', 'do I need a VPN', and with diagnose_playback for buffering.",
                mapOf("host" to prop("string", "A server or link to check (optional; default: the active playlist's server and the Plex server)")), emptyList()),
            tool("my_channel", "The user's own TV channels that play on a schedule like real TV (My Channels). create: make one from sources; add_source; list; watch (start one); delete. Source kinds: plex_genre (value = genre name, e.g. Horror), plex_studio (studio or network, e.g. Pixar, NBC), plex_collection (collection name), plex_library (library name), plex_language (language code, e.g. es), plex_title (a show or movie title), trakt_watchlist, trakt_collection, trakt_list (list name), youtube_channel (name or link), youtube_playlist (link), youtube_search (words), live (live channel or group name contains).",
                mapOf("action" to prop("string", "What to do", mapOf("enum" to listOf("create", "add_source", "list", "watch", "delete"))),
                    "name" to prop("string", "Channel name"),
                    "sources" to JsonValue.from(mapOf("type" to "array", "description" to "Sources for create/add_source", "items" to mapOf("type" to "object",
                        "properties" to mapOf("kind" to mapOf("type" to "string", "description" to "Source kind"),
                            "value" to mapOf("type" to "string", "description" to "Name, link, words or code")), "required" to listOf("kind")))),
                    "shuffle" to prop("boolean", "Shuffle titles (default true)")), listOf("action")),
            tool("twitch", "Twitch: find live streams (by channel name or game) and open one in the Twitch app. Needs Twitch keys in Settings > Services.",
                mapOf("query" to prop("string", "Channel or game; empty = top live streams"), "open" to prop("boolean", "Open the best match now")), emptyList()),
            tool("apps", "Android apps and games installed on this device: list them (optionally only games), open one by name, or show the All apps / Games screen.",
                mapOf("action" to prop("string", "What to do", mapOf("enum" to listOf("list", "list_games", "open", "show_all", "show_games"))),
                    "name" to prop("string", "App name, for open")), listOf("action")),
            tool("open_web", "Open a web page (or search words) in TV Hub's web browser. It spots the videos and live streams a page plays and offers Play full screen and Save, so use it when the user wants to watch a video from a site.", mapOf("url" to prop("string", "Link or search words")), listOf("url")),
            tool("addon_streams", "Find streams for a movie or episode in the user's Stremio add-ons (by IMDb id) and open the page listing them.",
                mapOf("title" to prop("string", "Movie or show title"), "imdb" to prop("string", "IMDb id like tt0111161 (optional; found from the title otherwise)"),
                    "type" to prop("string", "movie or series", mapOf("enum" to listOf("movie", "series")))), listOf("title")),
        )
    }

    private const val SYSTEM = "You are TV Hub's assistant, living inside a TV app (Android TV / Fire TV / phones). You can act in the app with tools: " +
        "play from the user's Plex, find and play Live TV (including several channels side by side), play YouTube and music, run party mode as the DJ, " +
        "set reminders, recordings and series recordings for Live TV, make the user's own TV channels from anything (my_channel), answer questions about what's playing (scene: dialogue, plot, where a character is, live game plays), help with games (controllers, cores, graphics settings and drivers, and where to go next), check the network (Cloudflare DNS vs VPN), open Twitch, web pages and add-on streams, download favorite shows automatically, answer technical questions about TV Hub and the services it uses, change any setting, diagnose buffering and fix it, make and edit Trakt lists and self-updating playlists, change Home rows, move between screens, and look after Kid Mode for parents (e.g. 'start Kid Mode with only PBS' = kid_mode start with value PBS). " +
        "Use web search for facts you aren't sure of (cast, release dates, sports schedules, news). Prefer doing over asking: when the request is clear, " +
        "act, then say briefly what you did. If several matches are equally likely, pick the best one and mention the others. Keep replies short; " +
        "they're read on a TV. Content only plays through the user's own accounts (their Plex sign-in, their channels); never offer other sources. " +
        "For buffering: run diagnose_playback, explain the cause in one or two sentences, apply the fitting quick fix with change_setting " +
        "(usually the recommended buffer size; then Cloudflare DNS, Force HLS or auto reconnect; decoder or tunneling for dropped frames), " +
        "then restart_player, and say what you changed so the user can undo it. When asked about a setting, give its menu path and current choices. " +
        "Never ask for or repeat API keys or passwords. Answer in the language the user writes in (Spanish when they write Spanish), " +
        "and when the app is in Spanish, name menus and settings by their Spanish names."

    private val SPORTY = Regex("(?i)\\b(game|games|match|score|scores|playing|play|plays|channel|vs\\.?|versus|fight|race|kick ?off|tip ?off|partido|juego|canal|marcador)\\b")
    private val CLOSE = Regex("(?i)\\b(close|tight|exciting|best|good|competitive|reñidos?|emocionantes?)\\b")
    private val NEXT = Regex("(?i)\\b(next|upcoming|próximo|proximo)\\b")
    private val STOP = setOf("what", "which", "channel", "the", "game", "games", "tonight", "today", "who", "playing", "plays", "score", "scores",
        "when", "match", "and", "are", "for", "from", "with", "what's", "whats", "watch", "can", "put", "show", "next", "this", "that", "where",
        "partido", "juego", "canal", "hoy", "que", "qué", "esta", "noche", "los", "las", "del", "play", "does", "they", "any", "there")

    /** A sports answer from ESPN, TheSportsDB listings and your channels, with buttons to tune in. Null when it isn't one. */
    private suspend fun localSports(text: String): Line? {
        if (!SPORTY.containsMatchIn(text)) return null
        val words = text.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").split(' ').filter { it.length > 2 && it !in STOP }
        val games = withContext(Dispatchers.IO) { runCatching { Espn.todayCached() }.getOrNull() }.orEmpty().values.flatten().flatMap { it.second }
        // "What close games are on right now?": live games ranked by how exciting they are.
        val closeAsk = CLOSE.containsMatchIn(text) && Regex("(?i)\\b(now|on|right now|live|ahora)\\b").containsMatchIn(text)
        val named = words.filterNot { CLOSE.matches(it) || NEXT.matches(it) || it in setOf("now", "live", "right", "ahora") }
        val hits = if (closeAsk && named.isEmpty()) games.filter { it.live }.sortedByDescending { SportsCenter.excitement(it, emptyList()) }.take(4)
            else if (named.isEmpty()) return null
            else games.filter { m -> val t = (m.title + " " + m.league).lowercase(); named.any { w -> t.contains(w) } }
                .sortedBy { when (it.state) { "in" -> 0; "pre" -> 1; else -> 2 } }.take(4)
        if (hits.isEmpty() && closeAsk && named.isEmpty()) return Line(false, Ui.tr("No games are live right now."))
        // "When do the Dodgers play next?": not today, so the team's own schedule (your teams on ESPN, else TheSportsDB).
        if (hits.isEmpty() && NEXT.containsMatchIn(text)) return withContext(Dispatchers.IO) { nextGame(named) }
        if (hits.isEmpty()) return null
        val buttons = ArrayList<Pair<String, suspend () -> Unit>>()
        val lines = hits.map { m ->
            val found = runCatching { actions?.invoke("find_live", JSONObject().put("query", m.title)) }.getOrNull().orEmpty()
            val chans = runCatching { org.json.JSONArray(found) }.getOrNull()?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
                .filter { it.optString("what").isNotBlank() }.take(3)
            chans.forEach { c ->
                val key = c.optString("channel_key"); val name = c.optString("channel")
                if (key.isNotEmpty() && buttons.size < 4) buttons += ("▶ " + Ui.tr("Tune in: {0}", name)) to suspend {
                    actions?.invoke("play_channels", JSONObject().put("channel_keys", org.json.JSONArray(listOf(key)))); Unit
                }
            }
            val score = listOfNotNull(m.away, m.home).takeIf { m.state != "pre" }?.joinToString(" – ") { t -> "${t.name} ${t.score ?: ""}".trim() }
            listOfNotNull(m.title + " (" + m.league + ")", score, m.status,
                if (chans.isNotEmpty()) Ui.tr("On: {0}", chans.joinToString(", ") { it.optString("channel") }) else Ui.tr("Not on your channels right now.")
            ).joinToString("\n")
        }
        return Line(false, lines.joinToString("\n\n"), buttons)
    }

    private fun nextGame(words: List<String>): Line? {
        val fmt = java.text.SimpleDateFormat("EEE d MMM, h:mm a", java.util.Locale.getDefault())
        FavTeams.all().firstOrNull { t -> words.any { t.name.lowercase().contains(it) } }?.let { t ->
            val g = runCatching { Espn.nextGame(t) }.getOrNull() ?: return Line(false, Ui.tr("{0} has no upcoming game listed.", t.name))
            return Line(false, listOfNotNull(g.title + " (" + t.league + ")", if (g.live) "🔴 " + g.status else fmt.format(java.util.Date(g.start)),
                g.channels.takeIf { it.isNotEmpty() }?.let { "📺 " + it.joinToString() }).joinToString("\n"))
        }
        if (!SportsDb.on) return null
        val team = runCatching { SportsDb.searchTeam(words.joinToString(" ")) ?: words.firstNotNullOfOrNull { SportsDb.searchTeam(it) } }.getOrNull() ?: return null
        val e = runCatching { SportsDb.nextGames(team.id) }.getOrNull()?.firstOrNull() ?: return Line(false, Ui.tr("{0} has no upcoming game listed.", team.name))
        return Line(false, e.title + " (" + e.league + ")\n" + fmt.format(java.util.Date(e.start)))
    }

    /** Sends [text] and runs Claude's tool calls until it answers. */
    suspend fun send(text: String) {
        if (busy || text.isBlank()) return
        // Sports questions ("What channel is the Lakers game on?") are answered from the app's own data: ESPN's scoreboard,
        // TheSportsDB's TV listings and your channels. No AI, no web search; works without any key.
        localSports(text)?.let { ans -> chat += Line(true, text); chat += ans; return }
        if (AiPicks.apiKey.isEmpty()) { chat += Line(false, "Add your Anthropic API key in Settings > App Behavior > AI first."); return }
        busy = true
        chat += Line(true, text)
        // Keep the last 8 requests: drop older ones whole.
        if (turnStarts.size >= 8) {
            val cut = turnStarts[turnStarts.size - 7]
            repeat(cut) { history.removeAt(0) }
            val kept = turnStarts.drop(turnStarts.size - 7).map { it - cut }
            turnStarts.clear(); turnStarts += kept
        }
        turnStarts += history.size
        history += MessageParam.ofUser(com.anthropic.models.messages.UserMessageParam.builder().content(text).build())
        try {
            for (round in 0 until 12) {
                val params = MessageCreateParams.builder().cacheControl(AiPicks.CACHE)
                    .forTask(AiModels.Task.ASSISTANT)
                    .maxTokens(16000L)
                    .systemOfTextBlockParams(listOf(TextBlockParam.builder().text("Today is " + java.text.SimpleDateFormat("EEEE d MMMM yyyy", java.util.Locale.US).format(java.util.Date()) + ". " + SYSTEM + "\n\n" + knowledge)
                        .cacheControl(CacheControlEphemeral.builder().build()).build()))
                    .outputConfig(OutputConfig.builder().effort(AiModels.effort(AiModels.Task.ASSISTANT)).build())
                    .apply { tools.forEach { addTool(it) } }
                    .addTool(WebSearchTool20260209.builder().maxUses(3L).build())
                    .messages(history)
                    .build()
                val msg = withContext(Dispatchers.IO) { client().messages().create(params) }
                history += msg.toParam()
                msg.content().forEach { b -> b.text().ifPresent { t -> if (t.text().isNotBlank()) chat += Line(false, t.text().trim()) } }
                val stop = msg.stopReason().orElse(null)
                if (stop == StopReason.REFUSAL) { chat += Line(false, "I can't help with that one."); break }
                if (stop == StopReason.PAUSE_TURN) continue
                val uses = msg.content().mapNotNull { it.toolUse().orElse(null) }
                if (stop != StopReason.TOOL_USE || uses.isEmpty()) break
                val results = uses.map { u ->
                    val input = runCatching { JSONObject(u._input().toString()) }.getOrDefault(JSONObject())
                    val (out, err) = try { (actions?.invoke(u.name(), input) ?: "The app isn't ready yet.") to false } catch (e: Exception) { ("Failed: " + (e.message ?: e.toString())) to true }
                    ContentBlockParam.ofToolResult(ToolResultBlockParam.builder().toolUseId(u.id()).content(out.take(12000)).isError(err).build())
                }
                history += MessageParam.ofUserOfContentBlockParams(results)
            }
        } catch (e: UnauthorizedException) {
            chat += Line(false, "Your Anthropic API key wasn't accepted. Check it in Settings > App Behavior > AI.")
        } catch (e: RateLimitException) {
            chat += Line(false, "Claude is busy right now. Try again in a moment.")
        } catch (e: AnthropicServiceException) {
            chat += Line(false, "Claude couldn't answer (${e.statusCode()}).")
        } catch (e: Exception) {
            chat += Line(false, "Something went wrong: ${e.message}")
        } finally {
            busy = false
        }
    }
}
