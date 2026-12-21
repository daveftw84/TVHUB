package com.example.tvhub

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URLEncoder

/**
 * TV Hub for Windows (the PC hub): once this TV is paired, the PC does the AI work (Claude with the PC's key, so
 * the TV needs none), subtitle and caption translation, AI dubbing (ElevenLabs or free voices), requests straight to
 * Radarr / Sonarr, and keeps this TV's backups and settings (which can be changed from the PC). PC folders and
 * network shares show up in Files.
 */
object PcHub {
    private const val ADDR = "pc_hub"
    private const val TOKEN = "pc_hub_token"
    const val AI = "pc_hub_ai"          // use the PC for AI even when this TV has its own key
    const val BACKUP = "pc_hub_backup"  // daily backup to the PC
    const val BACKUP_PW = "pc_hub_backup_password"

    val base: String? get() = Opt.str(ADDR, "").trim().takeIf { it.isNotEmpty() }?.let { (if (it.startsWith("http")) it else "http://$it").trimEnd('/') }
    val token: String get() = Opt.str(TOKEN, "")
    val paired: Boolean get() = base != null && token.isNotEmpty()
    /** Claude goes through the PC: when this TV has no key of its own, or when chosen. */
    val forAi: Boolean get() = paired && (Opt.str("anthropic_key", "").isBlank() || Opt.bool(AI, true))

    var services by mutableStateOf<JSONObject?>(null)
        private set

    private fun req(path: String) = Request.Builder().url(base + path).header("X-TVHub-Token", token)

