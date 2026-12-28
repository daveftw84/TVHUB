package com.example.tvhub

import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * MPEG-TS packets in, whole packets out. After a dropped connection the new one starts in the middle of a packet and often
 * repeats the last seconds: [reconnected] drops the repeat and counts what is really missing, by the stream's own clock.
 */
class TsFeed(private val now: () -> Long = System::currentTimeMillis, private val out: (ByteArray, Int, Int) -> Unit) {
    /** Called before the packet at a good place to start from: the clock, and whether a full picture starts there. */
    var onPoint: ((clockMs: Long, key: Boolean) -> Unit)? = null
    /** The stream's running time so far, without the jumps in its own clock. */
    @Volatile var clockMs = 0L; private set
    @Volatile var lostMs = 0L; private set
    /** The last tables (what's in the stream): a player starting in the middle gets these first. */
    @Volatile private var pat: ByteArray? = null
    @Volatile private var pmt: ByteArray? = null
    private var pmtPid = -1
    private var buf = ByteArray(PACKET * 700)
    private var have = 0
    private var synced = false
    private var pcrPid = -1
    private var lastPcr = -1L          // ms
    private var lastAt = 0L            // when the last kept packet came
    private var lastPoint = -10_000L
    private var joining = false
    private var joinAt = 0L
    private var joinPackets = 0

    fun tables(): ByteArray { val a = pat; val b = pmt; return if (a != null && b != null) a + b else ByteArray(0) }

    /** The connection was lost and a new one starts. */
    fun reconnected() { have = 0; synced = false; if (lastAt > 0) { joining = true; joinAt = now(); joinPackets = 0 } }

    fun feed(b: ByteArray, off: Int, len: Int) {
        var o = off; var left = len
        while (left > 0) {
            val n = minOf(left, buf.size - have)
            System.arraycopy(b, o, buf, have, n)
            have += n; o += n; left -= n
            drain()
        }
    }

    private fun drain() {
        var i = 0; var runFrom = 0
        fun flush(to: Int) { if (to > runFrom) out(buf, runFrom, to - runFrom); runFrom = to }
        while (true) {
            if (!synced) {
                flush(i)
                val s = findSync(buf, i, have)
                if (s < 0) { i = maxOf(i, have - PACKET * 3); runFrom = i; break }
                i = s; runFrom = s; synced = true
            }
            if (i + PACKET > have) break
            if (buf[i] != SYNC) { synced = false; continue }
            val pid = ((buf[i + 1].toInt() and 0x1F) shl 8) or (buf[i + 2].toInt() and 0xFF)
            var pcr = -1L; var key = false
            if (buf[i + 3].toInt() and 0x20 != 0) {
                val al = buf[i + 4].toInt() and 0xFF
                if (al > 0) {
                    val f = buf[i + 5].toInt()
                    key = f and 0x40 != 0
                    if (f and 0x10 != 0 && al >= 7) pcr = (((buf[i + 6].toLong() and 0xFF) shl 25) or ((buf[i + 7].toLong() and 0xFF) shl 17) or
                        ((buf[i + 8].toLong() and 0xFF) shl 9) or ((buf[i + 9].toLong() and 0xFF) shl 1) or ((buf[i + 10].toLong() and 0x80) shr 7)) / 90
                }
            }
            if (buf[i + 1].toInt() and 0x40 != 0) keepTables(pid, i)
            if (joining && !joined(pid, pcr)) { flush(i); i += PACKET; runFrom = i; continue }
            if (pcr >= 0 && (pcrPid < 0 || pid == pcrPid)) { pcrPid = pid; tick(pcr) }
            if (pid == pcrPid && (key || pcr >= 0 && clockMs - lastPoint >= 1_000) || lastPoint < 0) {
                flush(i); onPoint?.invoke(clockMs, key && pid == pcrPid); lastPoint = clockMs
            }
            i += PACKET
            lastAt = now()
        }
        flush(minOf(i, have))
        System.arraycopy(buf, i, buf, 0, have - i)
        have -= i
    }

