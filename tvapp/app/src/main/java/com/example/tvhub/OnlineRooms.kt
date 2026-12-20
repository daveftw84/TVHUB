package com.example.tvhub

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject

/**
 * Online game rooms through your TV Hub server (server/lobby): host the game you're playing so anyone
 * with TV Hub, or any browser, can see it in the lobby and join at any time, with an optional password.
 */
object OnlineRooms {
    /** people: (name, friend id or null) of everyone playing; hostFid: the host's friend id (null for older TV Hubs). */
    data class Room(val id: String, val game: String, val console: String, val host: String, val players: Int, val max: Int, val locked: Boolean,
                    val hostFid: String? = null, val people: List<Pair<String, String?>> = emptyList(),
                    /** A native port's id (sm64coopdx…) when the game runs in its own app with its own netcode. */
                    val native: String? = null)

    /** The server's address: Settings > App Behavior > Your TV Hub server, else the built-in default (assets/game_server.txt). */
    fun server(ctx: Context): String {
        val typed = Opt.str("game_server", "").trim()
        val def = runCatching { ctx.assets.open("game_server.txt").bufferedReader().use { it.readText() }.trim() }.getOrDefault("")
        val s = typed.ifEmpty { def }.trimEnd('/')
        if (s.isEmpty()) return ""
        val withScheme = if (s.startsWith("http://") || s.startsWith("https://")) s else "http://$s"
        // The lobby's port, unless one was given or it's behind a web server (https).
        return if (withScheme.startsWith("https://") || Regex(":\\d+$").containsMatchIn(withScheme.substringAfter("://"))) withScheme else "$withScheme:8790"
    }

