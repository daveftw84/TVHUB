package com.example.tvhub

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

/**
 * Friends: the same list on TVs, phones and TV Hub for Windows, kept by your lobby server (Settings > App Behavior >
 * Game server). Add people with a friend code, a QR code or an invite link sent through any messenger, people on your
 * Wi-Fi, or people you met in an online game. Friends see what you're doing ("Watching Dune", "Playing Mario Kart 64")
 * and can be invited to your watch party or game in one press.
 */
object Friends {
    data class Friend(val id: String, val name: String, val code: String, val online: Boolean, val activity: JSONObject?, val app: String, val seen: Long)
    data class Req(val id: String, val name: String, val code: String)
    data class Person(val name: String, val fid: String?, val where: String)
    data class Invited(val from: String, val what: JSONObject)

    var code by mutableStateOf<String?>(null); private set
    var friends by mutableStateOf<List<Friend>>(emptyList()); private set
    var requests by mutableStateOf<List<Req>>(emptyList()); private set
    /** People met in online games you hosted this session (they joined with TV Hub). */
    var metInGames by mutableStateOf<List<Person>>(emptyList()); private set
    var status by mutableStateOf<String?>(null)
    var panel by mutableStateOf(false)
    var invited by mutableStateOf<Invited?>(null)

    // ---- Private messages. Each profile is its own friend (its own id, friends and messages), so profiles on the
    // same TV never see each other's chats. Kept on this device; the server holds a message only until it's delivered.
    data class Msg(val mine: Boolean, val text: String, val at: Long)
    var chats by mutableStateOf<Map<String, List<Msg>>>(emptyMap()); private set
    var unread by mutableStateOf<Set<String>>(emptySet()); private set
    /** The conversation open on screen (a friend id), or null. */
    var chatWith by mutableStateOf<String?>(null)
    const val MSG_POPUPS = "msg_popups"
    private fun chatFile() = java.io.File(app.filesDir, "dm_$myId.json")
    private fun loadChats() = runCatching {
        val o = JSONObject(chatFile().readText())
        chats = o.keys().asSequence().associateWith { k -> o.getJSONArray(k).let { a -> (0 until a.length()).map { a.getJSONObject(it) }
            .map { Msg(it.optBoolean("m"), it.optString("t"), it.optLong("a")) } } }
    }
    private fun saveChats() = runCatching {
        val o = JSONObject()
        chats.forEach { (k, l) -> o.put(k, org.json.JSONArray(l.map { JSONObject().put("m", it.mine).put("t", it.text).put("a", it.at) })) }
        chatFile().writeText(o.toString())
    }
    private fun addMsg(id: String, m: Msg) { chats = chats + (id to (chats[id].orEmpty() + m).takeLast(300)); saveChats() }
    fun openChat(id: String) { chatWith = id; unread = unread - id }
    fun sendMsg(id: String, text: String) {
        val t = text.trim().take(1000); if (t.isEmpty()) return
        if (send(JSONObject().put("type", "msg").put("id", id).put("text", t))) addMsg(id, Msg(true, t, System.currentTimeMillis()))
        else { toast("Not connected to the friends server"); connect() }
    }

    private const val ID = "friend_id"
    private const val KEY = "friend_key"
    private var socket: WebSocket? = null
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private var lastActivity = ""
    private var retry = 0
    private var pendingLink: ((String, String) -> Unit)? = null
    private var pendingAdd: JSONObject? = null