    /** After a reconnect: false for a packet that repeats what we already have. */
    private fun joined(pid: Int, pcr: Long): Boolean {
        joinPackets++
        val waited = now() - lastAt
        val tooLong = now() - joinAt > 8_000 || joinPackets > 150_000
        if (lastPcr < 0 || tooLong || pcrPid < 0) { lost(waited); lastPcr = -1; pcrPid = -1; joining = false; return true }
        if (pcr < 0 || pid != pcrPid) return false
        val d = diff(pcr, lastPcr)
        if (d in -REPEAT_MS..0) return false
        if (d in 1..waited + REPEAT_MS) lost(d) else { lost(waited); lastPcr = -1 }
        joining = false
        return true
    }
    private fun lost(ms: Long) { if (ms > 1_000) lostMs += ms }

    private fun tick(pcr: Long) {
        if (lastPcr >= 0) {
            val d = diff(pcr, lastPcr)
            clockMs += if (d in 0..REPEAT_MS) d else (now() - lastAt).coerceIn(0, 10_000)   // the station's clock jumped: ours goes on
        }
        lastPcr = pcr
    }

    private fun keepTables(pid: Int, i: Int) {
        if (pid != 0 && pid != pmtPid) return
        val afc = (buf[i + 3].toInt() shr 4) and 3
        if (afc == 2 || afc == 0) return
        var p = i + 4 + if (afc == 3) 1 + (buf[i + 4].toInt() and 0xFF) else 0
        if (p >= i + PACKET) return
        p += 1 + (buf[p].toInt() and 0xFF)
        if (p + 8 >= i + PACKET) return
        val size = 3 + (((buf[p + 1].toInt() and 0x0F) shl 8) or (buf[p + 2].toInt() and 0xFF))
        if (p + size > i + PACKET) return      // spread over more packets: not kept
        if (pid == 0) {
            var e = p + 8
            while (e + 4 <= p + size - 4) {
                val program = ((buf[e].toInt() and 0xFF) shl 8) or (buf[e + 1].toInt() and 0xFF)
                if (program != 0) { pmtPid = ((buf[e + 2].toInt() and 0x1F) shl 8) or (buf[e + 3].toInt() and 0xFF); break }
                e += 4
            }
            pat = buf.copyOfRange(i, i + PACKET)
        } else pmt = buf.copyOfRange(i, i + PACKET)
    }

    companion object {
        const val PACKET = 188
        private const val SYNC: Byte = 0x47
        /** Up to this much is taken for a repeat (or a hole) of the same broadcast; more is a clock that started over. */
        private const val REPEAT_MS = 90_000L
        private const val WRAP = (1L shl 33) / 90
        private fun diff(a: Long, b: Long): Long { var d = a - b; if (d > WRAP / 2) d -= WRAP; if (d < -WRAP / 2) d += WRAP; return d }
        /** Where packets start: four in a row (or as many as there are, at least two). */
        private fun findSync(b: ByteArray, from: Int, to: Int): Int {
            var i = from
            while (i + PACKET * 3 < to) {
                if (b[i] == SYNC && b[i + PACKET] == SYNC && b[i + PACKET * 2] == SYNC && b[i + PACKET * 3] == SYNC) return i
                i++
            }
            return -1
        }
        /** Is this the start of an MPEG-TS stream? Needs about 1 KB. */
        fun looksTs(b: ByteArray, len: Int): Boolean = findSync(b, 0, len) in 0 until PACKET
    }
}

/**
 * Copies a live stream (a raw stream or an HLS playlist) until told to stop, whatever happens to the connection: it connects
 * again, goes on where it was, and keeps count of what is missing. Used by recordings and by pausing live TV.
 */
