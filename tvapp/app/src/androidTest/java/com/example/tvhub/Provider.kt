package com.example.tvhub

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/** A pretend provider: a real stream at its real speed, a few seconds of repeat at the start (like Xtream servers), and it can drop. */
internal class Provider : AutoCloseable {
    private val assets = InstrumentationRegistry.getInstrumentation().context.assets
    private val video = assets.open("live.ts").readBytes()
    /** The pieces of the sample, 2 seconds each. */
    private val pieces: List<IntRange> = assets.open("live.m3u8").bufferedReader().readLines().filter { it.startsWith("#EXT-X-BYTERANGE:") }
        .map { l -> l.substringAfter(':').split('@').let { (n, o) -> o.toInt() until o.toInt() + n.toInt() } }
    private val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val began = SystemClock.elapsedRealtime() - 6_000
    private val open = java.util.concurrent.CopyOnWriteArrayList<Socket>()
    @Volatile var connections = 0
    @Volatile var down = false
    val url = "http://127.0.0.1:${s.localPort}"
    fun t() = SystemClock.elapsedRealtime() - began
    private fun byteAt(ms: Long): Int { val i = (ms / 2000).toInt(); if (i >= pieces.size) return video.size; val p = pieces[i]; return p.first + ((p.last + 1 - p.first) * (ms % 2000) / 2000).toInt() }
    /** Streams the app has open right now (a closed one is noticed at the next write). */
    fun openNow(): Int { Thread.sleep(1_500); return open.count { !it.isClosed } }
    fun drop() = open.forEach { runCatching { it.close() } }
    init { Thread { while (true) { val c = try { s.accept() } catch (_: Exception) { break }; Thread { runCatching { c.use { serve(it) } } }.start() } }.start() }
    private fun OutputStream.head(type: String, code: Int = 200, len: Int = -1) =
        write("HTTP/1.1 $code X\r\nContent-Type: $type\r\n${if (len >= 0) "Content-Length: $len\r\n" else ""}Connection: close\r\n\r\n".toByteArray())
    private fun serve(c: Socket) {
        val r = c.getInputStream().bufferedReader(); val path = r.readLine()?.split(" ")?.get(1) ?: return
        while (r.readLine()?.isNotEmpty() == true) { }
        val o = c.getOutputStream()
        if (down) { o.head("text/plain", 503); return }
        when {
            path.startsWith("/raw") -> {
                connections++; open += c
                o.head("video/mp2t")
                var b = byteAt((t() - 5_000).coerceAtLeast(0)) + 50      // in the middle of a packet
                while (true) { val e = byteAt(t()); if (e > b) { o.write(video, b, e - b); o.flush(); b = e }; Thread.sleep(40) }
            }
            path == "/h.m3u8" -> {
                val last = (t() / 2000).toInt().coerceAtMost(pieces.size); val first = maxOf(0, last - 6)
                val text = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:$first\n" + (first until last).joinToString("") { "#EXTINF:2.0,\ns$it.ts\n" }
                o.head("application/vnd.apple.mpegurl", len = text.length); o.write(text.toByteArray())
            }
            else -> { val p = pieces[path.drop(2).substringBefore('.').toInt()]; o.head("video/mp2t", len = p.last + 1 - p.first); o.write(video, p.first, p.last + 1 - p.first) }
        }
    }
    override fun close() { s.close(); drop() }
}