    fun get(path: String): String = Net.client(20).newCall(req(path).build()).execute().use { r ->
        val t = r.body?.string().orEmpty()
        if (!r.isSuccessful) throw IllegalStateException(runCatching { JSONObject(t).optString("error") }.getOrNull()?.ifEmpty { null } ?: "The PC said ${r.code}")
        t
    }
    fun post(path: String, body: String, type: String = "application/json", timeout: Long = 30): String =
        Net.client(timeout).newCall(req(path).post(body.toRequestBody(type.toMediaType())).build()).execute().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException(runCatching { JSONObject(t).optString("error") }.getOrNull()?.ifEmpty { null } ?: "The PC said ${r.code}")
            t
        }

    /** Finds TV Hub for Windows on this network (a UDP question every hub answers). */
    fun discover(): List<Pair<String, String>> = discoverFull().map { it.optString("addr") to it.optString("name", "PC") }

    /** Every hub's full answer (name, port, friend id and code), with its address in "addr". */
    fun discoverFull(): List<JSONObject> {
        val found = LinkedHashMap<String, JSONObject>()
        runCatching {
            DatagramSocket().use { s ->
                s.broadcast = true; s.soTimeout = 1500
                val q = "TVHUB?".toByteArray()
                s.send(DatagramPacket(q, q.size, InetAddress.getByName("255.255.255.255"), 8793))
                val buf = ByteArray(1024)
                val until = System.currentTimeMillis() + 1500
                while (System.currentTimeMillis() < until) {
                    val p = DatagramPacket(buf, buf.size)
                    runCatching { s.receive(p) }.getOrNull() ?: break
                    val o = runCatching { JSONObject(String(p.data, 0, p.length)) }.getOrNull() ?: continue
                    val addr = "${p.address.hostAddress}:${o.optInt("port", 8793)}"
                    found[addr] = o.put("addr", addr)
                }
            }
        }
        return found.values.toList()
    }

    fun pair(address: String, code: String) {
        val a = address.trim().let { if (it.contains(":") || it.startsWith("http")) it else "$it:8793" }
        Opt.set(ADDR, a)
        val name = android.provider.Settings.Global.getString(appCtx?.contentResolver, "device_name") ?: android.os.Build.MODEL
        val body = JSONObject().put("code", code.trim()).put("name", name).put("model", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        val r = Net.client(15).newCall(Request.Builder().url(base + "/pair").post(body.toString().toRequestBody("application/json".toMediaType())).build()).execute().use { r ->
            val t = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw IllegalStateException(runCatching { JSONObject(t).optString("error") }.getOrNull() ?: "The PC said ${r.code}")
            JSONObject(t)
        }
        Opt.set(TOKEN, r.getString("token"))
        Opt.set("pc_hub_id", r.getString("id"))
    }
    fun unpair() { Opt.set(TOKEN, null); services = null }

    private var appCtx: Context? = null

    /** Fills in what the PC offers (catalog, lobby, Jellyseerr, RomM) where this TV has nothing set. */
    fun syncServices() {
        val s = JSONObject(get("/services")); services = s
        s.optString("catalog").takeIf { it.isNotEmpty() && it != "null" }?.let { if (Opt.str("hub_server", "").isBlank()) Opt.set("hub_server", it) }
        s.optJSONObject("seerr")?.let { if (Opt.str("seerr_url", "").isBlank()) { Opt.set("seerr_url", it.optString("url")); Opt.set("seerr_key", it.optString("key")) } }
        s.optJSONObject("romm")?.let { r -> Opt.prefs()?.let { p -> if (p.getString("romm_url", "").isNullOrBlank()) p.edit().putString("romm_url", r.optString("url")).apply() } }
    }
    val canRequest: Boolean get() = paired && services?.optBoolean("requests") == true

    fun request(title: String, year: Int, movie: Boolean, imdb: String?, tmdb: Int?, tvdb: Int?): String {
        val o = JSONObject().put("type", if (movie) "movie" else "show").put("title", title)
        if (year > 0) o.put("year", year); imdb?.let { o.put("imdb", it) }; tmdb?.let { o.put("tmdb", it) }; tvdb?.let { o.put("tvdb", it) }
        val r = JSONObject(post("/request", o.toString()))
        return r.optString("status", "Requested")
    }

    // ------------------------------------------------------------------------ settings and backups on the PC
    /** Sends this TV's settings; applies changes made on the PC. Returns how many were applied. */
    fun checkIn(ctx: Context): Int {
        // Settings only: sign-ins, keys, passwords and playlists stay on the TV (they go only into the encrypted backup).
        val secret = Regex("token|secret|pass|playlists|_key|account|cookie|auth|reminders|downloads|crash", RegexOption.IGNORE_CASE)
        val prefs = Backup.dumpPrefs(ctx)
        for (f in prefs.keys()) { val o = prefs.getJSONObject(f); o.keys().asSequence().toList().filter { secret.containsMatchIn(it) }.forEach { o.remove(it) } }
        val r = JSONObject(post("/device/state", JSONObject().put("prefs", prefs).put("version", runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "").toString()))
        val pending = r.optJSONObject("pending") ?: return 0
        return Backup.applyPrefs(ctx, pending, clear = false)
    }
    fun backupNow(ctx: Context) {
        val bytes = Backup.bytes(ctx, Opt.str(BACKUP_PW, ""))
        Net.client(60).newCall(req("/device/backup").post(bytes.toRequestBody("application/octet-stream".toMediaType())).build()).execute().use { r ->
            if (!r.isSuccessful) throw IllegalStateException("The PC said ${r.code}")
        }
        Opt.set("pc_hub_backup_at", System.currentTimeMillis().toString())
    }
    data class Saved(val device: String, val name: String, val file: String, val at: Long)
    fun backups(): List<Saved> = JSONArray(get("/device/backups")).let { a ->
        (0 until a.length()).map { a.getJSONObject(it).let { o -> Saved(o.getString("device"), o.optString("name"), o.getString("file"), o.optLong("at")) } }
    }
    fun restore(ctx: Context, s: Saved, password: String): Int {
        val bytes = Net.client(60).newCall(req("/device/backups/${s.device}/${s.file}").build()).execute().use { it.body!!.bytes() }
        return Backup.readBytes(ctx, bytes, password)
    }

    /** While TV Hub is open: check in every minute, back up once a day. */
    suspend fun loop(ctx: Context) {
        appCtx = ctx.applicationContext
        var first = true
        while (true) {
            if (paired) withContext(Dispatchers.IO) {
                if (first) runCatching { syncServices() }
                val n = runCatching { checkIn(ctx) }.getOrDefault(0)
                if (n > 0) withContext(Dispatchers.Main) { android.widget.Toast.makeText(ctx, Ui.tr("Settings changed from the PC were applied."), android.widget.Toast.LENGTH_LONG).show() }
                val last = Opt.str("pc_hub_backup_at", "0").toLongOrNull() ?: 0
                if (Opt.bool(BACKUP, true) && System.currentTimeMillis() - last > 86_400_000L) runCatching { backupNow(ctx) }
            }
            first = false
            delay(60_000)
        }
    }

    // --------------------------------------------------------------------------------------------- files
    data class PcFile(val name: String, val path: String, val dir: Boolean, val size: Long, val kind: String)
    private fun files(json: String) = JSONArray(json).let { a -> (0 until a.length()).map { a.getJSONObject(it).let { o ->
        PcFile(o.optString("name"), o.optString("path"), o.optBoolean("dir", true), o.optLong("size"), o.optString("kind", "folder")) } } }
    fun roots(): List<PcFile> = files(get("/files"))
    fun list(path: String): List<PcFile> = files(get("/files/list?path=" + URLEncoder.encode(path, "UTF-8")))
    fun rawUrl(path: String) = "$base/files/raw?path=${URLEncoder.encode(path, "UTF-8")}&t=$token"
}

