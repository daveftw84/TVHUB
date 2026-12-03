package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * AI dubbing (Settings > Player Behavior): your TV Hub server listens to the soundtrack, translates it and
 * speaks it in your language with an AI voice, a little ahead of playback. The video starts once about a
 * minute is ready; the voice then plays in sync over the original music and effects.
 */
object AiDub {
    val languages = listOf("off" to "Off", "es" to "Spanish", "en" to "English", "fr" to "French", "pt" to "Portuguese", "de" to "German", "it" to "Italian",
        // ElevenLabs (through the PC hub) speaks these too:
        "ja" to "Japanese", "ko" to "Korean", "zh" to "Chinese", "hi" to "Hindi", "ar" to "Arabic", "ru" to "Russian", "pl" to "Polish", "tr" to "Turkish",
        "nl" to "Dutch", "fil" to "Filipino", "vi" to "Vietnamese", "id" to "Indonesian", "ta" to "Tamil", "uk" to "Ukrainian", "sv" to "Swedish")
    val lang: String get() = Opt.str("ai_dub", "off")
    val on: Boolean get() = lang != "off" && Opt.str(VoiceDub.ENGINE, "auto") != "device" && server() != null
    const val BUFFER_SEC = 60

    fun server(): String? {
        if (PcHub.paired) return PcHub.base
        val typed = Opt.str("dub_server", "").trim()
        if (typed.isNotEmpty()) return (if (typed.startsWith("http")) typed else "http://$typed").trimEnd('/')
        val host = Opt.str("game_server", "").trim().ifEmpty { return null }.substringAfter("://").substringBefore("/").substringBefore(":")
        return "http://$host:8791"
    }

    private fun call(method: String, path: String, body: JSONObject? = null): JSONObject {
        val b = Request.Builder().url(server() + path).header("X-TVHub-Token", PcHub.token)
        if (body != null) b.method(method, body.toString().toRequestBody("application/json".toMediaType())) else if (method != "GET") b.method(method, null)
        Net.client(30).newCall(b.build()).execute().use { r ->
            val o = runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrDefault(JSONObject())
            if (!r.isSuccessful) throw IllegalStateException(o.optString("error").ifEmpty { "The dubbing server said ${r.code}" })
            return o
        }
    }

    /** Starts dubbing; returns the session and where its voice starts (ms; the PC aligns pieces so they can be reused). */
    fun start(url: String, startMs: Long, durationMs: Long, title: String = ""): Pair<String, Long> {
        val engine = if (Opt.str(VoiceDub.ENGINE, "auto") == "elevenlabs") "elevenlabs" else "auto"
        val o = call("POST", "/dub", JSONObject().put("url", url).put("lang", lang).put("start", startMs / 1000.0).put("duration", durationMs / 1000.0)
            .put("engine", engine).put("title", title))
        return o.getString("id") to (if (o.has("offset")) (o.getDouble("offset") * 1000).toLong() else startMs)
    }
    fun status(id: String) = call("GET", "/dub/$id/status")
    fun position(id: String, posMs: Long) = runCatching { call("POST", "/dub/$id/position", JSONObject().put("pos", posMs / 1000.0)) }
    fun stop(id: String) = runCatching { call("DELETE", "/dub/$id") }
    fun playlist(id: String) = server() + "/dub/$id/audio.m3u8" + (if (PcHub.paired) "?t=" + PcHub.token else "")
}

/**
 * Runs AI dubbing for [player] (the Plex video): holds the video until the voice is buffered, then plays the
 * voice in a second player kept in sync (the video's own sound is muted). Seeking far restarts the voice there.
 */
@Composable
fun BoxScope.AiDubController(player: ExoPlayer, url: String, durationMs: Long) {
    if (!AiDub.on) return
    val ctx = LocalContext.current
    var status by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(0f) }
    var failed by remember { mutableStateOf(false) }
    val voice = remember { ExoPlayer.Builder(ctx).setMediaSourceFactory(Net.mediaSources(ctx)).build() }
    DisposableEffect(Unit) { onDispose { voice.release(); player.volume = 1f } }

    LaunchedEffect(url) {
        while (!failed) {
            // Wait until the viewer actually starts (after the resume question), then hold the video.
            while (!player.playWhenReady) delay(300)
            var startMs = player.currentPosition
            player.playWhenReady = false
            status = "Preparing the ${AiDub.languages.firstOrNull { it.first == AiDub.lang }?.second ?: ""} AI voice…"
            val (id, voiceStart) = withContext(Dispatchers.IO) { runCatching { AiDub.start(url, startMs, durationMs) } }.getOrElse {
                status = "AI voice unavailable: ${it.message}. Playing the original sound."; failed = true; player.playWhenReady = true; return@LaunchedEffect
            }
            startMs = voiceStart
            // Buffer about a minute of voice first.
            while (true) {
                val st = withContext(Dispatchers.IO) { runCatching { AiDub.status(id) } }.getOrNull()
                val ready = st?.optInt("ready") ?: 0
                progress = (ready.toFloat() / AiDub.BUFFER_SEC).coerceIn(0f, 1f)
                if (st?.optString("error")?.takeIf { it.isNotEmpty() && it != "null" } != null && ready == 0) {
                    status = "AI voice failed: ${st.optString("error").take(120)}. Playing the original sound."
                    failed = true; player.playWhenReady = true; return@LaunchedEffect
                }
                if (failed) { withContext(Dispatchers.IO) { AiDub.stop(id) }; return@LaunchedEffect }
                if (ready >= AiDub.BUFFER_SEC || st?.optBoolean("done") == true) break
                delay(1500)
            }
            status = null
            voice.setMediaItem(MediaItem.fromUri(AiDub.playlist(id)))
            voice.prepare()
            voice.seekTo((player.currentPosition - startMs).coerceAtLeast(0))
            player.volume = 0f
            player.playWhenReady = true
            voice.playWhenReady = true
            // Keep the voice in step with the video.
            var lastReport = 0L
            var restart = false
            while (true) {
                if (failed) { player.volume = 1f; break }
                val target = player.currentPosition - startMs
                val readyMs = (withContext(Dispatchers.IO) { runCatching { AiDub.status(id) } }.getOrNull()?.optInt("ready") ?: 0) * 1000L
                if (target < -2000 || target > readyMs + 5000) { restart = true; break }   // seeked outside the dubbed part
                if (kotlin.math.abs(voice.currentPosition - target) > 400) voice.seekTo(target.coerceAtLeast(0))
                voice.playWhenReady = player.isPlaying || player.playWhenReady && player.playbackState == Player.STATE_BUFFERING
                if (System.currentTimeMillis() - lastReport > 15_000) { lastReport = System.currentTimeMillis(); withContext(Dispatchers.IO) { AiDub.position(id, player.currentPosition) } }
                delay(700)
            }
            voice.stop()
            withContext(Dispatchers.IO) { AiDub.stop(id) }
            if (!restart) break
        }
    }
    status?.let { msg ->
        Column(Modifier.align(Alignment.Center).padding(24.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xDD000000)).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text("🗣 " + msg, color = Color.White)
            if (!failed) {
                Spacer(Modifier.height(10.dp))
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.width(260.dp))
                Text("The video starts when about a minute is ready.", color = Color(0xFFAAAAAA), modifier = Modifier.padding(top = 6.dp))
            }
            TextButton(onClick = { failed = true; status = null; player.volume = 1f; player.playWhenReady = true },
                modifier = Modifier.focusRing(ButtonShape)) { Text("Play with the original sound") }
        }
    }
}
