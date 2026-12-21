package com.example.tvhub

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Native ports: retro games rebuilt from decompilations / recompilations / source ports that run as real Android
 * apps (no emulator). TV Hub installs the port's APK from its GitHub releases, fetches the game data you own from
 * RomM into Download/TVHub/Ports/<game>, lists optional mods (co-op ones marked), and puts the ones with their own
 * online play into TV Hub's game lobby so friends can find and join them.
 */
object Ports {
    data class Mod(val name: String, val kind: String, val url: String?, val coop: Boolean, val note: String)
    data class Mp(val type: String, val native: String?, val gport: Int, val max: Int, val how: String)
    data class Port(val id: String, val title: String, val category: String, val label: String, val about: String, val repo: String, val page: String,
                    val romm: String, val console: String, val file: String, val needNote: String, val mp: Mp, val mods: List<Mod>)

    @Volatile private var cached: Pair<List<String>, List<Port>>? = null

    fun load(ctx: Context): Pair<List<String>, List<Port>> = cached ?: run {
        val o = JSONObject(ctx.assets.open("ports.json").bufferedReader().use { it.readText() })
        val cats = o.getJSONArray("categories").let { a -> (0 until a.length()).map { a.getString(it) } }
        val ports = o.getJSONArray("ports").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.map { p ->
            val n = p.optJSONObject("needs") ?: JSONObject()
            val m = p.optJSONObject("mp") ?: JSONObject()
            Port(p.getString("id"), p.getString("title"), p.getString("category"), p.optString("label"), p.optString("about"), p.optString("repo"), p.optString("page"),
                n.optString("romm"), n.optString("console"), n.optString("file"), n.optString("note"),
                Mp(m.optString("type", "none"), m.optString("native").ifEmpty { null }, m.optInt("gport"), m.optInt("max", 1), m.optString("how")),
                p.optJSONArray("mods")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty().map { x ->
                    Mod(x.optString("name"), x.optString("kind"), x.optString("url").ifEmpty { null }, x.optBoolean("coop"), x.optString("note")) })
        }
        (cats to ports).also { cached = it }
    }

    /** The port's app if it's installed (matched by its name). */
    fun installed(ctx: Context, p: Port): AppLauncher.Entry? = runCatching {
        val re = Regex(p.label, RegexOption.IGNORE_CASE)
        AppLauncher.all(ctx).firstOrNull { re.containsMatchIn(it.label) || re.containsMatchIn(it.pkg) }
    }.getOrNull()

    /** The newest APK on the project's GitHub releases: (name, link). Prefers 64-bit ARM / universal builds. */
    private val apkCache = HashMap<String, Pair<String, String>?>()
    fun findApk(repo: String): Pair<String, String>? {
        synchronized(apkCache) { if (repo in apkCache) return apkCache[repo] }
        val arr = JSONArray(Net.cachedText("https://api.github.com/repos/$repo/releases?per_page=8", 3 * 3_600_000L, "GitHub"))
        val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        var best: Pair<String, String>? = null
        loop@ for (i in 0 until arr.length()) {
            val rel = arr.getJSONObject(i)
            if (rel.optBoolean("draft")) continue
            val assets = rel.optJSONArray("assets") ?: continue
            val apks = (0 until assets.length()).map { assets.getJSONObject(it) }.filter { it.optString("name").endsWith(".apk", true) }
            if (apks.isEmpty()) continue
            fun score(n: String): Int { val l = n.lowercase(); return when {
                abi.startsWith("arm64") && ("arm64" in l || "aarch64" in l) -> 0; "universal" in l -> 1
                abi.startsWith("armeabi") && ("armeabi" in l || "armv7" in l) -> 0
                "x86" in l || "debug" in l -> 5; "arm64" in l || "armv7" in l || "armeabi" in l -> 4; else -> 2 } }
            val a = apks.minBy { score(it.optString("name")) }
            best = a.optString("name") to a.optString("browser_download_url")
            break@loop
        }
        synchronized(apkCache) { apkCache[repo] = best }
        return best
    }

