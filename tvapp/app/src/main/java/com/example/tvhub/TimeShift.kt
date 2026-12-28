package com.example.tvhub

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Pause and rewind for live channels. The channel's one connection is written to files on the device as it comes in, and the
 * player reads from those files: pausing just leaves the reading behind, rewinding starts reading from an earlier place.
 * (A second connection would count against the provider's limit.) Anything that isn't a raw live stream plays as before.
 */
class TimeShift(ctx: Context) {
    class Session(val url: String, val ring: ShiftRing, val hls: Boolean) {
        lateinit var feed: TsFeed
        @Volatile var full = false
        internal @Volatile var pump: Pump? = null
        val receiving: Boolean get() = pump?.isAlive == true && !ring.finished
    }

    private val app = ctx.applicationContext
    private val root = File(app.cacheDir, "liveshift")
    @Volatile var session: Session? = null; private set
    @Volatile private var armed: String? = null
    /** The channel's time at the start of what the player has open. */
    @Volatile private var itemMs = 0L
    /** The files couldn't be written: off until the app starts again. */
    @Volatile private var broken = false
    /** Paused or watching behind live: a dropped connection is picked up again here, without the player noticing. */
    @Volatile var keepAlive = false
    @Volatile var paused = false
        set(v) { field = v; session?.ring?.hold = v }

    init { Thread { runCatching { root.listFiles()?.forEach { if (it.name != session?.ring?.name) it.deleteRecursively() } } }.start() }   // left by a crash

    private fun minutes() = Opt.str(KEY, "30").toIntOrNull() ?: 30
    val enabled: Boolean get() = !broken && minutes() > 0
    /** At most half of the free space (after leaving some for Android), never more than 6 GB. */
    private fun room(): Long { root.mkdirs(); return minOf((root.usableSpace - 500_000_000L) / 2, 6_000_000_000L) }

    /** The live link about to play (null: something else). The same link again goes on filling the same files. */
    fun arm(url: String?) {
        armed = url?.takeIf { enabled }
        keepAlive = false; paused = false
        val s = session ?: return
        if (s.url != armed || s.hls) close() else s.pump?.cancel()
    }
    fun close() {
        val s = session ?: return
        session = null
        s.pump?.cancel()
        Thread { Thread.sleep(500); s.ring.close() }.start()      // once the player has let go of it
    }
    /** Stops downloading; what's there can still be watched. */
    fun stop() { session?.pump?.cancel() }

    private fun create(url: String, hls: Boolean): Session? {
        val cap = room()
        if (cap < 60_000_000L) return null
        val dir = File(root, System.nanoTime().toString())
        val s = Session(url, ShiftRing(dir, cap, minutes() * 60_000L), hls)
        s.feed = TsFeed { b, o, n ->
            val ok = try { s.ring.append(b, o, n) } catch (e: IOException) { if (session === s) broken = true; throw e }
            if (!ok) s.full = true
        }
        s.feed.onPoint = { ms, key -> s.ring.point(ms, key) }
        s.ring.hold = paused
        session = s
        return s
    }

    /** Where the player is, on the channel's own clock. */
    fun at(positionMs: Long) = itemMs + positionMs
    fun opened(ms: Long) { itemMs = ms }

    // --- Raw streams: the player's own connection ---

    @Synchronized private fun begin(url: String): Session? {
        val s = session
        if (s != null && s.url == url && !s.hls) {
            s.pump?.let { it.cancel(); it.join(2_000); if (it.isAlive) return null }
            s.full = false; s.ring.again(); s.feed.reconnected()
            return s
        }
        close()
        return create(url, false)
    }

    /** Reads the connection into the files, on its own thread. */
    internal inner class Pump(private val s: Session, private val ua: String, private val first: DataSource?, private val cut: () -> Unit,
                              private val head: ByteArray, private val fromSeq: Long = -1) : Thread("live-shift") {
        @Volatile private var cancelled = false
        @Volatile private var copy: LiveCopy? = null
        fun cancel() { cancelled = true; runCatching { cut() }; copy?.cancel() }
        private fun going() = !cancelled && !s.full && (paused || System.currentTimeMillis() - s.ring.lastRead < 300_000L)

        override fun run() {
            var err: IOException? = null
            val live = first
            if (live != null) {
                try {
                    s.feed.feed(head, 0, head.size)
                    val b = ByteArray(64 * 1024)
                    while (going()) { val n = live.read(b, 0, b.size); if (n < 0) break; s.feed.feed(b, 0, n) }
                } catch (e: IOException) { err = e } catch (e: Exception) { err = IOException(e) }
                runCatching { live.close() }
            }
            if (going() && !broken && (first == null || keepAlive)) {
                err = null
                val c = LiveCopy(s.url, Net.client(20), ua, object : LiveCopy.Sink {
                    override fun write(b: ByteArray, off: Int, len: Int) = throw IOException("not MPEG-TS")
                    override fun full() = s.full
                }, ::going, s.feed, nextSeq = fromSeq, startedAt = if (first != null) System.currentTimeMillis() else 0L)
                copy = c
                runCatching { c.run() }
            }
            s.ring.finish(if (cancelled) IOException("stopped") else err)
        }
    }

    // --- HLS: only while paused (the player reads those itself) ---

    /** Paused on an HLS channel: keeps its pieces from number [seq] on, so it can go on from there. */
    fun keepHls(playlist: String, seq: Long, ua: String) {
        if (!enabled) return
        close()
        val s = create(playlist, true) ?: return
        s.pump = Pump(s, ua, null, {}, ByteArray(0), seq).also { it.start() }
    }

    // --- The player's side ---

    fun wrap(plain: DataSource.Factory, ua: String) = DataSource.Factory { Source(plain, ua) }

    private inner class Source(private val plain: DataSource.Factory, private val ua: String) : DataSource {
        private val listeners = ArrayList<TransferListener>()
        private var direct: DataSource? = null
        private var head = ByteArray(0); private var headAt = 0
        private var reader: ShiftRing.Reader? = null
        private var from: Uri? = null
        private var headers: Map<String, List<String>> = emptyMap()

        override fun addTransferListener(l: TransferListener) { listeners += l }
        override fun getUri(): Uri? = direct?.uri ?: from
        override fun getResponseHeaders(): Map<String, List<String>> = direct?.responseHeaders ?: headers

        override fun open(spec: DataSpec): Long {
            if (spec.uri.scheme == SCHEME) {
                val s = session ?: throw IOException("closed")
                from = spec.uri; headers = emptyMap()
                val at = spec.uri.lastPathSegment?.substringBefore('.')?.toLongOrNull() ?: 0L
                reader = s.ring.Reader(at + spec.position, s.feed.tables())
                return C.LENGTH_UNSET.toLong()
            }
            val link = spec.uri.toString()
            if (link != armed || spec.position != 0L || !enabled) {
                val d = plain.createDataSource(); listeners.forEach(d::addTransferListener); direct = d
                return d.open(spec)
            }
            var call: okhttp3.Call? = null
            val src = OkHttpDataSource.Factory(okhttp3.Call.Factory { r -> Net.client().newCall(r).also { call = it } }).setUserAgent(ua).createDataSource()
            listeners.forEach(src::addTransferListener)
            direct = src
            val len = src.open(spec)
            if (len != C.LENGTH_UNSET.toLong() || src.responseHeaders.keys.any { it.startsWith("icy-", true) }) return len
            val h = ByteArray(TsFeed.PACKET * 6); var n = 0
            while (n < h.size) { val r = src.read(h, n, h.size - n); if (r < 0) break; n += r }
            head = h.copyOf(n); headAt = 0
            if (!TsFeed.looksTs(h, n)) return len
            val s = (if (link == armed) begin(link) else null) ?: return len     // no room, or already another channel: plays without rewind
            // Going on after a drop: a little of what's there already, so the picture is back at once.
            val at = if (s.ring.end > 0) s.ring.placeFor(s.ring.endMs - 3_000) else 0L
            itemMs = if (at > 0) s.ring.msAt(at) else 0L
            from = src.uri; headers = src.responseHeaders
            reader = s.ring.Reader(at, if (at > 0) s.feed.tables() else ByteArray(0))
            direct = null
            s.pump = Pump(s, ua, src, { call?.cancel() }, head).also { it.start() }
            return len
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            reader?.let { r ->
                return try { r.read(b, off, len) }
                catch (e: InterruptedException) { throw InterruptedIOException() }
                // Watching from the files: reading the same place again can't help, so no quiet retries by the player.
                catch (e: IOException) { if (from?.scheme == SCHEME) throw DataSourceException(e, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) else throw e }
            }
            if (headAt < head.size) { val n = minOf(len, head.size - headAt); System.arraycopy(head, headAt, b, off, n); headAt += n; return n }
            return direct?.read(b, off, len) ?: -1
        }

        override fun close() {
            reader?.close(); reader = null
            val d = direct; direct = null; head = ByteArray(0); headAt = 0
            d?.close()
        }
    }

    companion object {
        const val KEY = "live_shift"
        const val SCHEME = "tvhubshift"
        fun uri(at: Long): Uri = Uri.parse("$SCHEME://live/$at.ts")
    }
}
