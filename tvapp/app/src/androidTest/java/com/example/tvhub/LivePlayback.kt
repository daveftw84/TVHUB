package com.example.tvhub

import android.app.Application
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.view.Surface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

/**
 * Pause, rewind and recording with a real video player on an Android emulator, against a pretend provider that sends a real
 * stream at its real speed, starts with a few seconds of repeat (as Xtream servers do) and can drop the connection.
 */
@RunWith(AndroidJUnit4::class)
class LivePlayback {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as Application
    private val video = inst.context.assets.open("live.ts").readBytes()
    /** The pieces of the sample, 2 seconds each. */
    private val pieces: List<IntRange> = inst.context.assets.open("live.m3u8").bufferedReader().readLines().filter { it.startsWith("#EXT-X-BYTERANGE:") }
        .map { l -> l.substringAfter(':').split('@').let { (n, o) -> o.toInt() until o.toInt() + n.toInt() } }

    private inner class Provider : AutoCloseable {
        private val s = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        private val began = SystemClock.elapsedRealtime() - 6_000
        private val open = java.util.concurrent.CopyOnWriteArrayList<Socket>()
        @Volatile var connections = 0
        @Volatile var down = false
        val url = "http://127.0.0.1:${s.localPort}"
        fun t() = SystemClock.elapsedRealtime() - began
        private fun byteAt(ms: Long): Int { val i = (ms / 2000).toInt(); if (i >= pieces.size) return video.size; val p = pieces[i]; return p.first + ((p.last + 1 - p.first) * (ms % 2000) / 2000).toInt() }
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
                path == "/raw.ts" -> {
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

    private val problems = ArrayList<String>()
    private lateinit var vm: LiveViewModel
    private var texture: SurfaceTexture? = null
    private var surface: Surface? = null
    private fun <T> main(f: () -> T): T { var v: T? = null; inst.runOnMainSync { v = f() }; @Suppress("UNCHECKED_CAST") return v as T }
    private fun say(s: String) = android.util.Log.i("LivePlayback", s)
    private fun state() = main { "pos ${vm.player.currentPosition} state ${vm.player.playbackState} playing ${vm.player.isPlaying} behind ${vm.behind} ${vm.behindMs} ms, item ${vm.player.currentMediaItem?.localConfiguration?.uri}, error ${vm.playError}" }
    private fun check(what: String, ok: Boolean) { val l = "${if (ok) "ok" else "WRONG"}: $what [${state()}]"; say(l); if (!ok) problems += l }
    private fun until(ms: Long, f: () -> Boolean): Boolean { val end = SystemClock.elapsedRealtime() + ms; while (SystemClock.elapsedRealtime() < end) { if (main(f)) return true; Thread.sleep(100) }; return false }
    /** Really playing: the position moves on and pictures are drawn. */
    private fun plays(ms: Long = 12_000): Boolean {
        if (!until(ms) { vm.player.isPlaying }) return false
        fun frames() = main { vm.player.videoDecoderCounters?.let { it.ensureUpdated(); it.renderedOutputBufferCount } ?: 0 }
        val p = main { vm.player.currentPosition }; val f = frames()
        Thread.sleep(2_000)
        val p2 = main { vm.player.currentPosition }; val f2 = frames()
        if (p2 - p < 1_000 || f2 - f < 10) say("position $p > $p2, frames $f > $f2")
        // An HLS position counts from the start of what the provider keeps, which moves along: there only the pictures tell.
        val moves = p2 - p >= 1_000 || main { vm.player.currentManifest != null && vm.player.isPlaying }
        return moves && f2 - f >= 10
    }

    private fun setUp() {
        main {
            Opt.init(app); Opt.set("onboarded", true); Opt.set(LangMode.FREE, false)
            vm = LiveViewModel(app)
            // Held on to: once collected, the decoder has nowhere to draw. Nothing takes the pictures out, so they're dropped as they come.
            texture = SurfaceTexture(false).apply { setDefaultBufferSize(256, 144) }; surface = Surface(texture)
            vm.player.setVideoSurface(surface)
        }
    }
    private fun done() { main { vm.playbackAllowed = false; vm.player.release() }; if (problems.isNotEmpty()) fail(problems.joinToString("\n")) }

    @Test fun rawStream() {
        setUp()
        Provider().use { p ->
            main { vm.play(Channel("Raw", p.url + "/raw.ts", "Test", null, null, uid = "raw"), remember = false) }
            check("a channel plays", plays(20_000))
            Thread.sleep(8_000)
            val lag = main { vm.behindMs }
            check("it can go back, over one connection", main { vm.canShift } && p.connections == 1)
            check("it's near live", lag < 9_000)

            check("back 8 seconds", main { vm.shiftBy(-8_000) }); check("plays after going back", plays())
            val back = main { vm.behindMs }
            check("it is about 8 seconds further back (was $lag, now $back)", back - lag in 5_000..13_000 && main { vm.behind })

            val at = main { vm.behindMs }
            main { vm.player.playWhenReady = false }; Thread.sleep(10_000); main { vm.player.playWhenReady = true }
            check("plays on after a pause", plays())
            val after = main { vm.behindMs }
            check("a pause of 10 seconds adds 10 seconds (was $at, now $after)", after - at in 8_500..12_500)
            check("still the one connection", p.connections == 1)

            p.drop(); Thread.sleep(6_000)
            check("a dropped connection isn't noticed when watching behind live", plays(100) && p.connections == 2 && main { vm.behind })

            main { vm.goLive() }; check("live again", plays() && !main { vm.behind } && main { vm.behindMs } < 9_000 && p.connections == 2)
            check("no further forward than live", !main { vm.shiftBy(30_000) })

            p.drop(); Thread.sleep(3_000)
            check("a dropped connection at live comes back by itself", plays(20_000) && p.connections >= 3)
            check("and it can still go back to before the drop", main { vm.shiftBy(-15_000) } && plays() && main { vm.behindMs } > 12_000)
        }
        done()
    }

    @Test fun hls() {
        setUp()
        Provider().use { p ->
            main { vm.play(Channel("HLS", p.url + "/h.m3u8", "Test", null, null, uid = "hls"), remember = false) }
            check("an HLS channel plays", plays(20_000))
            val before = main { vm.behindMs }
            main { vm.player.playWhenReady = false }; Thread.sleep(25_000); main { vm.player.playWhenReady = true }
            check("plays on after a pause longer than the provider keeps", plays())
            val after = main { vm.behindMs }
            check("where it was (was $before behind, now $after)", after in 20_000..45_000 && main { vm.behind })
            main { vm.goLive() }; check("live again", plays() && !main { vm.behind } && main { vm.behindMs } < 15_000)
        }
        done()
    }

    @Test fun off() {
        setUp(); main { Opt.set(TimeShift.KEY, "0") }
        Provider().use { p ->
            main { vm.play(Channel("Raw", p.url + "/raw.ts", "Test", null, null, uid = "raw"), remember = false) }
            check("turned off: plays as before, no going back", plays(20_000) && !main { vm.canShift })
        }
        main { Opt.set(TimeShift.KEY, "30") }
        done()
    }

    @Test fun recording() {
        main { Opt.init(app) }
        val dir = Recorder.dir(app); dir.listFiles()?.forEach { it.delete() }
        fun length(f: java.io.File): Long { var ms = 0L; TsFeed { _, _, _ -> }.also { t -> f.readBytes().let { b -> t.feed(b, 0, b.size) }; ms = t.clockMs }; return ms }
        val found = ArrayList<String>()
        Provider().use { raw -> Provider().use { h -> Provider().use { dead ->
            dead.down = true
            val end = System.currentTimeMillis() + 32_000
            main { Recorder.start(app, raw.url + "/raw.ts", "Raw one", end); Recorder.start(app, h.url + "/h.m3u8", "HLS one", end); Recorder.start(app, dead.url + "/raw.ts", "Dead one", end) }
            Thread.sleep(10_000); raw.down = true; raw.drop(); Thread.sleep(12_000); raw.down = false
            val limit = SystemClock.elapsedRealtime() + 40_000
            Thread.sleep(3_000)
            while (main { Recorder.active.isNotEmpty() } && SystemClock.elapsedRealtime() < limit) Thread.sleep(300)
            Thread.sleep(500)
        } } }
        val files = dir.listFiles().orEmpty().toList(); val infos = Recorder.infos(app)
        files.forEach { say("recorded ${it.name} ${it.length()} bytes, ${length(it)} ms, note ${infos[it.name]?.note}") }
        infos.values.forEach { say("note for ${it.name}: ${it.note}") }
        val r = files.firstOrNull { it.name.startsWith("Raw one") }; val h = files.firstOrNull { it.name.startsWith("HLS one") }
        if (r == null || length(r) < 28_000) found += "raw recording is missing or too short: ${r?.let { length(it) }}"
        if (r != null && infos[r.name]?.note?.contains("missing") != true) found += "nobody was told about the hole: ${infos[r.name]?.note}"
        if (h == null || length(h) < 24_000) found += "HLS recording is missing or too short: ${h?.let { length(it) }}"
        if (h != null && infos[h.name] != null) found += "HLS recording was fine but says ${infos[h.name]?.note}"
        if (infos.values.none { it.name == "Dead one" && "Nothing was recorded" in it.note }) found += "a dead channel's recording says nothing"
        if (files.size != 2) found += "files: ${files.map { it.name }}"
        if (Recorder.jobs(app).isNotEmpty()) found += "jobs left over"
        if (found.isNotEmpty()) fail(found.joinToString("\n"))
    }
}