    /** Downloads [url] to a file with progress (blocking). */
    fun download(url: String, to: File, auth: String? = null, progress: (Float) -> Unit) {
        to.parentFile?.mkdirs()
        val rb = Request.Builder().url(url).header("User-Agent", "TVHub")
        if (auth != null) rb.header("Authorization", "Bearer $auth")
        Net.client(0).newCall(rb.build()).execute().use { r ->
            if (!r.isSuccessful) throw Exception("Download failed (${r.code})")
            val body = r.body!!; val total = body.contentLength()
            body.byteStream().use { input -> to.outputStream().use { out ->
                val buf = ByteArray(64 * 1024); var got = 0L
                while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); got += n; if (total > 0) progress(got.toFloat() / total) }
            } }
        }
    }

    /** Gets the port's app: downloads the APK and opens Android's installer. Returns a message. */
    fun installApp(ctx: Context, p: Port, progress: (Float) -> Unit): String {
        val (name, url) = findApk(p.repo) ?: return "This project has no Android download on its releases page right now. Opening its page."
        if (!Updater.canInstall(ctx)) { Updater.allowInstalls(ctx); return "Allow \"Install unknown apps\" for TV Hub, then press Install again." }
        val f = File(ctx.cacheDir, "ports/${p.id}.apk")
        download(url, f, progress = progress)
        Updater.install(ctx, f)
        return "Installing $name…"
    }

    /** The game data from RomM, into Download/TVHub/Ports/<id>/. Returns where it went. */
    fun fetchData(ctx: Context, vm: GamesViewModel, p: Port, progress: (Float) -> Unit): String {
        val (base, token) = vm.rommAuth() ?: return "Connect RomM first (Games > Settings). Or copy ${p.file} yourself."
        val hits = RommApi.roms(base, token, RommQuery(search = p.romm), 0, 30).games
        if (hits.isEmpty()) return "\"${p.romm}\" isn't on your RomM server. Add your copy of ${p.file} to RomM, then try again."
        val want = p.console.lowercase()
        val g = hits.firstOrNull { it.console.lowercase().contains(want) && it.title.contains(p.romm, true) }
            ?: hits.firstOrNull { it.console.lowercase().contains(want) } ?: hits.first()
        val url = g.url ?: return "RomM has no download for ${g.title}."
        val rel = "TVHub/Ports/${p.id}"
        val rb = Request.Builder().url(url).header("User-Agent", "TVHub").header("Authorization", "Bearer $token").build()
        val saved = Net.client(0).newCall(rb).execute().use { r ->
            if (!r.isSuccessful) throw Exception("RomM returned HTTP ${r.code}")
            val body = r.body!!
            GameFiles.save(ctx, rel, g.file ?: g.title, body.byteStream(), body.contentLength().takeIf { it > 0 } ?: g.size, null, progress)
        }
        return "Saved ${g.title} to ${saved.first().path}. In the game, pick that file (or folder) when it asks."
    }
}

/** Rooms for native ports in TV Hub's lobby: the game's own netcode does the playing; the lobby lists it and hands out the address. */
object NativeRooms {
    var hosting by mutableStateOf<String?>(null); private set      // port id
    var status by mutableStateOf<String?>(null)
    var joined by mutableStateOf<String?>(null)                      // what to type in the game
    private var socket: WebSocket? = null
    // Bumped on every open and close: callbacks from an earlier socket (closing late) leave the new room alone.
    @Volatile private var gen = 0

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
    /** This device's Tailscale address (100.64.0.0/10), when a VPN like Tailscale is on. */
    private fun vpnIp(): String? = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces().toList().flatMap { it.inetAddresses.toList() }
            .mapNotNull { it.hostAddress }.firstOrNull { Regex("^100\\.(6[4-9]|[7-9]\\d|1[01]\\d|12[0-7])\\.").containsMatchIn(it) }
    }.getOrNull()

    fun host(ctx: Context, p: Ports.Port, password: String) {
        close()
        val base = OnlineRooms.server(ctx).ifEmpty { status = "Set your game server first (Settings > App Behavior > Your TV Hub server)."; return }
        val mp = p.mp
        val url = base.replaceFirst("http", "ws") + "/host?game=" + enc(p.title) + "&console=" + enc("Native · " + p.category) + "&name=" + enc(CastHub.deviceName) +
            "&password=" + enc(password) + "&fid=" + Friends.myId + "&native=" + enc(mp.native ?: p.id) + "&gport=" + mp.gport + "&max=" + mp.max +
            (SetupServer.localIp()?.let { "&lan=$it" } ?: "") + (vpnIp()?.let { "&vpn=$it" } ?: "")
        status = "Opening a room…"; hosting = p.id
        val g = ++gen
        socket = Net.client(0).newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (g != gen) return
                val m = runCatching { JSONObject(text) }.getOrNull() ?: return
                when (m.optString("type")) {
                    "room" -> status = "Room ${m.getString("id")} is open. Now start hosting in ${p.title} (port ${mp.gport})."
                    "join" -> { status = "${m.optString("name")} is joining"
                        val fid = m.optString("fid").takeIf { it.isNotEmpty() && it != "null" }
                        android.os.Handler(android.os.Looper.getMainLooper()).post { Friends.metInGame(m.optString("name"), fid) } }
                }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { if (g != gen) return; status = "Room closed: ${t.message}"; hosting = null }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { if (g != gen) return; status = "Room closed. $reason"; hosting = null }
        })
    }

    fun join(ctx: Context, roomId: String, password: String = "") {
        close()
        val base = OnlineRooms.server(ctx).ifEmpty { status = "Set your game server first."; return }
        val url = base.replaceFirst("http", "ws") + "/join?room=" + roomId + "&name=" + enc(CastHub.deviceName) + "&password=" + enc(password) + "&fid=" + Friends.myId
        status = "Joining…"
        val g = ++gen
        socket = Net.client(0).newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                if (g != gen) return
                val m = runCatching { JSONObject(text) }.getOrNull() ?: return
                val n = m.optJSONObject("native") ?: return
                val ip = if (n.optBoolean("sameNetwork") && n.optString("lan").isNotEmpty() && n.optString("lan") != "null") n.optString("lan")
                    else n.optString("vpn").takeIf { it.isNotEmpty() && it != "null" } ?: n.optString("ip")
                joined = "$ip:${n.optInt("gport")}"
                status = "In ${m.optString("game")}: choose Join and type $joined" + if (!n.optBoolean("sameNetwork")) " (over the internet the host must forward port ${n.optInt("gport")}, or both use Tailscale)." else "."
                val hf = m.optString("hostFid").takeIf { it.isNotEmpty() && it != "null" }
                android.os.Handler(android.os.Looper.getMainLooper()).post { Friends.metInGame(m.optString("host"), hf) }
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { if (g != gen) return; status = "Couldn't join: ${t.message}" }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { if (g != gen) return; if (joined == null) status = reason.ifEmpty { "Couldn't join" } }
        })
    }

    fun close() { gen++; socket?.close(1000, "Closed"); socket = null; hosting = null; joined = null }
}