/** Files > PC: folders and network shares the PC shares with TVs. */
@Composable
fun PcFilesScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    var stack by remember { mutableStateOf<List<PcHub.PcFile>>(emptyList()) }
    var items by remember { mutableStateOf<List<PcHub.PcFile>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    val here = stack.lastOrNull()
    LaunchedEffect(here) {
        items = null; err = null
        items = withContext(Dispatchers.IO) { runCatching { if (here == null) PcHub.roots() else PcHub.list(here.path) } }.getOrElse { err = it.message; emptyList() }
    }
    BackHandler { if (stack.isEmpty()) onClose() else stack = stack.dropLast(1) }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row {
            TextButton(onClick = { if (stack.isEmpty()) onClose() else stack = stack.dropLast(1) }, modifier = Modifier.focusRing(ButtonShape)) { Text("←") }
            Text("PC" + stack.joinToString("") { " › " + it.name }, style = MaterialTheme.typography.titleLarge, maxLines = 1)
        }
        err?.let { Text(it, color = Color(0xFFFFB74D)) }
        if (items == null) Text("Loading…")
        if (items?.isEmpty() == true && err == null) Text(if (here == null) "The PC shares no folders yet: TV Hub for Windows › PC folders › Share." else "Empty folder")
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(items.orEmpty().distinctBy { it.path }, key = { it.path }) { f ->
                val icon = when { f.dir -> "📁"; f.kind == "video" -> "🎞"; f.kind == "audio" -> "🎵"; f.kind == "image" -> "🖼"; f.kind == "game" -> "🎮"; else -> "📄" }
                TextButton(onClick = {
                    when {
                        f.dir -> stack = stack + f
                        f.kind == "video" || f.kind == "audio" -> {
                            val url = PcHub.rawUrl(f.path)
                            if (ExternalPlayer.on) ExternalPlayer.toastIf(ctx, ExternalPlayer.play(ctx, android.net.Uri.parse(url), f.name, which = Opt.str(ExternalPlayer.KEY, "off")))
                            else VideoActivity.play(ctx, url, f.name)
                        }
                        else -> android.widget.Toast.makeText(ctx, Ui.tr("Only videos and music play from the PC."), android.widget.Toast.LENGTH_SHORT).show()
                    }
                }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) {
                    Text("$icon  ${f.name}", modifier = Modifier.weight(1f))
                    if (!f.dir) Text(FileManager.size(f.size), color = Color(0xFFAAAAAA))
                }
            }
        }
    }
}