class LiveCopy(
    private val url: String,
    private val client: OkHttpClient,
    private val userAgent: String,
    private val sink: Sink,
    private val keepGoing: () -> Boolean,
    private val feed: TsFeed = TsFeed { b, o, n -> sink.write(b, o, n) },
    /** Other links of the same channel: used only while nothing has been saved yet (they can't be glued together). */
    private val backups: List<String> = emptyList(),
    /** HLS: the first piece to take (its number in the playlist), or -1 to start at live. */
    private var nextSeq: Long = -1,
    /** Going on with something already started: when its last bytes came. */
    startedAt: Long = 0,
    private val onState: (State) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    interface Sink {
        fun write(b: ByteArray, off: Int, len: Int)
        /** What the stream is, before the first bytes: "ts", "mp4" (HLS with fMP4 pieces) or "aac". */
        fun kind(ext: String) {}
        /** No room left. */
        fun full(): Boolean = false
    }
    enum class State { CONNECTING, RECEIVING, RECONNECTING }
    enum class End { DONE, FULL, PROTECTED, SPLIT_SOUND, DROPPED }
    data class Result(val end: End, val bytes: Long, val lostMs: Long, val drops: Int, val error: String?)

    private class Unsupported(val end: End) : Exception()
    private class Finished : Exception()

    private var kind: String? = if (startedAt > 0) "ts" else null
    private var bytes = 0L
    private var lost = 0L
    private var drops = 0
    private var error: String? = null
    private var lastAt = startedAt
    private var mapUrl: String? = null
    private var state: State? = null
    private var received = false      // on this connection
    @Volatile private var call: Call? = null
    @Volatile private var cancelled = false

    fun cancel() { cancelled = true; runCatching { call?.cancel() } }
    private fun going() = !cancelled && keepGoing()
    private fun state(s: State) { if (state != s) { state = s; onState(s) } }

    fun run(): Result {
        val began = now()
        var fails = 0; var turn = 0
        val links = (listOf(url) + backups).distinct()
        var end = End.DONE
        while (going()) {
            if (sink.full()) { end = End.FULL; break }
            state(if (bytes > 0 || lastAt > 0) State.RECONNECTING else State.CONNECTING)
            val t = now()
            received = false
            try { once(links[turn % links.size]) }
            catch (_: Finished) { fileEnded = true; break }
            catch (e: Unsupported) { end = e.end; break }
            catch (e: SinkFailed) { end = End.FULL; error = e.message; break }
            catch (e: Exception) { if (!cancelled) error = e.message ?: e.javaClass.simpleName }
            if (sink.full()) { end = End.FULL; break }
            if (!going()) break
            if (kind != null && kind != "ts" && bytes > 0 && nextSeq < 0) { end = End.DROPPED; break }   // can't be continued in the same file
            if (received) drops++
            if (received && now() - t > 15_000) fails = 0
            if (bytes == 0L && lastAt == 0L) turn++
            state(if (bytes > 0 || lastAt > 0) State.RECONNECTING else State.CONNECTING)
            pause(WAITS[minOf(fails++, WAITS.size - 1)])
        }
        // Missing at the start (it took a while to connect) and at the end (it never came back).
        val stopped = now()
        val tail = if (lastAt == 0L) stopped - began else if (end == End.DONE && !fileEnded) stopped - lastAt else 0L
        if (tail > quietMs) lost += tail
        return Result(end, bytes, lost + feed.lostMs, drops, error)
    }
    private val runAt = now()
    private var fileEnded = false
    /** Longer than this without anything new means something is missing (HLS comes in pieces of several seconds). */
    private var quietMs = 5_000L

    private fun pause(ms: Long) { val until = now() + ms; while (going() && now() < until) sleep(minOf(250L, maxOf(1L, until - now()))) }

    private class SinkFailed(m: String?) : Exception(m)
    private fun put(b: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        if (lastAt == 0L && now() - runAt > 5_000) lost += now() - runAt
        try { if (kind == "ts") feed.feed(b, off, len) else sink.write(b, off, len) } catch (e: IOException) { throw SinkFailed(e.message) }
        bytes += len; lastAt = now(); received = true
        state(State.RECEIVING)
    }

    private fun get(u: HttpUrl, range: String? = null): Response {
        val c = client.newCall(Request.Builder().url(u).header("User-Agent", userAgent).apply { if (range != null) header("Range", range) }.build())
        call = c
        if (cancelled) throw IOException("stopped")
        val r = c.execute()
        if (!r.isSuccessful) { val code = r.code; r.close(); throw IOException("HTTP $code") }
        return r
    }

    /** One connection, from start to drop. */
    private fun once(link: String) {
        get(link.toHttpUrl()).use { r ->
            val body = r.body ?: throw IOException("empty answer")
            val src = body.source()
            src.request(PROBE)
            val head = src.buffer.peek().let { p -> ByteArray(minOf(PROBE, src.buffer.size).toInt()).also { p.readFully(it) } }
            if (head.isEmpty()) throw IOException("empty answer")
            val start = String(head, 0, minOf(head.size, 64), Charsets.ISO_8859_1).trimStart('\u00EF', '\u00BB', '\u00BF', ' ', '\r', '\n')
            if (start.startsWith("#EXTM3U")) { val text = body.string(); hls(text, r.request.url); return }
            val ts = TsFeed.looksTs(head, head.size)
            val type = r.header("Content-Type").orEmpty()
            if (!ts && (type.startsWith("text/") || "json" in type || start.startsWith("<"))) throw IOException("not a video")
            if (kind == null) { kind = if (ts) "ts" else if ("mp4" in type) "mp4" else if ("aac" in type || "mpeg" in type && "audio" in type) "aac" else "ts?"; sink.kind(kind!!.removeSuffix("?")) }
            else if (!ts && kind == "ts") throw IOException("not a video")
            if (kind == "ts" && lastAt > 0) feed.reconnected()
            val input = body.byteStream()
            val b = ByteArray(64 * 1024)
            while (going() && !sink.full()) {
                val n = input.read(b)
                if (n < 0) { if (body.contentLength() > 0) throw Finished(); throw IOException("the stream ended") }
                put(b, 0, n)
            }
        }
    }

    // --- HLS ---
    private class Seg(val seq: Long, val uri: HttpUrl, val ms: Long, val range: LongRange?, val key: Key?, val map: HttpUrl?, val mapRange: LongRange?)
    private class Key(val uri: HttpUrl, val iv: ByteArray?)
    private class Media(val segs: List<Seg>, val targetMs: Long, val ended: Boolean)

    private fun hls(first: String, at0: HttpUrl) {
        var text = first; var at = at0
        if ("#EXT-X-STREAM-INF" in text) {
            at = pickVariant(text, at)
            get(at).use { text = it.body?.string().orEmpty(); at = it.request.url }
        }
        var bad = 0
        while (going()) {
            val pl = parse(text, at)
            quietMs = 5_000 + pl.targetMs * 3
            if (pl.segs.isEmpty() && pl.ended) throw Finished()
            pl.segs.firstOrNull()?.let { f ->
                val last = pl.segs.last().seq
                if (nextSeq < 0) nextSeq = if (pl.ended) f.seq else maxOf(f.seq, last - 2)
                else if (last < nextSeq - 3) { nextSeq = last; if (kind == "ts") feed.reconnected() }   // the station's numbering started over
            }
            for (s in pl.segs) {
                if (s.seq < nextSeq) continue
                if (!going()) return
                if (sink.full()) return
                if (s.seq > nextSeq) lost += (s.seq - nextSeq) * s.ms
                if (!piece(s)) lost += s.ms
                nextSeq = s.seq + 1
            }
            if (pl.ended) throw Finished()
            pause((pl.targetMs / 2).coerceIn(1_000, 5_000))
            if (!going()) return
            try { get(at).use { text = it.body?.string().orEmpty() }; bad = 0 }
            catch (e: IOException) { if (++bad >= 4) throw e }
        }
    }

    /** Saves one piece; a broken download goes on after what was already saved. False when it can't be had. */
    private fun piece(s: Seg): Boolean {
        s.map?.let { m ->
            if (mapUrl != m.toString() + s.mapRange) {
                val init = runCatching { open(m, s.mapRange, null, 0).use { it.readBytes() } }.getOrNull() ?: return false
                if (kind == null) { kind = "mp4"; sink.kind("mp4") }
                put(init, 0, init.size); mapUrl = m.toString() + s.mapRange
            }
        }
        var done = 0L
        val b = ByteArray(64 * 1024)
        for (t in 0 until 4) {
            if (!going()) return true
            try {
                open(s.uri, s.range, s.key, s.seq).use { input ->
                    var skip = done
                    while (going()) {
                        val n = input.read(b)
                        if (n < 0) { if (done == 0L) throw IOException("empty piece"); return true }
                        if (skip >= n) { skip -= n; continue }
                        val from = skip.toInt(); skip = 0
                        if (kind == null) {
                            kind = if (TsFeed.looksTs(b, n) || n < 800) "ts" else "aac"
                            sink.kind(kind!!)
                        }
                        put(b, from, n - from); done += n - from
                    }
                }
                return true
            } catch (e: IOException) {
                if (cancelled) return true
                error = e.message
                if (e.message == "HTTP 404" || e.message == "HTTP 410") { if (t >= 1) return false }
                pause(400L * (t + 1))
            }
        }
        return false
    }

    private fun open(u: HttpUrl, range: LongRange?, key: Key?, seq: Long): InputStream {
        val k = key?.let { keys.getOrPut(it.uri.toString()) { get(it.uri).use { r -> r.body!!.bytes() } } }
        val r = get(u, range?.let { "bytes=${it.first}-${it.last}" })
        var input: InputStream = r.body!!.byteStream()
        if (range != null && r.code == 200) {   // the server ignored the range
            var left = range.first
            while (left > 0) { val n = input.skip(left); if (n <= 0) break; left -= n }
            input = Limited(input, range.last - range.first + 1)
        }
        if (k == null) return input
        if (k.size != 16) { r.close(); throw Unsupported(End.PROTECTED) }
        val iv = key.iv ?: ByteArray(16).also { for (i in 0 until 8) it[15 - i] = (seq ushr (8 * i)).toByte() }
        return CipherInputStream(input, Cipher.getInstance("AES/CBC/PKCS5Padding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(k, "AES"), IvParameterSpec(iv)) })
    }
    private class Limited(val i: InputStream, var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else i.read().also { if (it >= 0) left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            return i.read(b, off, minOf(len.toLong(), left).toInt()).also { if (it > 0) left -= it }
        }
        override fun close() = i.close()
    }
    private val keys = object : LinkedHashMap<String, ByteArray>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 20
    }

    private fun pickVariant(text: String, base: HttpUrl): HttpUrl {
        val lines = text.lines().map { it.trim() }
        val apart = lines.filter { it.startsWith("#EXT-X-MEDIA:") }.map { attrs(it) }
            .filter { it["TYPE"] == "AUDIO" && !it["URI"].isNullOrEmpty() }.mapNotNull { it["GROUP-ID"] }.toSet()
        val all = lines.mapIndexedNotNull { i, l ->
            if (!l.startsWith("#EXT-X-STREAM-INF:")) null
            else lines.drop(i + 1).firstOrNull { it.isNotEmpty() && !it.startsWith("#") }?.let { attrs(l) to it }
        }
        if (all.isEmpty()) throw IOException("empty playlist")
        val whole = all.filter { it.first["AUDIO"] !in apart }
        if (whole.isEmpty()) throw Unsupported(End.SPLIT_SOUND)   // sound comes in its own stream: one file would be silent
        val best = whole.maxByOrNull { (it.first["RESOLUTION"]?.substringAfter('x')?.toLongOrNull() ?: 0L) * 1_000_000_000L + (it.first["BANDWIDTH"]?.toLongOrNull() ?: 0L) }!!
        return base.resolve(best.second) ?: throw IOException("bad playlist")
    }

    private fun parse(text: String, base: HttpUrl): Media {
        if (!text.trimStart('\uFEFF', ' ', '\r', '\n').startsWith("#EXTM3U")) throw IOException("not a playlist")
        var seq = 0L; var target = 6_000L; var ms = 0L; var ended = false
        var key: Key? = null; var map: HttpUrl? = null; var mapRange: LongRange? = null
        var range: LongRange? = null; var rangeEnd = 0L
        val out = ArrayList<Seg>()
        fun rangeOf(v: String, next: Long): LongRange? {
            val n = v.substringBefore('@').toLongOrNull() ?: return null
            val o = if ('@' in v) v.substringAfter('@').toLongOrNull() ?: 0L else next
            return o until o + n
        }
        for (raw in text.lines()) {
            val l = raw.trim()
            when {
                l.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> seq = l.substringAfter(':').trim().toLongOrNull() ?: 0L
                l.startsWith("#EXT-X-TARGETDURATION:") -> target = (l.substringAfter(':').trim().toDoubleOrNull() ?: 6.0).times(1000).toLong()
                l.startsWith("#EXTINF:") -> ms = ((l.substringAfter(':').substringBefore(',').trim().toDoubleOrNull() ?: 0.0) * 1000).toLong()
                l.startsWith("#EXT-X-BYTERANGE:") -> { range = rangeOf(l.substringAfter(':').trim(), rangeEnd); range?.let { rangeEnd = it.last + 1 } }
                l.startsWith("#EXT-X-ENDLIST") -> ended = true
                l.startsWith("#EXT-X-MAP:") -> attrs(l).let { a -> map = a["URI"]?.let { base.resolve(it) }; mapRange = a["BYTERANGE"]?.let { rangeOf(it, 0) } }
                l.startsWith("#EXT-X-KEY:") -> attrs(l).let { a ->
                    key = when (a["METHOD"]) {
                        null, "NONE" -> null
                        "AES-128" -> Key(a["URI"]?.let { base.resolve(it) } ?: throw Unsupported(End.PROTECTED), a["IV"]?.let(::hex))
                        else -> throw Unsupported(End.PROTECTED)
                    }
                }
                l.isEmpty() || l.startsWith("#") -> Unit
                else -> { base.resolve(l)?.let { out += Seg(seq, it, if (ms > 0) ms else target, range, key, map, mapRange) }; seq++; ms = 0; range = null }
            }
        }
        return Media(out, target, ended)
    }

    companion object {
        private const val PROBE = 188L * 6
        private val WAITS = longArrayOf(1_000, 2_000, 4_000, 8_000, 15_000, 30_000)
        private val ATTR = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")
        private fun attrs(l: String): Map<String, String> = ATTR.findAll(l.substringAfter(':')).associate { it.groupValues[1] to it.groupValues[2].trim('"') }
        private fun hex(s: String): ByteArray = s.removePrefix("0x").removePrefix("0X").padStart(32, '0').takeLast(32).chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}

/**
 * The last stretch of a live channel, kept in files on the device: written as it comes in, read from any place in it.
 * The oldest part goes when it is over [keepMs] long or [capBytes] big.
 */
class ShiftRing(private val dir: java.io.File, private val capBytes: Long, private val keepMs: Long, private val now: () -> Long = System::currentTimeMillis) {
    val name: String get() = dir.name
    private class Chunk(val from: Long, val ms: Long, val file: java.io.File)
    private class Point(val at: Long, val ms: Long, val key: Boolean)
    private val lock = Object()
    private val chunks = ArrayDeque<Chunk>()
    private val points = ArrayDeque<Point>()
    private var out: java.io.FileOutputStream? = null
    private var error: IOException? = null
    private var over = false       // nothing more will come (until [again])
    private var closed = false
    private var readAt = 0L        // where the player is reading
    @Volatile var end = 0L; private set
    @Volatile var endMs = 0L; private set
    @Volatile var lastRead = now(); private set
    /** Paused: what the player hasn't read yet is never thrown away. */
    @Volatile var hold = false

    val start: Long get() = synchronized(lock) { chunks.firstOrNull()?.from ?: end }
    val startMs: Long get() = synchronized(lock) { chunks.firstOrNull()?.ms ?: endMs }

    /** False when there's no room for more because the paused picture is the oldest thing here. */
    fun append(b: ByteArray, off: Int, len: Int): Boolean = synchronized(lock) {
        if (closed) throw IOException("closed")
        var o = off; var left = len
        while (left > 0) {
            val c = chunks.lastOrNull()
            if (c == null || end - c.from >= CHUNK) {
                if (!trim()) return false
                out?.close(); dir.mkdirs()
                val f = java.io.File(dir, "$end.ts")
                out = java.io.FileOutputStream(f)
                chunks.addLast(Chunk(end, endMs, f))
            }
            val n = minOf(left.toLong(), CHUNK - (end - chunks.last().from)).toInt()
            out!!.write(b, o, n)
            end += n; o += n; left -= n
        }
        lock.notifyAll()
        true
    }
    private fun trim(): Boolean {
        while (chunks.size > 1 && (end - chunks.first().from + CHUNK > capBytes || endMs - chunks[1].ms > keepMs)) {
            if (hold && readAt < chunks[1].from) return false
            chunks.removeFirst().file.delete()
            val s = chunks.first().from
            while (points.isNotEmpty() && points.first().at < s) points.removeFirst()
        }
        return true
    }
    fun point(ms: Long, key: Boolean) = synchronized(lock) { endMs = ms; points.addLast(Point(end, ms, key)); Unit }

    /** The best place to start for [ms]: the last full picture before it. */
    fun placeFor(ms: Long): Long = synchronized(lock) {
        val before = points.lastOrNull { it.key && it.ms <= ms } ?: points.firstOrNull { it.key } ?: points.lastOrNull { it.ms <= ms } ?: points.firstOrNull()
        before?.at ?: start
    }
    fun msAt(at: Long): Long = synchronized(lock) { points.lastOrNull { it.at <= at }?.ms ?: startMs }

    /** Nothing more comes: readers get what's left, then [e] (or the end). */
    fun finish(e: IOException?) = synchronized(lock) { over = true; error = e; lock.notifyAll() }
    /** A new connection goes on filling it. */
    fun again() = synchronized(lock) { over = false; error = null }
    val finished: Boolean get() = synchronized(lock) { over || closed }

    fun close() = synchronized(lock) {
        closed = true; runCatching { out?.close() }; out = null
        chunks.forEach { it.file.delete() }; chunks.clear(); points.clear(); dir.delete()
        lock.notifyAll()
    }

    inner class Reader(from: Long, private val head: ByteArray) {
        private var headAt = 0
        private var at = from
        private var chunk: Chunk? = null
        private var file: java.io.RandomAccessFile? = null
        /** Waits for more at the live end. -1 when it's over. */
        fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (headAt < head.size) { val n = minOf(len, head.size - headAt); System.arraycopy(head, headAt, b, off, n); headAt += n; return n }
            val n: Int
            synchronized(lock) {
                lastRead = now()
                while (!closed && !over && at >= end) { lock.wait(1_000); lastRead = now() }
                if (closed) throw IOException("closed")
                if (at >= end) { error?.let { throw it }; return -1 }
                val first = chunks.first().from
                if (at < first) at = first            // that part is gone: the oldest there is
                val c = chunks.last { it.from <= at }
                if (c !== chunk) { file?.close(); file = java.io.RandomAccessFile(c.file, "r"); chunk = c }
                n = minOf(len.toLong(), minOf(end, c.from + CHUNK) - at).toInt()
                readAt = at + n
            }
            val f = file!!
            f.seek(at - chunk!!.from); f.readFully(b, off, n)
            at += n
            return n
        }
        fun close() { runCatching { file?.close() }; file = null; chunk = null }
    }

    companion object { const val CHUNK = TsFeed.PACKET * 43_000L }   // about 8 MB, whole packets
}