private fun openLink(ctx: Context, url: String) = runCatching {
    ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Games > Native ports: categories, then a game's page with install, game data, mods and online rooms. */
@Composable
fun PortsScreen(vm: GamesViewModel, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val (cats, ports) = remember { runCatching { Ports.load(ctx) }.getOrDefault(emptyList<String>() to emptyList()) }
    var cat by remember { mutableStateOf("All") }
    var open by remember { mutableStateOf<Ports.Port?>(null) }
    var coopOnly by remember { mutableStateOf(false) }
    open?.let { p -> PortPage(vm, p) { open = null }; return }
    BackHandler(onBack = onClose)
    val shown = ports.filter { (cat == "All" || it.category == cat) && (!coopOnly || it.mp.type != "none") }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("←") }
                Text("🛠 Native ports", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            }
            Text("Classic games rebuilt to run as real Android apps: no emulator, widescreen, high frame rates, mods. You need your own copy of each game (TV Hub gets it from RomM).",
                style = MaterialTheme.typography.bodySmall)
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(listOf("All") + cats) { c -> FilterChip(selected = cat == c, onClick = { cat = c }, label = { Text(c) }, modifier = Modifier.focusRing(ButtonShape)) }
                item { FilterChip(selected = coopOnly, onClick = { coopOnly = !coopOnly }, label = { Text("👥 Multiplayer") }, modifier = Modifier.focusRing(ButtonShape)) }
            }
        }
        items(shown.distinctBy { it.id }, key = { it.id }) { p ->
            val inst = remember(p.id, AppLauncher.changed) { Ports.installed(ctx, p) }
            val shape = androidx.compose.foundation.shape.RoundedCornerShape(18.dp)
            OutlinedCard(onClick = { open = p }, shape = shape, modifier = Modifier.fillMaxWidth().focusRing(shape, 1.015f)) {
                Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                        if (inst != null) Text("✓ Installed", color = Color(0xFF81C784), style = MaterialTheme.typography.bodySmall)
                    }
                    Text(p.category + " · " + when (p.mp.type) { "online" -> "🌐 Online multiplayer (up to ${p.mp.max}) · in TV Hub's lobby"; "local" -> "🎮 Local multiplayer (${p.mp.max})"; else -> "Single player" },
                        style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAB4C8))
                    Text(p.about, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun PortPage(vm: GamesViewModel, p: Ports.Port, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onClose)
    var msg by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(-1f) }
    var pw by remember { mutableStateOf("") }
    var rooms by remember { mutableStateOf<List<OnlineRooms.Room>>(emptyList()) }
    val inst = remember(p.id, AppLauncher.changed) { Ports.installed(ctx, p) }
    if (p.mp.native != null) LaunchedEffect(p.id, NativeRooms.hosting) {
        rooms = withContext(Dispatchers.IO) { runCatching { OnlineRooms.list(ctx).filter { it.native == p.mp.native } }.getOrDefault(emptyList()) }
    }
    fun run(block: suspend () -> String) = scope.launch {
        progress = 0f; msg = "Working…"
        msg = runCatching { block() }.getOrElse { it.message ?: "Something went wrong" }
        progress = -1f
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("←") }
            Text(p.title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        }
        Text(p.about)
        Text("You need: ${p.file}" + if (p.needNote.isNotEmpty()) "\n${p.needNote}" else "", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (inst != null) Button(onClick = { AppLauncher.open(ctx, inst.pkg) }, modifier = Modifier.focusRing(ButtonShape)) { Text("▶ Play") }
            Button(onClick = { run {
                val r = withContext(Dispatchers.IO) { Ports.installApp(ctx, p) { progress = it } }
                if (r.startsWith("This project has no")) openLink(ctx, p.page)
                r
            } }, modifier = Modifier.focusRing(ButtonShape)) { Text(if (inst != null) "Update app" else "1 · Install app") }
            Button(onClick = { run { withContext(Dispatchers.IO) { Ports.fetchData(ctx, vm, p) { progress = it } } } }, modifier = Modifier.focusRing(ButtonShape)) { Text("2 · Get my game from RomM") }
            OutlinedButton(onClick = { openLink(ctx, p.page) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Project page") }
        }
        if (progress >= 0) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        msg?.let { Text(Ui.tr(it), color = Color(0xFFFFD180)) }

        if (p.mods.isNotEmpty()) {
            Text("Mods and textures (optional)", style = MaterialTheme.typography.titleMedium)
            p.mods.forEach { m ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text((if (m.coop) "👥 " else "") + m.name)
                        Text(m.note, style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAB4C8))
                    }
                    if (m.url != null) TextButton(onClick = { openLink(ctx, m.url) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Get") }
                    else Text("Built in", style = MaterialTheme.typography.bodySmall)
                }
            }
            Text("Mods download in the browser into Download; most ports keep mods in their own folder, which Android only lets the port itself (or a file manager) write to. Open the port's mods folder from its menu.",
                style = MaterialTheme.typography.bodySmall)
        }

        Text("Multiplayer", style = MaterialTheme.typography.titleMedium)
        Text(p.mp.how, style = MaterialTheme.typography.bodySmall)
        if (p.mp.native != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (NativeRooms.hosting == p.id) OutlinedButton(onClick = { NativeRooms.close() }, modifier = Modifier.focusRing(ButtonShape)) { Text("Close my room") }
                else {
                    OutlinedTextField(pw, { pw = it }, singleLine = true, label = { Text("Room password (optional)") }, modifier = Modifier.width(240.dp))
                    Button(onClick = { NativeRooms.host(ctx, p, pw) }, modifier = Modifier.focusRing(ButtonShape)) { Text("🌐 Open a room in the lobby") }
                }
                if (NativeRooms.hosting == p.id) TextButton(onClick = { Friends.panel = true }, modifier = Modifier.focusRing(ButtonShape)) { Text("Invite friends") }
            }
            NativeRooms.status?.let { Text(Ui.tr(it), color = Color(0xFF80CBC4)) }
            NativeRooms.joined?.let { Text("Address: $it", style = MaterialTheme.typography.titleLarge) }
            if (rooms.isEmpty()) Text("No open rooms for this game right now.", style = MaterialTheme.typography.bodySmall)
            rooms.forEach { r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${r.host} · ${r.players + 1}/${r.max}" + (if (r.locked) " · 🔒" else "") + (if (Friends.friends.any { it.id == r.hostFid }) " · friend" else ""), modifier = Modifier.weight(1f))
                    Button(onClick = { NativeRooms.join(ctx, r.id, pw) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Join") }
                }
            }
            Text("The lobby finds the room and gives the address; the game itself connects. Same Wi-Fi works straight away. Over the internet the host forwards port ${p.mp.gport}, or everyone uses Tailscale (Settings > VPN).",
                style = MaterialTheme.typography.bodySmall)
        } else if (p.mp.type == "local") Text("Plug in or pair controllers; this game's multiplayer is on one screen.", style = MaterialTheme.typography.bodySmall)
    }
}
