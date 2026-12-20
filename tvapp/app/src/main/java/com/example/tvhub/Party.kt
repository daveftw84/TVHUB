package com.example.tvhub

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject

/**
 * Watch party: up to 3 people watch the same thing anywhere — Plex, Live TV, YouTube or a video link — each from
 * their own source (their Plex sign-in, their playlist), kept together through your lobby server: play, pause and
 * seeking follow whoever does them, with chat and reactions. Invite with WhatsApp, Telegram, Discord, etc., or a QR code.
 */
object Party {
    const val MAX = 3
    data class Member(val id: String, val name: String, val host: Boolean)
    data class Line(val from: String, val text: String)

    var code by mutableStateOf<String?>(null); private set
    var members by mutableStateOf<List<Member>>(emptyList()); private set
    var media by mutableStateOf<JSONObject?>(null); private set
    var chat by mutableStateOf<List<Line>>(emptyList()); private set
    var status by mutableStateOf<String?>(null)
    var panel by mutableStateOf(false)
    var reaction by mutableStateOf<Pair<String, Long>?>(null); private set
    val active: Boolean get() = code != null

    /** Set by the app: what's playing now (null if nothing), and how to play what a friend picked. */
    var whatsOn: () -> JSONObject? = { null }
    var opener: suspend (JSONObject) -> String? = { null }

