package com.example.tvhub

import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * This TV or phone hosts the TV Hub web app for everyone on its Wi-Fi: http://<this device>:8765/app in any browser.
 * It uses this device's own sign-ins, so guests don't sign in: its Plex (through here; the token stays on this device)
 * and its live TV channels (streams pass through here too). Off until turned on, home network only, optional PIN.
 * Same web app as TV Hub for Windows hosts; requests appear when a PC hub does it.
 */
object WebHost {
    const val ON = "web_app_on"
    const val PIN = "web_app_pin"
    /** Set by the app: the signed-in Plex server, and the channel list of the active playlist. */
    var plex: () -> PlexServer? = { null }
    var channels: () -> List<Channel> = { emptyList() }
    lateinit var app: Context

    private val TMDB_OK = Regex("^/(trending|discover|movie|tv)/[a-z0-9_/]+$")
    private val PLEX_OK = Regex("^/(library|hubs|photo|video/:/transcode|:/timeline|:/scrobble|:/unscrobble|identity|search)")
    private val secret: String get() = Opt.str("web_app_secret", "").ifEmpty {
        val b = ByteArray(24).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        Opt.set("web_app_secret", b); b
    }
    private fun sign(v: String): String {
        val m = Mac.getInstance("HmacSHA256"); m.init(SecretKeySpec(secret.toByteArray(), "HmacSHA256"))
        return m.doFinal(v.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
    }
    private fun authed(headers: Map<String, String>): Boolean {
        val pin = Opt.str(PIN, "")
        if (pin.isEmpty()) return true
        val c = Regex("(?:^|;\\s*)tvhub_web=([a-f0-9]+)").find(headers["cookie"].orEmpty())?.groupValues?.get(1)
        return c == sign("pin:$pin")
    }
    fun url(): String = "http://${SetupServer.localIp() ?: "this-device"}:${CastHub.port}/app"

    private fun head(out: OutputStream, status: String, type: String, len: Long?, extra: Map<String, String> = emptyMap()) {
        val h = StringBuilder("HTTP/1.1 $status\r\nContent-Type: $type\r\nConnection: close\r\nAccess-Control-Allow-Origin: *\r\n")
        if (len != null && len >= 0) h.append("Content-Length: $len\r\n")
        extra.forEach { (k, v) -> h.append("$k: $v\r\n") }
        out.write(h.append("\r\n").toString().toByteArray())
    }
    private fun text(out: OutputStream, status: String, type: String, body: String, extra: Map<String, String> = emptyMap()) {
        val b = body.toByteArray(); head(out, status, type, b.size.toLong(), extra); out.write(b); out.flush()
    }
    private fun json(out: OutputStream, o: Any, status: String = "200 OK") = text(out, status, "application/json", o.toString())
    private fun err(out: OutputStream, status: String, msg: String) = json(out, JSONObject().put("error", msg), status)

    private val MIME = mapOf("html" to "text/html; charset=utf-8", "js" to "text/javascript; charset=utf-8", "css" to "text/css",
        "svg" to "image/svg+xml", "webmanifest" to "application/manifest+json", "png" to "image/png", "json" to "application/json")

    private fun kindOf(u: String) = when {
        Regex("\\.m3u8(\\?|$)", RegexOption.IGNORE_CASE).containsMatchIn(u) -> "hls"
        Regex("\\.(mp4|m4v|webm|mkv)(\\?|$)", RegexOption.IGNORE_CASE).containsMatchIn(u) -> "file"
        else -> "ts"
    }

    /** Called by the device's local web server for /app and /webapp/…; false when it's not ours. */
    fun handle(method: String, path: String, rawQuery: String, query: Map<String, String>, headers: Map<String, String>, body: String, out: OutputStream): Boolean {
        if (path != "/app" && !path.startsWith("/app/") && !path.startsWith("/webapp/")) return false
        if (!Opt.bool(ON, false)) { text(out, "403 Forbidden", "text/plain; charset=utf-8", "The TV Hub web app is off on this device (Settings > Network > Web app)."); return true }
        if (path == "/app") { text(out, "302 Found", "text/plain", "", mapOf("Location" to "/app/")); return true }
        if (path.startsWith("/app/")) {
            val file = path.removePrefix("/app/").ifEmpty { "index.html" }
            if (file.contains("..")) { err(out, "403 Forbidden", "No"); return true }
            val bytes = runCatching { app.assets.open("web/$file").use { it.readBytes() } }.getOrNull()
            if (bytes == null) err(out, "404 Not Found", "Not found")
            else { head(out, "200 OK", MIME[file.substringAfterLast('.')] ?: "application/octet-stream", bytes.size.toLong()); out.write(bytes); out.flush() }
            return true
        }
        val parts = path.removePrefix("/webapp/").split('/')
        when (parts[0]) {
            "config" -> {
                val chs = channels()
                json(out, JSONObject().put("hub", true).put("host", "tv").put("name", CastHub.deviceName).put("pin", !authed(headers))
                    .put("plex", plex() != null).put("requests", false).put("tmdb", Tmdb.configured).put("party", OnlineRooms.server(app))
                    .put("live", JSONArray().apply { if (chs.isNotEmpty()) put(JSONObject().put("id", "tv").put("name", "Live TV").put("count", chs.size)) }))
                return true
            }
            "login" -> {
                val pin = runCatching { JSONObject(body).optString("pin") }.getOrDefault("")
                if (pin != Opt.str(PIN, "")) err(out, "401 Unauthorized", "Wrong PIN")
                else text(out, "200 OK", "application/json", "{\"ok\":true}", mapOf("Set-Cookie" to "tvhub_web=${sign("pin:$pin")}; Path=/; Max-Age=31536000; SameSite=Lax; HttpOnly"))
                return true
            }
        }
        if (!authed(headers)) { err(out, "401 Unauthorized", "PIN needed"); return true }
        when (parts[0]) {
            "plex" -> plexProxy(method, "/" + parts.drop(1).joinToString("/"), rawQuery, headers, out)
            "live" -> json(out, JSONArray().apply {
                channels().forEachIndexed { n, c -> put(JSONObject().put("n", n).put("name", c.name).put("group", c.group).put("logo", c.logo ?: "").put("kind", kindOf(c.url))) }
            })
            "ch" -> { val c = channels().getOrNull(parts.getOrNull(2)?.toIntOrNull() ?: -1); if (c == null) err(out, "404 Not Found", "No such channel") else pipe(c.url, headers, out) }
            // Discover lists (trending, top rated, by streaming service) with this device's TMDB key; the key stays here.
            "tmdb" -> {
                val sub = "/" + parts.drop(1).joinToString("/")
                if (!Tmdb.configured) err(out, "404 Not Found", "No TMDB key on this device")
                else if (!TMDB_OK.containsMatchIn(sub)) err(out, "403 Forbidden", "No")
                else runCatching { Tmdb.get(sub + (if (rawQuery.isNotEmpty()) "?$rawQuery" else ""), 6 * 3_600_000L) }
                    .onSuccess { json(out, it) }.onFailure { err(out, "502 Bad Gateway", it.message ?: "TMDB didn't answer") }
            }
            "seg" -> { val u = query["u"].orEmpty(); if (sign(u) != query["s"]) err(out, "403 Forbidden", "No") else pipe(u, headers, out) }
            else -> err(out, "404 Not Found", "Not found")
        }
        return true
    }

    private fun plexProxy(method: String, sub: String, rawQuery: String, headers: Map<String, String>, out: OutputStream) {
        val s = plex() ?: return err(out, "404 Not Found", "Plex isn't signed in on this device.")
        // Checked on the path as Plex will see it: "/library/../:/prefs" must not slip past the list.
        val clean = runCatching { java.net.URLDecoder.decode(sub, "UTF-8") }.getOrDefault(sub)
        if (clean.contains("..") || clean.contains('\\') || !PLEX_OK.containsMatchIn(sub)) return err(out, "403 Forbidden", "Not shared with the web app")
        val q = rawQuery.split('&').filter { it.isNotEmpty() && !it.startsWith("X-Plex-Token=") } + ("X-Plex-Token=" + java.net.URLEncoder.encode(s.token, "UTF-8"))
        val rb = Request.Builder().url(s.url.trimEnd('/') + sub + "?" + q.joinToString("&"))
            .header("Accept", headers["accept"] ?: "application/json").header("X-Plex-Token", s.token)
            .header("X-Plex-Product", "TV Hub").header("X-Plex-Client-Identifier", headers["x-plex-client-identifier"] ?: "tvhub-web")
            .header("X-Plex-Platform", "Chrome").header("X-Plex-Device-Name", "TV Hub web app")
        headers["range"]?.let { rb.header("Range", it) }
        if (method == "POST" || method == "PUT") rb.method(method, ByteArray(0).toRequestBody(null))
        runCatching {
            Net.client(0).newCall(rb.build()).execute().use { r ->
                val extra = listOf("Content-Range", "Accept-Ranges").mapNotNull { k -> r.header(k)?.let { k to it } }.toMap()
                head(out, "${r.code} ${r.message.ifEmpty { "OK" }}", r.header("Content-Type") ?: "application/octet-stream", r.body?.contentLength(), extra)
                r.body?.byteStream()?.copyTo(out); out.flush()
            }
        }.onFailure { runCatching { err(out, "502 Bad Gateway", "Plex: ${it.message}") } }
    }

    /** Streams a channel through here; HLS playlists are rewritten so every piece comes through here too. */
    private fun pipe(url: String, headers: Map<String, String>, out: OutputStream) {
        val rb = Request.Builder().url(url).header("User-Agent", Opt.str("user_agent", "").ifBlank { "TVHub" })
        headers["range"]?.let { rb.header("Range", it) }
        runCatching {
            Net.client(0).newCall(rb.build()).execute().use { r ->
                if (!r.isSuccessful) return@use err(out, "502 Bad Gateway", "HTTP ${r.code}")
                val type = r.header("Content-Type").orEmpty()
                val finalUrl = r.request.url.toString()
                if (type.contains("mpegurl", true) || Regex("\\.m3u8(\\?|$)", RegexOption.IGNORE_CASE).containsMatchIn(finalUrl)) {
                    val base = java.net.URI(finalUrl)
                    fun fix(u: String): String { val abs = base.resolve(u.trim()).toString(); return "/webapp/seg?u=${java.net.URLEncoder.encode(abs, "UTF-8")}&s=${sign(abs)}" }
                    val body = r.body!!.string().lines().joinToString("\n") { l ->
                        when { l.isBlank() -> l; l.startsWith("#") -> Regex("URI=\"([^\"]+)\"").replace(l) { m -> "URI=\"${fix(m.groupValues[1])}\"" }; else -> fix(l) }
                    }
                    text(out, "200 OK", "application/vnd.apple.mpegurl", body)
                } else {
                    val extra = listOf("Content-Range", "Accept-Ranges").mapNotNull { k -> r.header(k)?.let { k to it } }.toMap()
                    head(out, "${r.code} OK", type.ifEmpty { "video/mp2t" }, r.body?.contentLength(), extra)
                    r.body?.byteStream()?.copyTo(out); out.flush()
                }
            }
        }.onFailure { runCatching { err(out, "502 Bad Gateway", it.message ?: "Stream failed") } }
    }
}

@Composable
fun WebHostSettings() {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { WebHost.app = ctx.applicationContext }
    var pin by remember { mutableStateOf(Opt.str(WebHost.PIN, "")) }
    SettingsHeader("Web app for your Wi-Fi")
    SettingsCard {
        SwitchRow("Host the TV Hub web app", WebHost.ON, false,
            subtitle = "Anyone on this Wi-Fi opens it in a browser and watches with this device's Plex and live TV, without signing in.")
        if (Opt.bool(WebHost.ON, false)) Column(Modifier.padding(horizontal = 22.dp, vertical = 10.dp)) {
            if (!CastHub.running) Text("Turn on \"Receive casts\" so this device runs its local web server.", style = MaterialTheme.typography.bodySmall)
            val url = WebHost.url()
            Row {
                Image(remember(url) { SetupServer.qr(url, 300) }, "QR", Modifier.size(120.dp))
                Column(Modifier.padding(start = 12.dp)) {
                    Text(url, style = MaterialTheme.typography.titleMedium)
                    Text("Scan with a phone, or type it in any browser on this Wi-Fi.", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { Invite.showing = Invite.Pending("TV Hub web app", "Watch on TV Hub from your phone or laptop (on our Wi-Fi):", url) },
                        modifier = Modifier.focusRing(ButtonShape)) { Text("📨 Send it to someone") }
                }
            }
            OutlinedTextField(pin, { pin = it.filter(Char::isDigit).take(8); Opt.set(WebHost.PIN, pin) }, singleLine = true,
                label = { Text("PIN (optional, asked once per browser)") }, modifier = Modifier.fillMaxWidth())
        }
    }
}
