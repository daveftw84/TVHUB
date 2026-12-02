package com.example.tvhub

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/**
 * The music player's audio step: measures the music (for the visuals) and, in karaoke mode, takes out
 * the voice (most songs have the singer in the middle, so left minus right leaves the band).
 */
object MusicAudio : BaseAudioProcessor() {
    @Volatile var karaoke = false
    /** Loudness 0..1: overall, bass, mid, treble (smoothed). */
    val levels = FloatArray(4)
    private var lowL = 0f; private var lowM = 0f

    override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (f.encoding == C.ENCODING_PCM_16BIT) f else AudioProcessor.AudioFormat.NOT_SET

    override fun queueInput(input: ByteBuffer) {
        val n = input.remaining()
        if (n == 0) return
        val out = replaceOutputBuffer(n)
        val ch = inputAudioFormat.channelCount
        input.order(ByteOrder.LITTLE_ENDIAN); out.order(ByteOrder.LITTLE_ENDIAN)
        var sum = 0f; var bass = 0f; var mid = 0f; var treble = 0f; var count = 0
        while (input.remaining() >= 2 * ch) {
            if (ch >= 2) {
                val l = input.short.toInt(); val r = input.short.toInt()
                repeat(ch - 2) { out.putShort(input.short) }   // keep any extra channels untouched (rare)
                if (karaoke) {
                    val side = ((l - r) * 0.9f).toInt().coerceIn(-32768, 32767).toShort()
                    out.putShort(side); out.putShort(side)
                } else { out.putShort(l.toShort()); out.putShort(r.toShort()) }
                val m = (l + r) / 65536f
                lowL += 0.02f * (m - lowL); lowM += 0.2f * (m - lowM)   // crude low-pass filters for bass / mid
                sum += m * m; bass += lowL * lowL; mid += (lowM - lowL).let { it * it }; treble += (m - lowM).let { it * it }
            } else {
                val s = input.short; out.putShort(s)
                val m = s / 32768f; sum += m * m
            }
            count++
        }
        out.flip()
        if (count > 0) {
            fun lvl(e: Float, gain: Float) = (sqrt(e / count) * gain).coerceIn(0f, 1f)
            val now = floatArrayOf(lvl(sum, 3f), lvl(bass, 5f), lvl(mid, 6f), lvl(treble, 9f))
            for (i in 0..3) levels[i] = levels[i] * 0.7f + now[i] * 0.3f
        }
    }
}

/** Synced lyrics from LRCLIB (lrclib.net, free and open). */
object Lyrics {
    data class Line(val ms: Long, val text: String)
    private val cache = HashMap<String, List<Line>?>()

    fun fetch(s: Song): List<Line>? {
        val key = s.artist + "|" + s.title
        synchronized(cache) { if (cache.containsKey(key)) return cache[key] }
        val title = s.title.replace(Regex("(?i)\\s*[\\(\\[](official|lyrics?|audio|video|hd|4k|remaster).*?[\\)\\]]"), "").trim()
        val artist = s.artist.removeSuffix(" - Topic").trim()
        fun enc(x: String) = java.net.URLEncoder.encode(x, "UTF-8")
        val result = runCatching {
            val o = JSONObject(Net.text("https://lrclib.net/api/get?artist_name=${enc(artist)}&track_name=${enc(title)}" +
                (if (s.durationSec > 0) "&duration=${s.durationSec}" else ""), "TVHub (lyrics)", 15, "Lyrics"))
            parse(o)
        }.getOrNull() ?: runCatching {
            val a = JSONArray(Net.text("https://lrclib.net/api/search?q=${enc("$artist $title")}", "TVHub (lyrics)", 15, "Lyrics"))
            (0 until a.length()).asSequence().mapNotNull { parse(a.getJSONObject(it)) }.firstOrNull()
        }.getOrNull()
        synchronized(cache) { cache[key] = result }
        return result
    }

    private fun parse(o: JSONObject): List<Line>? {
        val synced = o.optString("syncedLyrics").takeIf { it.isNotEmpty() && it != "null" }
        if (synced != null) {
            val re = Regex("\\[(\\d+):(\\d+)(?:[.:](\\d+))?]")
            return synced.lines().flatMap { line ->
                val text = line.replace(re, "").trim()
                re.findAll(line).map { m ->
                    val frac = m.groupValues[3].let { if (it.isEmpty()) 0 else (it + "00").take(3).toInt() }
                    Line(m.groupValues[1].toLong() * 60_000 + m.groupValues[2].toLong() * 1000 + frac, text)
                }.toList()
            }.sortedBy { it.ms }.takeIf { it.isNotEmpty() }
        }
        val plain = o.optString("plainLyrics").takeIf { it.isNotEmpty() && it != "null" } ?: return null
        return plain.lines().map { Line(-1, it) }
    }
}