/** Settings > Network > PC hub. */
@Composable
fun PcHubSettings() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var addr by remember { mutableStateOf(Opt.str("pc_hub", "")) }
    var code by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    var found by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var saved by remember { mutableStateOf<List<PcHub.Saved>?>(null) }
    var pw by remember { mutableStateOf(Opt.str(PcHub.BACKUP_PW, "")) }
    SettingsHeader("PC hub (TV Hub for Windows)")
    SettingsCard {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 10.dp)) {
            Text(if (PcHub.paired) "Paired with ${PcHub.base}. The PC does AI (no key needed here), translation, AI dubbing (ElevenLabs or free voices) and requests, keeps backups, and can change this TV's settings."
                else "Install TV Hub for Windows on your PC (github.com/daveftw84/TVHUB/releases), open TVs & backups › Show a code, then pair here.",
                style = MaterialTheme.typography.bodySmall)
            if (!PcHub.paired) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    TextButton(onClick = { msg = "Looking…"; scope.launch { found = withContext(Dispatchers.IO) { PcHub.discover() }; msg = if (found.isEmpty()) "No PC found: type its address." else null } },
                        modifier = Modifier.focusRing(ButtonShape)) { Text("Find my PC") }
                    found.forEach { (a, n) -> TextButton(onClick = { addr = a }, modifier = Modifier.focusRing(ButtonShape)) { Text("$n ($a)") } }
                }
                OutlinedTextField(addr, { addr = it }, singleLine = true, label = { Text("PC address") }, placeholder = { Text("192.168.1.20") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, singleLine = true, label = { Text("Code shown on the PC") }, modifier = Modifier.fillMaxWidth())
                TextButton(onClick = {
                    msg = "Pairing…"
                    scope.launch { msg = withContext(Dispatchers.IO) { runCatching { PcHub.pair(addr, code); PcHub.syncServices(); "Paired ✓" }.getOrElse { "Couldn't pair: ${it.message}" } } }
                }, modifier = Modifier.focusRing(ButtonShape)) { Text("Pair") }
            }
            msg?.let { Text(Ui.tr(it), color = Color(0xFFFFB74D)) }
        }
        if (PcHub.paired) {
            SettingsDivider()
            SwitchRow("Use the PC for AI", PcHub.AI, true, "Claude runs with the PC's key", note = "Assistant, sports picks, game help and Claude translation go through the PC, even if this TV has its own Anthropic key.")
            SettingsDivider()
            SwitchRow("Back up to the PC every day", PcHub.BACKUP, true, "Settings, menus, playlists and sign-ins, encrypted")
            Column(Modifier.padding(horizontal = 22.dp, vertical = 6.dp)) {
                OutlinedTextField(pw, { pw = it; Opt.set(PcHub.BACKUP_PW, it) }, singleLine = true, label = { Text("Backup password (optional)") }, modifier = Modifier.fillMaxWidth(),
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation())
                Row {
                    TextButton(onClick = { msg = "Backing up…"; scope.launch { msg = withContext(Dispatchers.IO) { runCatching { PcHub.backupNow(ctx); "Backed up ✓" }.getOrElse { it.message } } } },
                        modifier = Modifier.focusRing(ButtonShape)) { Text("Back up now") }
                    TextButton(onClick = { scope.launch { saved = withContext(Dispatchers.IO) { runCatching { PcHub.backups() }.getOrElse { msg = it.message; emptyList() } } } },
                        modifier = Modifier.focusRing(ButtonShape)) { Text("Restore…") }
                    TextButton(onClick = { PcHub.unpair(); msg = "Unpaired" }, modifier = Modifier.focusRing(ButtonShape)) { Text("Unpair") }
                }
                saved?.let { list ->
                    if (list.isEmpty()) Text("No backups on the PC yet.")
                    list.take(15).forEach { s ->
                        TextButton(onClick = {
                            scope.launch {
                                val r = withContext(Dispatchers.IO) { runCatching { PcHub.restore(ctx, s, pw) } }
                                r.onSuccess { (ctx as? android.app.Activity)?.let { Backup.restart(it) } }.onFailure { msg = it.message }
                            }
                        }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) {
                            Text("${s.name} · ${java.text.DateFormat.getDateTimeInstance().format(java.util.Date(s.at))}")
                        }
                    }
                }
                msg?.let { Text(Ui.tr(it), color = Color(0xFFFFB74D)) }
            }
        }
    }
}

/** Games > PC games: the PC's Steam library. Starts the game on the PC, then opens Moonlight (Apollo) or Steam Link here. */
@Composable
fun PcGamesDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var games by remember { mutableStateOf<List<JSONObject>?>(null) }
    var msg by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        games = withContext(Dispatchers.IO) { runCatching { JSONArray(PcHub.get("/steam/library")).let { a -> (0 until a.length()).map { a.getJSONObject(it) } } } }
            .getOrElse { msg = it.message; emptyList() }
    }
    fun stream() {
        val pm = ctx.packageManager
        val app = listOf("com.limelight", "com.limelight.noir", "com.valvesoftware.steamlink").firstNotNullOfOrNull { pm.getLeanbackLaunchIntentForPackage(it) ?: pm.getLaunchIntentForPackage(it) }
        if (app != null) ctx.startActivity(app.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        else msg = "Install Moonlight (with Apollo on the PC) or Steam Link to play here."
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { Text("PC games (Steam)") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                Text("Starts on your PC, then plays here through Moonlight (Apollo) or Steam Link. DLSS / FSR / frame generation run on the PC.", style = MaterialTheme.typography.bodySmall)
                msg?.let { Text(Ui.tr(it), color = Color(0xFFFFB74D)) }
                if (games == null) Text("Loading…")
                games.orEmpty().filter { it.optBoolean("installed") }.forEach { g ->
                    TextButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { runCatching { PcHub.post("/steam/launch", JSONObject().put("appid", g.optInt("appid")).toString()) } }
                                .onSuccess { stream() }.onFailure { msg = it.message }
                        }
                    }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) { Text("🎮  " + g.optString("name")) }
                }
                TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { runCatching { PcHub.post("/steam/bigpicture", "{}") } }; stream() } },
                    modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) { Text("Open Steam Big Picture on the PC") }
            }
        },
        confirmButton = { TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") } },
    )
}