    private var socket: WebSocket? = null
    private var server = ""
    private val main = Handler(Looper.getMainLooper())
    private var player: Player? = null
    private var quietUntil = 0L
    private var lastSent: JSONObject? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) { sendState() }
        override fun onPositionDiscontinuity(o: Player.PositionInfo, n: Player.PositionInfo, reason: Int) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) sendState()
        }
    }

    /** The player on screen (Plex, Live TV, YouTube) follows the party. */
    fun bind(p: Player) { if (player === p) return; player?.removeListener(listener); player = p; p.addListener(listener) }
    fun unbind(p: Player) { if (player === p) { p.removeListener(listener); player = null } }

    private fun live() = media?.optString("type") == "live"

    private fun sendState() {
        val p = player ?: return
        if (!active || System.currentTimeMillis() < quietUntil || live()) return
        socket?.send(JSONObject().put("type", "state").put("pos", p.currentPosition / 1000.0).put("playing", p.playWhenReady).toString())
    }

    private fun apply(pos: Double, playing: Boolean, at: Long) {
        val p = player ?: return
        quietUntil = System.currentTimeMillis() + 1500
        if (!live()) {
            val target = ((pos + if (playing) (System.currentTimeMillis() - at) / 1000.0 else 0.0) * 1000).toLong()
            if (kotlin.math.abs(p.currentPosition - target) > 2500) p.seekTo(target)
        }
        p.playWhenReady = playing
    }

    fun start(ctx: Context, name: String = CastHub.deviceName) = connect(ctx, null, name)

    private var inviteWhenReady = false
    /**
     * The 🎉 Watch party button on any title, channel or video: plays it, starts a party (or puts it on for the party
     * you're in) and opens the invite (link, QR, messengers).
     */
    fun watchTogether(ctx: Context, play: () -> Unit) {
        play()
        panel = true
        kotlinx.coroutines.MainScope().launch {
            delay(3000)   // let it start, so "what's on" is this title
            if (active) { shareNow(); invite(ctx) } else { inviteWhenReady = true; start(ctx) }
        }
    }
    fun join(ctx: Context, code: String, serverOverride: String? = null, name: String = CastHub.deviceName) = connect(ctx, code.trim().uppercase(), name, serverOverride)

    private fun connect(ctx: Context, joinCode: String?, name: String, serverOverride: String? = null) {
        leave()
        server = serverOverride?.takeIf { it.isNotBlank() } ?: OnlineRooms.server(ctx)
        if (server.isEmpty()) { status = "Set your game/lobby server first (Settings > App Behavior > Your TV Hub server)."; return }
        status = if (joinCode == null) "Starting a party…" else "Joining $joinCode…"
        val url = server.replaceFirst("http", "ws") + "/party?name=" + java.net.URLEncoder.encode(name, "UTF-8") + (joinCode?.let { "&code=$it" } ?: "")
        socket = Net.client(0).newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            // Only the current party's socket counts (an old one closing must not end the new party), and an odd message
            // from the server can't crash the app.
            override fun onMessage(webSocket: WebSocket, text: String) { main.post { if (socket === webSocket) runCatching { onMessage(ctx, JSONObject(text), joinCode == null) } } }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { main.post { if (socket === webSocket) ended("The party connection dropped: ${t.message}") } }
            override fun onClosing(webSocket: WebSocket, c: Int, reason: String) { main.post { if (socket === webSocket) ended(reason.ifEmpty { "The party ended." }) } }
        })
    }

    private fun onMessage(ctx: Context, m: JSONObject, started: Boolean) {
        fun mem(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it).let { o -> Member(o.optString("id"), o.optString("name"), o.optBoolean("host")) } }
        when (m.optString("type")) {
            "party" -> {
                code = m.getString("code"); members = mem(m.optJSONArray("members")); status = null
                if (started) whatsOn()?.let { share(it) }
                if (started && inviteWhenReady) { inviteWhenReady = false; invite(ctx) }
                else m.optJSONObject("media")?.let { md -> media = md; play(md, m.optJSONObject("state")) }
            }
            "members" -> {
                members = mem(m.optJSONArray("members"))
                m.optString("joined").takeIf { it.isNotEmpty() }?.let { say(ctx, "$it joined the party"); sendState() }
                m.optString("left").takeIf { it.isNotEmpty() }?.let { say(ctx, "$it left the party") }
            }
            "media" -> { media = m.getJSONObject("media"); say(ctx, "${m.optString("from")} put on ${media?.optString("title")}"); play(media!!, null) }
            "state" -> apply(m.optDouble("pos"), m.optBoolean("playing"), m.optLong("at", System.currentTimeMillis()))
            "chat" -> chat = (chat + Line(m.optString("from"), m.optString("text"))).takeLast(30)
            "react" -> { reaction = m.optString("emoji") to System.currentTimeMillis(); chat = (chat + Line(m.optString("from"), m.optString("emoji"))).takeLast(30) }
        }
    }

    private fun play(md: JSONObject, state: JSONObject?) {
        kotlinx.coroutines.MainScope().launch {
            val err = runCatching { opener(md) }.getOrElse { it.message }
            if (err != null) status = err
            state?.let { s -> delay(2500); apply(s.optDouble("pos"), s.optBoolean("playing"), s.optLong("at", System.currentTimeMillis())) }
        }
    }

    /** Puts something on for everyone. */
    fun share(md: JSONObject) { media = md; socket?.send(JSONObject().put("type", "media").put("media", md).toString()); lastSent = md }
    fun shareNow(): Boolean { val md = whatsOn() ?: return false; share(md); return true }
    fun send(text: String) { if (text.isBlank()) return; socket?.send(JSONObject().put("type", "chat").put("text", text.trim()).toString()) }
    fun react(emoji: String) { socket?.send(JSONObject().put("type", "react").put("emoji", emoji).toString()) }

    fun invite(ctx: Context) {
        val c = code ?: return
        val title = media?.optString("title").orEmpty()
        val link = Invite.link(ctx, "party", mapOf("code" to c, "server" to server, "t" to title))
        Invite.showing = Invite.Pending("Invite to the watch party", "Watch ${title.ifEmpty { "with me" }} together on TV Hub (party $c, up to $MAX people).", link, c)
    }

    fun leave() { socket?.close(1000, "left"); socket = null; code = null; members = emptyList(); media = null; chat = emptyList() }
    private fun ended(why: String) { if (code != null || status != null) status = why; socket = null; code = null; members = emptyList() }
    private fun say(ctx: Context, s: String) = android.widget.Toast.makeText(ctx, Ui.tr(s), android.widget.Toast.LENGTH_SHORT).show()

    /** tvhub://party?code=…&server=… (from an invite link). */
    fun handle(ctx: Context, uri: android.net.Uri?): Boolean {
        if (uri?.scheme != "tvhub") return false
        when (uri.host) {
            "party" -> { uri.getQueryParameter("code")?.let { join(ctx, it, uri.getQueryParameter("server")); panel = true } }
            "game" -> uri.getQueryParameter("room")?.let { room ->
                val base = uri.getQueryParameter("server")?.takeIf { it.isNotBlank() } ?: OnlineRooms.server(ctx)
                CloudWebActivity.open(ctx, "$base/play?room=$room", xcloud = false)
            }
            "friend" -> uri.getQueryParameter("code")?.let { c -> Friends.start(ctx); Friends.addCode(c, uri.getQueryParameter("tok")); Friends.panel = true }
            "romm" -> uri.getQueryParameter("url")?.let { u -> runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } }
        }
        return true
    }
}