/** Lyrics that follow the song: the current line big and bright (karaoke style when [big]). */
@Composable
fun LyricsView(song: Song, positionMs: Long, big: Boolean, modifier: Modifier = Modifier) {
    var lines by remember(song.url) { mutableStateOf<List<Lyrics.Line>?>(null) }
    var done by remember(song.url) { mutableStateOf(false) }
    LaunchedEffect(song.url) { lines = withContext(Dispatchers.IO) { Lyrics.fetch(song) }; done = true }
    val l = lines
    if (l == null) {
        Text(if (done) "No lyrics found for this song." else "Finding lyrics…", color = Color(0xCCFFFFFF), modifier = modifier.padding(16.dp))
        return
    }
    val synced = l.firstOrNull()?.ms?.let { it >= 0 } == true
    val cur = if (synced) l.indexOfLast { it.ms <= positionMs + 300 }.coerceAtLeast(0) else -1
    val state = rememberLazyListState()
    LaunchedEffect(cur) { if (cur >= 0) state.animateScrollToItem((cur - 2).coerceAtLeast(0)) }
    LazyColumn(modifier, state = state, horizontalAlignment = Alignment.CenterHorizontally, contentPadding = PaddingValues(vertical = 24.dp)) {
        itemsIndexed(l) { i, line ->
            val active = i == cur
            Text(line.text.ifEmpty { "♪" }, textAlign = TextAlign.Center,
                color = when { !synced -> Color.White; active -> Color.White; i < cur -> Color(0x66FFFFFF); else -> Color(0x99FFFFFF) },
                fontWeight = if (active) FontWeight.Black else FontWeight.Medium,
                fontSize = if (big) (if (active) 40.sp else 28.sp) else (if (active) 22.sp else 17.sp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (big) 8.dp else 4.dp))
        }
    }
}

/** Milkdrop-style visuals: glowing rings, spinning petals and colour washes that move with the beat. */
@Composable
fun MusicVisuals(modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "viz")
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(24_000, easing = LinearEasing)), label = "spin")
    val hue by t.animateFloat(0f, 360f, infiniteRepeatable(tween(40_000, easing = LinearEasing)), label = "hue")
    var lv by remember { mutableStateOf(FloatArray(4)) }
    LaunchedEffect(Unit) { while (true) { lv = MusicAudio.levels.copyOf(); delay(33) } }
    Canvas(modifier) {
        val c = Offset(size.width / 2, size.height / 2)
        val r = min(size.width, size.height) / 2
        val bass = lv[1]; val mid = lv[2]; val treble = lv[3]; val all = lv[0]
        fun col(shift: Float, a: Float) = Color.hsv((hue + shift) % 360f, 0.85f, 1f, a.coerceIn(0f, 1f))
        drawRect(Brush.radialGradient(listOf(col(0f, 0.35f + bass * 0.4f), col(120f, 0.15f), Color.Black), c, r * 1.6f))
        // Petals (kaleidoscope), opening with the bass.
        val petals = 12
        rotate(spin, c) {
            for (i in 0 until petals) {
                val a = i * 2 * PI / petals
                val len = r * (0.35f + bass * 0.55f)
                val end = Offset(c.x + cos(a).toFloat() * len, c.y + sin(a).toFloat() * len)
                drawLine(col(i * 30f, 0.55f + mid * 0.4f), c, end, strokeWidth = 6f + treble * 30f)
                drawCircle(col(i * 30f + 60f, 0.7f), radius = 8f + all * 40f, center = end)
            }
        }
        // Rings pulsing outwards.
        for (k in 1..5) {
            val rr = r * (0.15f * k + all * 0.25f) * (1f + 0.05f * sin((spin + k * 40) * PI / 180).toFloat())
            drawCircle(col(k * 50f, 0.35f + treble * 0.5f), radius = rr, center = c, style = Stroke(width = 3f + mid * 12f))
        }
        rotate(-spin * 1.7f, c) {
            for (i in 0 until 6) {
                val a = i * PI / 3
                val p = Offset(c.x + cos(a).toFloat() * r * 0.75f * (0.6f + mid), c.y + sin(a).toFloat() * r * 0.75f * (0.6f + mid))
                drawCircle(col(200f + i * 20f, 0.25f + treble * 0.6f), radius = 20f + treble * 70f, center = p)
            }
        }
    }
}

/** Full screen: visuals behind, album art and the song, lyrics (karaoke size) on top. */
@Composable
fun MusicStage(song: Song, positionMs: Long, karaoke: Boolean, onClose: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onClose)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        MusicVisuals(Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(Color(0x66000000)))
        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(song.title, color = Color.White, fontWeight = FontWeight.Black, fontSize = 26.sp, textAlign = TextAlign.Center)
            Text(song.artist + if (karaoke) "  ·  🎤 Karaoke: vocals down" else "", color = Color(0xCCFFFFFF), fontSize = 16.sp)
            LyricsView(song, positionMs, big = true, modifier = Modifier.weight(1f).fillMaxWidth())
            Text("Back to close", color = Color(0x88FFFFFF), fontSize = 12.sp)
        }
    }
}