    /** This device's private friend id (shared with the lobby and nearby TV Hubs; harmless on its own). */
    val myId: String get() = Opt.str(ID, "").ifEmpty {
        val r = java.security.SecureRandom()
        val id = ByteArray(12).also { r.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        val key = ByteArray(24).also { r.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        Opt.set(ID, id); Opt.set(KEY, key); id
    }
    private fun kind(ctx: Context) = if ((ctx.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) "tv" else "phone"

    fun start(ctx: Context) {
        val first = !::app.isInitialized
        app = ctx.applicationContext
        if (first) loadChats()
        connect()
    }
    /** What friends see: the profile's name and the device ("Dave · Living Room TV"). */
    private fun displayName(): String = runCatching { Profiles.active?.name }.getOrNull()?.takeIf { it.isNotBlank() }
        ?.let { "$it · ${CastHub.deviceName}" } ?: CastHub.deviceName

    private fun connect() {
        if (socket != null) return
        val base = OnlineRooms.server(app).ifEmpty { status = "Set your game server (Settings > App Behavior > Your TV Hub server) to use friends."; return }
        val id = myId
        val url = base.replaceFirst("http", "ws") + "/me?id=$id&key=${enc(Opt.str(KEY, ""))}&name=${enc(displayName())}&app=${kind(app)}"
        socket = Net.client(0).newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { main.post { status = null; retry = 0; lastActivity = ""; report() ; pendingAdd?.let { send(it); pendingAdd = null } } }
            override fun onMessage(webSocket: WebSocket, text: String) { main.post { runCatching { onMessage(JSONObject(text)) } } }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { main.post { dropped("Can't reach the friends server: ${t.message}") } }
            override fun onClosed(webSocket: WebSocket, c: Int, reason: String) { main.post { dropped(reason) } }
        })
    }
    private fun dropped(why: String) {
        socket = null; if (why.isNotBlank()) status = why
        main.postDelayed({ connect() }, minOf(60_000L, 5_000L * ++retry))
    }

    private fun friend(o: JSONObject) = Friend(o.getString("id"), o.optString("name"), o.optString("code"), o.optBoolean("online"),
        o.optJSONObject("activity"), o.optString("app"), o.optLong("seen"))

    private fun onMessage(m: JSONObject) {
        when (m.optString("type")) {
            "me" -> {
                code = m.optString("code")
                friends = m.optJSONArray("friends")?.let { a -> (0 until a.length()).map { friend(a.getJSONObject(it)) } }.orEmpty()
                requests = m.optJSONArray("requests")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).let { r -> Req(r.getString("id"), r.optString("name"), r.optString("code")) } } }.orEmpty()
            }
            "presence" -> friends = friends.map { f ->
                if (f.id != m.optString("id")) f else {
                    if (m.optBoolean("online") && !f.online) toast("${f.name} is online")
                    f.copy(online = m.optBoolean("online"), activity = m.optJSONObject("activity"), app = m.optString("app", f.app), seen = if (!m.optBoolean("online")) System.currentTimeMillis() else f.seen)
                }
            }
            "request" -> m.optJSONObject("from")?.let { r ->
                if (requests.none { it.id == r.optString("id") }) requests = requests + Req(r.getString("id"), r.optString("name"), r.optString("code"))
                toast("${r.optString("name")} wants to be friends (Friends)")
            }
            "friend" -> m.optJSONObject("friend")?.let { o -> val f = friend(o); friends = friends.filter { it.id != f.id } + f; requests = requests.filter { it.id != f.id }; toast("You and ${f.name} are friends") }
            "removed" -> friends = friends.filter { it.id != m.optString("id") }
            "sent" -> toast("Friend request sent to ${m.optJSONObject("to")?.optString("name")}")
            "invited" -> toast("Invite sent to ${m.optString("to")}")
            "error" -> { status = m.optString("text"); toast(m.optString("text")) }
            "link" -> { pendingLink?.invoke(m.optString("code"), m.optString("tok")); pendingLink = null }
            "msg" -> {
                val from = m.optJSONObject("from") ?: return
                val fid = from.optString("id")
                addMsg(fid, Msg(false, m.optString("text"), m.optLong("at", System.currentTimeMillis())))
                if (chatWith != fid) unread = unread + fid
                // A chat bubble in the corner, even over a playing video (never on a kids profile).
                if (chatWith != fid && !Profiles.kids && Opt.bool(MSG_POPUPS, true)) Alerts.post("💬", from.optString("name"), m.optString("text"), seconds = 8)
            }
            "msgsent" -> addMsg(m.optString("to"), Msg(true, m.optString("text"), m.optLong("at")))
            "invite" -> invited = Invited(m.optJSONObject("from")?.optString("name").orEmpty(), m.optJSONObject("what") ?: JSONObject())
        }
    }

    private fun send(o: JSONObject): Boolean = socket?.send(o.toString()) ?: false
    private fun toast(s: String) = runCatching { android.widget.Toast.makeText(app, Ui.tr(s), android.widget.Toast.LENGTH_SHORT).show() }
    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    fun addCode(c: String, tok: String? = null) {
        val o = JSONObject().put("type", "add").put("code", c.trim())
        if (!tok.isNullOrBlank()) o.put("tok", tok)
        if (!send(o)) { pendingAdd = o; connect() }
    }
    fun addId(id: String) { if (id == myId) return; val o = JSONObject().put("type", "add").put("id", id); if (!send(o)) { pendingAdd = o; connect() } }
    fun accept(id: String) = send(JSONObject().put("type", "accept").put("id", id))
    fun decline(id: String) { send(JSONObject().put("type", "decline").put("id", id)); requests = requests.filter { it.id != id } }
    fun remove(id: String) = send(JSONObject().put("type", "remove").put("id", id))
    fun isFriend(id: String?) = id != null && (id == myId || friends.any { it.id == id })

    /** Invites a friend (in TV Hub, no messenger needed) to your watch party or your online game. */
    fun inviteToParty(id: String) {
        val c = Party.code ?: return
        send(JSONObject().put("type", "invite").put("id", id).put("what", JSONObject().put("kind", "party").put("code", c)
            .put("server", OnlineRooms.server(app)).put("title", Party.media?.optString("title").orEmpty())))
    }
    fun inviteToGame(id: String) {
        val room = OnlineRooms.hostedId ?: return
        send(JSONObject().put("type", "invite").put("id", id).put("what", JSONObject().put("kind", "game").put("room", room)
            .put("server", OnlineRooms.server(app)).put("title", SceneContext.game.orEmpty())))
    }

    /** Friend link / QR: whoever opens it becomes your friend straight away (for 14 days). */
    fun shareInvite(ctx: Context) {
        pendingLink = { c, tok ->
            val link = Invite.link(ctx, "friend", mapOf("code" to c, "tok" to tok))
            Invite.showing = Invite.Pending("Be friends on TV Hub", "Add me on TV Hub! My friend code is $c.", link, c)
        }
        if (!send(JSONObject().put("type", "link"))) { pendingLink = null; status = status ?: "Not connected to the friends server yet." }
    }

    /** Someone joined the online game you're hosting. */
    fun metInGame(name: String, fid: String?) {
        if (fid == null || fid == myId) return
        metInGames = (listOf(Person(name, fid, SceneContext.game ?: "a game")) + metInGames.filter { it.fid != fid }).take(20)
    }

    /** What this device is doing, for friends' screens. Called every 20 s and when things change. */
    fun report() {
        val a: JSONObject? = when {
            OnlineRooms.hostedId != null -> JSONObject().put("kind", "playing").put("title", SceneContext.game ?: "a game").put("room", OnlineRooms.hostedId).put("server", OnlineRooms.server(app))
            SceneContext.game != null -> JSONObject().put("kind", "playing").put("title", SceneContext.game)
            Party.code != null -> JSONObject().put("kind", "party").put("title", Party.media?.optString("title").orEmpty()).put("party", Party.code).put("server", OnlineRooms.server(app))
            else -> runCatching { Party.whatsOn() }.getOrNull()?.let { JSONObject().put("kind", "watching").put("title", it.optString("title")) }
        }
        val k = a?.toString().orEmpty()
        if (k == lastActivity) return
        if (send(JSONObject().put("type", "status").put("activity", a ?: JSONObject.NULL))) lastActivity = k
    }

    suspend fun loop() { while (true) { delay(20_000); report() } }

    /** Joins what a friend is doing (their party or online game). */
    fun join(ctx: Context, a: JSONObject) {
        val server = a.optString("server").ifEmpty { OnlineRooms.server(ctx) }
        when {
            a.optString("party").isNotEmpty() || (a.optString("kind") == "party" && a.optString("code").isNotEmpty()) -> {
                Party.join(ctx, a.optString("party").ifEmpty { a.optString("code") }, server); Party.panel = true; panel = false
            }
            a.optString("room").isNotEmpty() -> CloudWebActivity.open(ctx, "$server/play?room=${a.optString("room")}&name=${enc(CastHub.deviceName)}&fid=$myId", xcloud = false)
            a.optString("url").isNotEmpty() -> runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(a.optString("url"))).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    fun describe(a: JSONObject?): String = when (a?.optString("kind")) {
        null, "" -> ""
        "watching" -> "Watching " + a.optString("title").ifEmpty { "something" }
        "playing" -> "Playing " + a.optString("title").ifEmpty { "a game" } + if (a.optString("room").isNotEmpty()) " · online, join in" else ""
        "party" -> "In a watch party" + a.optString("title").let { if (it.isNotEmpty()) ": $it" else "" }
        else -> a.optString("text")
    }

    /** TV Hubs on this Wi-Fi (TVs, phones, PCs) with their friend ids. */
    fun nearby(ctx: Context): List<Person> {
        val out = mutableListOf<Person>()
        runCatching {
            CastSend.discover(ctx).filter { it.base.startsWith("http") }.forEach { tv ->
                runCatching {
                    val o = JSONObject(Net.client().newCall(Request.Builder().url(tv.base + "/tvhub").build()).execute().use { it.body!!.string() })
                    val fid = o.optString("fid").takeIf { it.isNotEmpty() && it != "null" }
                    if (fid != myId) out += Person(o.optString("name", tv.name), fid, tv.base)
                }
            }
        }
        runCatching { PcHub.discoverFull().forEach { o -> out += Person(o.optString("name", "PC"), o.optString("fid").takeIf { it.isNotEmpty() && it != "null" }, "PC") } }
        return out.distinctBy { it.fid ?: it.where }
    }

    /** Players and hosts in the online lobby right now. */
    fun inGames(ctx: Context): List<Person> = runCatching {
        OnlineRooms.list(ctx).flatMap { r -> listOf(Person(r.host, r.hostFid, "hosting ${r.game}")) + r.people.map { Person(it.first, it.second, "playing ${r.game}") } }
    }.getOrDefault(emptyList())
}