/** The party panel (start, join, invite, members, chat, reactions) and the reaction pop-up over everything. */
@Composable
fun PartyPanel() {
    val ctx = LocalContext.current
    Party.reaction?.let { (emoji, at) ->
        var show by remember(at) { mutableStateOf(true) }
        LaunchedEffect(at) { delay(2500); show = false }
        if (show) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Text(emoji, style = MaterialTheme.typography.displayLarge, modifier = Modifier.padding(top = 40.dp))
        }
    }
    if (!Party.panel) return
    var joinCode by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { Party.panel = false },
        title = { Text(if (Party.active) "Watch party ${Party.code} · ${Party.members.size}/${Party.MAX}" else "Watch party") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Party.status?.let { Text(Ui.tr(it), color = Color(0xFFFFB74D)) }
                if (!Party.active) {
                    Text("Watch anything in TV Hub with up to 2 friends: Plex, Live TV, YouTube or a video link. Each person plays it from their own Plex or playlist; TV Hub keeps everyone together.",
                        style = MaterialTheme.typography.bodySmall)
                    Button(onClick = { Party.start(ctx) }, modifier = Modifier.padding(top = 8.dp).focusRing(ButtonShape)) { Text("Start a party with what's playing") }
                    OutlinedTextField(joinCode, { joinCode = it.uppercase().take(8) }, singleLine = true, label = { Text("Party code") }, modifier = Modifier.padding(top = 8.dp))
                    TextButton(onClick = { Party.join(ctx, joinCode) }, enabled = joinCode.length >= 4, modifier = Modifier.focusRing(ButtonShape)) { Text("Join") }
                } else {
                    Text("Watching: " + (Party.media?.optString("title")?.ifEmpty { null } ?: "nothing yet"), style = MaterialTheme.typography.titleSmall)
                    Text(Party.members.joinToString(" · ") { it.name + if (it.host) " ★" else "" }, style = MaterialTheme.typography.bodySmall)
                    Row {
                        TextButton(onClick = { Party.invite(ctx) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Invite friends") }
                        TextButton(onClick = { if (!Party.shareNow()) Party.status = "Play something first, then share it." }, modifier = Modifier.focusRing(ButtonShape)) { Text("Share what I'm watching") }
                        TextButton(onClick = { Party.leave(); Party.panel = false }, modifier = Modifier.focusRing(ButtonShape)) { Text("Leave") }
                    }
                    Row { listOf("😂", "😮", "❤️", "👏", "🔥", "😱").forEach { e -> TextButton(onClick = { Party.react(e) }, modifier = Modifier.focusRing(ButtonShape)) { Text(e) } } }
                    Party.chat.takeLast(8).forEach { l -> Text("${l.from}: ${l.text}", style = MaterialTheme.typography.bodySmall) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(msg, { msg = it.take(300) }, singleLine = true, label = { Text("Message") }, modifier = Modifier.weight(1f))
                        TextButton(onClick = { Party.send(msg); msg = "" }, modifier = Modifier.focusRing(ButtonShape)) { Text("Send") }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { Party.panel = false }, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") } },
    )
}

/** A small "party" badge in the corner while in a party. */
@Composable
fun BoxScope.PartyBadge() {
    if (!Party.active) return
    val last = Party.chat.lastOrNull()
    Column(Modifier.align(Alignment.TopEnd).padding(12.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xAA000000)).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text("👥 ${Party.code} · ${Party.members.size}/${Party.MAX}", color = Color.White, style = MaterialTheme.typography.labelMedium)
        last?.let { Text("${it.from}: ${it.text}".take(60), color = Color(0xFFDDDDDD), style = MaterialTheme.typography.labelSmall) }
    }
}

/** Plays what a friend put on in the party, from this device's own sources. Returns a problem, or null. */
suspend fun partyOpen(md: JSONObject, ctx: Context, live: LiveViewModel, plex: PlexViewModel, tube: YouTubeViewModel, go: (String) -> Unit): String? {
    fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    val title = md.optString("title")
    when (md.optString("type")) {
        "plex" -> {
            val s = plex.server ?: return "Sign in to Plex to watch \"$title\"."
            val sameServer = md.optString("server") == s.name && md.optString("rk").isNotEmpty()
            val item = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                if (sameServer) PlexApi.page(s, plex.clientId, "/library/metadata/" + md.optString("rk"), 0, 1).items.firstOrNull()
                else {
                    val isEp = md.optString("itemType") == "episode"
                    val q = if (isEp) md.optString("show") else title
                    val hits = PlexApi.search(s, plex.clientId, q).filter { it.type == (if (isEp) "show" else md.optString("itemType", "movie")) }
                    val hit = hits.firstOrNull { md.optString("guid").isNotEmpty() && it.guid == md.optString("guid") }
                        ?: hits.firstOrNull { norm(it.title) == norm(q) && (md.optInt("year") == 0 || it.year == 0 || kotlin.math.abs(it.year - md.optInt("year")) <= 1) }
                    if (hit == null || !isEp) hit
                    else PlexApi.page(s, plex.clientId, "/library/metadata/${hit.ratingKey}/allLeaves", 0, 5000).items
                        .firstOrNull { it.season == md.optInt("season") && it.index == md.optInt("episode") }
                }
            } ?: return "\"$title\" isn't on your Plex."
            go("library"); plex.play(item.copy(viewOffset = 0)); return null
        }
        "live" -> {
            val c = live.allChannels.firstOrNull { md.optString("tvgId").isNotEmpty() && it.tvgId == md.optString("tvgId") }
                ?: live.allChannels.firstOrNull { norm(it.name) == norm(md.optString("name")) }
                ?: live.allChannels.firstOrNull { norm(live.nameOf(it)) == norm(title) }
                ?: return "\"$title\" isn't in your channels."
            live.play(c); go("live"); return null
        }
        "youtube" -> {
            go("youtube")
            tube.play(TubeVideo(md.optString("url"), title, md.optString("channel"), null, md.optString("thumb").ifEmpty { null }, 0, 0, null, false, false))
            return null
        }
        "url" -> { VideoActivity.play(ctx, md.optString("url"), title); return null }
    }
    return "TV Hub can't play that here."
}
