package com.example.tvhub

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.BindException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Tiny web server so you can type your Xtream Codes login or URLs on a phone instead of the TV remote.
 *
 * - Only runs while the Settings screen is open.
 * - Only reachable on your local network.
 * - Saving needs the 4-digit code shown on the TV, and locks after 5 wrong tries.
 * - The page never shows your saved URLs (they often contain provider logins).
 */
class SetupServer(
    private val onSave: (Setup) -> Unit,
) {
    /** What the phone sent. type is "xc" (server, user, pass) or "m3u" (playlist); either may be empty when only Trakt is set. */
    data class Setup(val type: String, val name: String, val server: String, val user: String, val pass: String,
                     val playlist: String, val epg: String, val trakt: String)

    val code: String = (SecureRandom().nextInt(9000) + 1000).toString()
    private val failures = AtomicInteger(0)
    @Volatile private var server: ServerSocket? = null

    /** Binds the first free port from 8080 and starts serving. Returns the port, or -1. */
    fun start(): Int {
        for (port in 8080..8089) {
            try {
                val s = ServerSocket(port)
                server = s
                thread(isDaemon = true) { serve(s) }
                return port
            } catch (_: BindException) {
            }
        }
        return -1
    }

    fun stop() {
        try {
            server?.close()
        } catch (_: IOException) {
        }
        server = null
    }

    private fun serve(s: ServerSocket) {
        while (!s.isClosed) {
            try {
                val client = s.accept()
                thread(isDaemon = true) { client.use { handle(it) } }
            } catch (_: IOException) {
                return
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 8192) return null
            sb.append(b.toChar())
        }
    }

    private fun handle(sock: Socket) {
        try {
            sock.soTimeout = 5_000
            val input = BufferedInputStream(sock.getInputStream())
            val out = sock.getOutputStream()
            val request = readLine(input) ?: return
            var length = 0
            while (true) {
                val h = readLine(input) ?: break
                if (h.isEmpty()) break
                if (h.startsWith("Content-Length:", ignoreCase = true)) {
                    length = h.substringAfter(':').trim().toIntOrNull() ?: 0
                }
            }
            val method = request.substringBefore(' ')
            val path = request.substringAfter(' ').substringBefore(' ')

            if (method == "POST" && path == "/save") {
                val buf = ByteArray(length.coerceIn(0, 16_384))
                var read = 0
                while (read < buf.size) {
                    val n = input.read(buf, read, buf.size - read)
                    if (n < 0) break
                    read += n
                }
                val form = String(buf, 0, read, Charsets.UTF_8).split('&').mapNotNull { kv ->
                    val i = kv.indexOf('=')
                    if (i < 0) null
                    else URLDecoder.decode(kv.substring(0, i), "UTF-8") to URLDecoder.decode(kv.substring(i + 1), "UTF-8")
                }.toMap()

                val xc = form["type"] == "xc"
                val playlist = if (xc) "" else form["playlist"].orEmpty().trim()
                val server = if (xc) form["server"].orEmpty().trim() else ""
                val user = if (xc) form["user"].orEmpty().trim() else ""
                val pass = if (xc) form["pass"].orEmpty() else ""
                val epg = form["epg"].orEmpty().trim()
                val trakt = form["trakt"].orEmpty().trim()
                val name = form["name"].orEmpty().trim().take(60)
                val hasXc = server.isNotEmpty() || user.isNotEmpty() || pass.isNotEmpty()
                when {
                    failures.get() >= MAX_FAILURES ->
                        respond(out, "429 Too Many Requests", page("Too many wrong codes. Close and reopen Settings on the TV to get a new code."))
                    form["code"]?.trim() != code -> {
                        failures.incrementAndGet()
                        respond(out, "403 Forbidden", page("Wrong code. Go back and check the code on your TV."))
                    }
                    playlist.isEmpty() && !hasXc && trakt.isEmpty() ->
                        respond(out, "400 Bad Request", page("Enter your Xtream Codes login, a playlist URL or a Trakt Client ID."))
                    hasXc && (server.isEmpty() || user.isEmpty() || pass.isEmpty()) ->
                        respond(out, "400 Bad Request", page("Xtream Codes needs the server address, the username and the password."))
                    (playlist.isNotEmpty() && !playlist.startsWith("http")) || (epg.isNotEmpty() && !epg.startsWith("http")) ->
                        respond(out, "400 Bad Request", page("URLs must start with http:// or https://"))
                    else -> {
                        // Check the Xtream login first, so a typo shows up on the phone, not later on the TV.
                        val problem = if (!hasXc) null else try {
                            XtreamApi.login(XtreamApi.Account(server, user, pass)); null
                        } catch (e: Exception) {
                            e.message ?: "Couldn't reach the server."
                        }
                        if (problem != null) respond(out, "400 Bad Request", page("Not saved: $problem Go back to fix it."))
                        else {
                            onSave(Setup(if (hasXc) "xc" else if (playlist.isNotEmpty()) "m3u" else "", name,
                                XtreamApi.normalize(server).takeIf { hasXc }.orEmpty(), user, pass, playlist, epg, trakt))
                            respond(out, "200 OK", page("Saved. Your TV is loading it now. You can close this page."))
                        }
                    }
                }
            } else {
                respond(out, "200 OK", FORM.replace("__PORTAL__", DefaultPortal.cached.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")))
            }
        } catch (_: Exception) {
        }
    }

    private fun respond(out: OutputStream, status: String, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        out.write(
            ("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
                "Content-Length: ${b.size}\r\nConnection: close\r\n\r\n").toByteArray()
        )
        out.write(b)
        out.flush()
    }

    private fun esc(s: String) =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun page(message: String) =
        """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
<body style="font-family:sans-serif;padding:24px;max-width:520px;margin:auto"><p>${esc(message)}</p></body>"""

    companion object {
        private const val MAX_FAILURES = 5

        private const val FORM = """<!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
<title>TV Hub setup</title>
<style>
body{font-family:sans-serif;padding:24px;max-width:520px;margin:auto}
input{width:100%;padding:10px;font-size:16px;box-sizing:border-box}
.pick label{display:inline-block;margin-right:18px;font-size:16px}.pick input{width:auto}
.hint{color:#666;font-size:13px}
</style>
<body>
<h2>TV Hub setup</h2>
<form method="post" action="/save" autocomplete="off">
<p class="pick"><label><input type="radio" name="type" value="xc" checked onclick="show()"> Xtream Codes</label>
<label><input type="radio" name="type" value="m3u" onclick="show()"> M3U link</label></p>
<div id="xc">
<p><label>Server address<br><input name="server" value="__PORTAL__" placeholder="http://example.com:8080" autocapitalize="off" autocorrect="off" spellcheck="false" inputmode="url"></label></p>
<p><label>Username<br><input name="user" autocapitalize="off" autocorrect="off" spellcheck="false"></label></p>
<p><label>Password<br><input name="pass" type="password" autocapitalize="off" autocorrect="off" spellcheck="false"></label></p>
<p class="hint">The TV checks the login before saving. The guide comes from your provider automatically.</p>
</div>
<div id="m3u" style="display:none">
<p><label>Playlist URL (M3U)<br><input name="playlist" placeholder="http://..." autocapitalize="off" autocorrect="off" spellcheck="false" inputmode="url"></label></p>
</div>
<p><label>Name (optional)<br><input name="name" placeholder="My provider"></label></p>
<p><label>Guide URL (XMLTV, optional: only if you want a different guide)<br><input name="epg" placeholder="http://..." autocapitalize="off" autocorrect="off" spellcheck="false" inputmode="url"></label></p>
<p><label>Trakt Client ID (optional)<br><input name="trakt" autocapitalize="off" autocorrect="off" spellcheck="false"></label></p>
<p><label>Code shown on your TV<br><input name="code" inputmode="numeric"></label></p>
<p><button style="padding:12px 24px;font-size:16px">Save</button></p>
<p class="hint">Leave the login and link empty to only set the Trakt Client ID. Your saved logins are never shown on this page.</p>
</form>
<script>
function show(){var x=document.querySelector('input[name=type]:checked').value=='xc';
document.getElementById('xc').style.display=x?'':'none';document.getElementById('m3u').style.display=x?'none':'';}
show();
</script></body>"""

        /** The TV's address on the local network, e.g. 192.168.1.20. */
        fun localIp(): String? = try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
                ?.hostAddress
        } catch (_: Exception) {
            null
        }

        fun qr(text: String, size: Int = 512): ImageBitmap {
            val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
            val pixels = IntArray(size * size)
            for (y in 0 until size) {
                for (x in 0 until size) {
                    pixels[y * size + x] = if (m.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            bmp.setPixels(pixels, 0, size, 0, 0, size, size)
            return bmp.asImageBitmap()
        }
    }
}