@Composable
fun FriendsPanel() {
    val ctx = LocalContext.current
    Friends.invited?.let { inv ->
        val what = inv.what
        AlertDialog(onDismissRequest = { Friends.invited = null },
            title = { Text("${inv.from} invited you") },
            text = { Text(when (what.optString("kind")) { "party" -> "Watch party" + what.optString("title").let { if (it.isNotEmpty()) ": $it" else "" }; "game" -> "Play " + what.optString("title").ifEmpty { "a game" } + " online"; else -> "Join them" }) },
            confirmButton = { Button(onClick = { Friends.invited = null; Friends.join(ctx, what) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Join") } },
            dismissButton = { TextButton(onClick = { Friends.invited = null }, modifier = Modifier.focusRing(ButtonShape)) { Text("Not now") } })
    }
    Friends.chatWith?.let { ChatDialog(it) }
    if (!Friends.panel) return
    var calls by remember { mutableStateOf(false) }
    if (calls) VideoCallsDialog { calls = false }
    var codeIn by remember { mutableStateOf("") }
    var near by remember { mutableStateOf<List<Friends.Person>?>(null) }
    var games by remember { mutableStateOf<List<Friends.Person>?>(null) }
    LaunchedEffect(Unit) {
        Friends.start(ctx)
        games = withContext(Dispatchers.IO) { Friends.inGames(ctx) }
        near = withContext(Dispatchers.IO) { Friends.nearby(ctx) }
    }
    @Composable fun personRow(p: Friends.Person) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${p.name} · ${p.where}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            when {
                p.fid == null -> Text("—", style = MaterialTheme.typography.labelSmall)
                Friends.isFriend(p.fid) -> Text("Friend", style = MaterialTheme.typography.labelSmall)
                else -> TextButton(onClick = { Friends.addId(p.fid) }, modifier = Modifier.focusRing(ButtonShape)) { Text("+ Add") }
            }
        }
    }
    AlertDialog(
        onDismissRequest = { Friends.panel = false },
        title = { Text(Profiles.active?.name?.let { Ui.tr("{0}'s friends").replace("{0}", it) } ?: Ui.tr("Friends")) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Friends.status?.let { Text(Ui.tr(it), color = Color(0xFFFFB74D), style = MaterialTheme.typography.bodySmall) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Your friend code", style = MaterialTheme.typography.labelMedium)
                        Text(Friends.code ?: "…", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.primary)
                        TextButton(onClick = { Friends.shareInvite(ctx) }, modifier = Modifier.focusRing(ButtonShape)) { Text("📨 Invite: QR, WhatsApp, Telegram, Discord…") }
                        TextButton(onClick = { calls = true }, modifier = Modifier.focusRing(ButtonShape)) { Text("📞 Video calls (Meet, Zoom, WhatsApp, FaceTime links…)") }
                    }
                    Friends.code?.let { c -> Image(remember(c) { SetupServer.qr(Invite.link(ctx, "friend", mapOf("code" to c)), 220) }, "QR", Modifier.size(96.dp)) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(codeIn, { codeIn = it.uppercase().take(9) }, singleLine = true, label = { Text("Add by friend code") }, modifier = Modifier.weight(1f))
                    TextButton(onClick = { Friends.addCode(codeIn); codeIn = "" }, enabled = codeIn.length >= 8, modifier = Modifier.focusRing(ButtonShape)) { Text("Add") }
                }
                if (Friends.requests.isNotEmpty()) {
                    Text("Requests", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    Friends.requests.forEach { r ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(r.name, modifier = Modifier.weight(1f))
                            TextButton(onClick = { Friends.accept(r.id) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Accept") }
                            TextButton(onClick = { Friends.decline(r.id) }, modifier = Modifier.focusRing(ButtonShape)) { Text("No") }
                        }
                    }
                }
                Text("Friends (${Friends.friends.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                if (Friends.friends.isEmpty()) Text("Send your invite, type a code, or add someone below.", style = MaterialTheme.typography.bodySmall)
                Friends.friends.sortedWith(compareByDescending<Friends.Friend> { it.online }.thenBy { it.name.lowercase() }).forEach { f ->
                    Column(Modifier.padding(vertical = 4.dp)) {
                        val icon = when (f.app) { "windows" -> "🖥"; "phone" -> "📱"; else -> "📺" }
                        Text("$icon ${f.name}" + if (f.online) " 🟢" else "", style = MaterialTheme.typography.bodyLarge)
                        Text(if (f.online) Friends.describe(f.activity).ifEmpty { "Online" } else "Offline", style = MaterialTheme.typography.bodySmall)
                        Row {
                            val a = f.activity
                            if (f.online && a != null && (a.optString("party").isNotEmpty() || a.optString("room").isNotEmpty()))
                                TextButton(onClick = { Friends.join(ctx, a) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Join") }
                            if (f.online && Party.active) TextButton(onClick = { Friends.inviteToParty(f.id) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Invite to party") }
                            if (f.online && OnlineRooms.hostedId != null) TextButton(onClick = { Friends.inviteToGame(f.id) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Invite to my game") }
                            TextButton(onClick = { Friends.openChat(f.id) }, modifier = Modifier.focusRing(ButtonShape)) { Text(if (f.id in Friends.unread) "💬 Message •" else "💬 Message") }
                            TextButton(onClick = { Friends.remove(f.id) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Remove") }
                        }
                    }
                }
                if (Friends.metInGames.isNotEmpty()) {
                    Text("Played with you", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    Friends.metInGames.forEach { personRow(it) }
                }
                Text("On your Wi-Fi", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                when { near == null -> Text("Looking…", style = MaterialTheme.typography.bodySmall); near!!.isEmpty() -> Text("No other TV Hubs found.", style = MaterialTheme.typography.bodySmall); else -> near!!.forEach { personRow(it) } }
                Text("In online games now", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                when { games == null -> Text("Looking…", style = MaterialTheme.typography.bodySmall); games!!.isEmpty() -> Text("No one is playing online right now.", style = MaterialTheme.typography.bodySmall); else -> games!!.forEach { personRow(it) } }
            }
        },
        confirmButton = { Button(onClick = { Friends.panel = false }, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") } },
    )
}

/** A private chat with one friend: newest at the bottom, quick replies for the remote, and a text box. */
@Composable
fun ChatDialog(id: String) {
    val f = Friends.friends.firstOrNull { it.id == id }
    val msgs = Friends.chats[id].orEmpty().takeLast(40)
    var text by remember(id) { mutableStateOf("") }
    val scroll = androidx.compose.foundation.rememberScrollState()
    LaunchedEffect(msgs.size) { scroll.scrollTo(scroll.maxValue) }
    AlertDialog(
        onDismissRequest = { Friends.chatWith = null },
        title = { Text("💬 " + (f?.name ?: Ui.tr("Friend")) + if (f?.online == true) " 🟢" else "") },
        text = {
            Column {
                Column(Modifier.heightIn(max = 300.dp).fillMaxWidth().verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (msgs.isEmpty()) Text(Ui.tr("Only you two can read these messages."), style = MaterialTheme.typography.bodySmall, color = Color(0xFF9E9E9E))
                    msgs.forEach { m ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (m.mine) Arrangement.End else Arrangement.Start) {
                            androidx.compose.material3.Text(m.text, color = if (m.mine) Color.White else Color(0xFFEEEEEE),   // as typed (never translated)
                                modifier = Modifier.widthIn(max = 320.dp).background(if (m.mine) Color(0xFF2F6BFF) else Color(0xFF3A3F4B),
                                    androidx.compose.foundation.shape.RoundedCornerShape(14.dp)).padding(horizontal = 12.dp, vertical = 8.dp))
                        }
                    }
                }
                // Quick replies: one press with the remote.
                Row(Modifier.padding(top = 8.dp).horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("👍", "😂", "❤️", Ui.tr("On my way"), Ui.tr("Watching now"), Ui.tr("Join my party?"), Ui.tr("Talk later")).forEach { q ->
                        AssistChip(onClick = { Friends.sendMsg(id, q) }, label = { Text(q) }, modifier = Modifier.focusRing(ButtonShape))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(text, { text = it.take(1000) }, singleLine = true, label = { Text(Ui.tr("Message")) }, modifier = Modifier.weight(1f))
                    TextButton(onClick = { Friends.sendMsg(id, text); text = "" }, enabled = text.isNotBlank(), modifier = Modifier.focusRing(ButtonShape)) { Text(Ui.tr("Send")) }
                }
            }
        },
        confirmButton = { Button(onClick = { Friends.chatWith = null }, modifier = Modifier.focusRing(ButtonShape)) { Text(Ui.tr("Close")) } },
    )
}