    fun list(ctx: Context): List<Room> {
        val base = server(ctx).ifEmpty { return emptyList() }
        val a = JSONArray(Net.text("$base/rooms", "TVHub", 10, "The game server"))
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            val ppl = it.optJSONArray("people")
            Room(it.getString("id"), it.optString("game"), it.optString("console"), it.optString("host"), it.optInt("players"), it.optInt("max"), it.optBoolean("locked"),
                it.optString("hostFid").takeIf { f -> f.isNotEmpty() && f != "null" },
                (0 until (ppl?.length() ?: 0)).map { i -> ppl!!.getJSONObject(i).let { p -> p.optString("name") to p.optString("fid").takeIf { f -> f.isNotEmpty() && f != "null" } } },
                it.optString("native").takeIf { n -> n.isNotEmpty() && n != "null" })
        }
    }

    fun playUrl(ctx: Context, roomId: String) = server(ctx) + "/play?room=" + roomId + "&fid=" + Friends.myId + "&name=" + enc(CastHub.deviceName)

    /** Minecraft (Bedrock): adds your server to Minecraft's server list and opens it there. */
    fun openMinecraft(ctx: Context): String? {
        val host = server(ctx).substringAfter("://").substringBefore("/").substringBefore(":").ifEmpty { return "Set your game server first (Settings > App Behavior > Your TV Hub server)." }
        val pm = ctx.packageManager
        val installed = runCatching { pm.getPackageInfo("com.mojang.minecraftpe", 0); true }.getOrDefault(false)
        if (!installed) {
            return try {
                ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=com.mojang.minecraftpe"))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); "Get Minecraft first (players need their own copy)."
            } catch (_: Exception) { "Install Minecraft (Bedrock) first." }
        }
        val uri = android.net.Uri.parse("minecraft://?addExternalServer=" + java.net.URLEncoder.encode("TV Hub Realm", "UTF-8").replace("+", "%20") + "|$host:19132")
        return try {
            ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            "TV Hub Realm was added to Minecraft: open Play > Servers and pick it."
        } catch (_: Exception) {
            pm.getLaunchIntentForPackage("com.mojang.minecraftpe")?.let { ctx.startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            "In Minecraft: Play > Servers > Add Server: $host, port 19132."
        }
    }

    // --- Hosting ---

    var hostedId by mutableStateOf<String?>(null)
        private set
    /** The link players open from anywhere. */
    var hostedUrl: String? = null
        private set
    private var hostBase = ""
    var status by mutableStateOf<String?>(null)
        private set
    private var socket: WebSocket? = null
    // Bumped on every open and close: callbacks from an earlier socket (closing late) leave the new room alone.
    @Volatile private var gen = 0
    private var sender: Thread? = null
    private val guestPorts = HashMap<String, Int>()

    /** Watching / playing guests by connection id (spectators have port -1). */
    var guests by mutableStateOf<Map<String, Pair<String, Int>>>(emptyMap()); private set
    /** A screen share: guests only watch. */
    var viewOnly = false; private set

    /**
     * Opens a room. [private] makes a share link (not listed in the lobby; the link carries a key), [view] a
     * view-only screen share. Guests join from any browser: nothing to install.
     */
    fun open(ctx: Context, game: String, console: String, password: String, reserved: Int, private: Boolean = false, view: Boolean = false) {
        close()
        viewOnly = view
        val base = server(ctx).ifEmpty { status = "Set your game server first (Settings > App Behavior > Your TV Hub server)."; return }
        val ws = base.replaceFirst("http", "ws") + "/host?game=" + enc(game) + "&console=" + enc(console) + "&name=" + enc(CastHub.deviceName) +
            "&password=" + enc(password) + "&reserved=" + reserved + "&split=" + GameShare.split + "&fid=" + Friends.myId +
            (if (private) "&private=1" else "") + (if (view) "&view=1" else "")
        hostBase = base
        status = "Opening…"
        GameShare.online = true
        val g = ++gen
        socket = Net.client(0).newWebSocket(Request.Builder().url(ws).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (g != gen) return
                val m = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (m.optString("type")) {
                    "room" -> { hostedId = m.getString("id")
                        val k = m.optString("key").takeIf { it.isNotEmpty() && it != "null" }
                        hostedUrl = "$hostBase/play?room=" + m.getString("id") + (k?.let { "&k=$it" } ?: "")
                        status = (if (private) "Sharing · " else "Online · room ${m.getString("id")}") + if (password.isNotEmpty()) " · 🔒" else "" }
                    "join" -> { guestPorts[m.getString("id")] = m.getInt("port")
                        guests = guests + (m.getString("id") to (m.optString("name") to m.getInt("port")))
                        status = if (m.getInt("port") < 0) "${m.optString("name")} is watching" else "${m.optString("name")} joined as player ${m.getInt("port") + 1}"
                        val fid = m.optString("fid").takeIf { it.isNotEmpty() && it != "null" }
                        android.os.Handler(android.os.Looper.getMainLooper()).post { Friends.metInGame(m.optString("name"), fid) } }
                    "leave" -> { guestPorts.remove(m.optString("id")); guests = guests - m.optString("id") }
                    "key" -> GameRoom.sink?.invoke(m.getInt("port"), m.getString("key"), m.getBoolean("down"))
                    "touch" -> GameRoom.touch?.invoke(m.optDouble("x").toFloat(), m.optDouble("y").toFloat(), m.optBoolean("down"))
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { if (g != gen) return; status = "Online room closed: ${t.message}"; hostedId = null; GameShare.online = false }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { if (g != gen) return; status = "Online room closed. $reason"; hostedId = null; GameShare.online = false }
        })
        // The picture, about 10 times a second.
        sender = Thread {
            try {
                while (!Thread.currentThread().isInterrupted) {
                    val s = socket ?: break
                    if (hostedId != null && guestPorts.isNotEmpty() && s.queueSize() < 400_000) GameShare.nextJpeg(55)?.let { s.send(it.toByteString()) }
                    Thread.sleep(50)   // up to ~20 pictures a second
                }
            } catch (_: InterruptedException) {}
        }.also { it.isDaemon = true; it.start() }
    }

    fun setSplit(mode: String) { socket?.send(JSONObject().put("type", "split").put("split", mode).toString()) }

    fun close() {
        sender?.interrupt(); sender = null
        gen++; socket?.close(1000, "Closed"); socket = null
        hostedId = null; hostedUrl = null; guestPorts.clear(); guests = emptyMap(); GameShare.online = false
    }

    /** A message to the room's guests (through the lobby). */
    fun sendText(json: String) { socket?.send(json) }

    /** Sound for guests (16-bit PCM packets from [ShareAudio]); skipped when the connection is backed up. */
    fun sendAudio(packet: ByteArray) {
        val s = socket ?: return
        if (hostedId != null && guestPorts.isNotEmpty() && s.queueSize() < 600_000) s.send(packet.toByteString())
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
}
