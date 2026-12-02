package com.example.tvhub

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import okhttp3.Request
import org.json.JSONObject

/**
 * Watches playback (Live TV and Plex) so the assistant can tell why something buffers and fix it:
 * stalls, connection speed vs the stream's bitrate, dropped frames, the decoder in use and the buffer.
 * It recommends the best buffer ("cache") size for this device and connection, applies quick fixes
 * (buffer, real-time mode, HLS, Cloudflare DNS, decoder, tunneling) and restarts the player on the same channel.
 */
object PlaybackDoctor {
    private var player: ExoPlayer? = null
    private var stalls = 0
    private var stallMs = 0L
    private var stallStart = 0L
    private var dropped = 0
    private var startedAt = System.currentTimeMillis()
    private var bitrateEstimate = 0L
    private var decoder: String? = null
    private var video: Format? = null
    private var lastError: String? = null
    private var firstReady = false

    fun newStream() { stalls = 0; stallMs = 0; stallStart = 0; dropped = 0; startedAt = System.currentTimeMillis(); lastError = null; firstReady = false }

    fun attach(p: ExoPlayer) {
        player = p
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onPlaybackStateChanged(t: AnalyticsListener.EventTime, state: Int) {
                player = p
                val now = System.currentTimeMillis()
                if (state == Player.STATE_BUFFERING && firstReady) { stalls++; stallStart = now }
                if (state == Player.STATE_READY) { firstReady = true; if (stallStart > 0) { stallMs += now - stallStart; stallStart = 0 } }
            }
            override fun onBandwidthEstimate(t: AnalyticsListener.EventTime, loadMs: Int, bytes: Long, bitrate: Long) { bitrateEstimate = bitrate }
            override fun onDroppedVideoFrames(t: AnalyticsListener.EventTime, frames: Int, elapsedMs: Long) { dropped += frames }
            override fun onVideoDecoderInitialized(t: AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) { decoder = name }
            override fun onVideoInputFormatChanged(t: AnalyticsListener.EventTime, format: Format, eval: androidx.media3.exoplayer.DecoderReuseEvaluation?) { video = format }
            override fun onPlayerError(t: AnalyticsListener.EventTime, error: PlaybackException) { lastError = error.errorCodeName + ": " + (error.message ?: "") }
        })
    }

    private fun ramGb(ctx: Context): Double {
        val mi = ActivityManager.MemoryInfo(); (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        return mi.totalMem / 1_073_741_824.0
    }

    /** Downloads a few seconds of [url] (or its latest HLS segment) and returns megabits per second (blocking). */
    fun speedTest(url: String, ua: String = USER_AGENT): Double {
        var target = url
        if (url.contains(".m3u8")) {
            val text = Net.text(url, ua, 15)
            var line = text.lines().lastOrNull { it.isNotBlank() && !it.startsWith("#") } ?: return 0.0
            if (line.contains(".m3u8")) {   // master playlist: take the last variant, then its last segment
                val v = java.net.URI(url).resolve(line).toString()
                line = Net.text(v, ua, 15).lines().lastOrNull { it.isNotBlank() && !it.startsWith("#") } ?: return 0.0
                target = java.net.URI(v).resolve(line).toString()
            } else target = java.net.URI(url).resolve(line).toString()
        }
        val t0 = System.nanoTime()
        var bytes = 0L
        Net.client(15).newCall(Request.Builder().url(target).header("User-Agent", ua).build()).execute().use { r ->
            val src = r.body?.byteStream() ?: return 0.0
            val buf = ByteArray(64 * 1024)
            while (System.nanoTime() - t0 < 5_000_000_000L) { val n = src.read(buf); if (n < 0) break; bytes += n }
        }
        val sec = (System.nanoTime() - t0) / 1e9
        return if (sec > 0) bytes * 8 / sec / 1e6 else 0.0
    }

    /** Everything the assistant needs to judge buffering, as JSON text (blocking: runs a speed test when there's a stream). */
    fun diagnose(ctx: Context, streamUrl: String?): String {
        val p = player
        val mins = (System.currentTimeMillis() - startedAt) / 60_000.0
        val streamMbps = (video?.bitrate?.takeIf { it > 0 } ?: video?.peakBitrate?.takeIf { it > 0 })?.let { it / 1e6 }
        val speed = streamUrl?.let { runCatching { speedTest(it) }.getOrNull() }
        val o = JSONObject()
            .put("device", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL).put("device_power", BuiltinCores.tier(ctx)).put("ram_gb", "%.1f".format(ramGb(ctx)))
            .put("watching_minutes", "%.1f".format(mins)).put("stalls", stalls).put("seconds_stalled", stallMs / 1000)
            .put("buffered_seconds_ahead", p?.let { runCatching { it.totalBufferedDuration / 1000 }.getOrNull() })
            .put("state", when (p?.playbackState) { Player.STATE_BUFFERING -> "buffering"; Player.STATE_READY -> "playing"; Player.STATE_ENDED -> "ended"; else -> "idle" })
            .put("dropped_frames", dropped).put("decoder", decoder)
            .put("video", video?.let { "${it.width}x${it.height} ${it.sampleMimeType} ${if (it.frameRate > 0) "%.0f fps".format(it.frameRate) else ""}" })
            .put("stream_mbps", streamMbps?.let { "%.1f".format(it) }).put("player_bandwidth_estimate_mbps", "%.1f".format(bitrateEstimate / 1e6))
            .put("speed_test_mbps", speed?.let { "%.1f".format(it) }).put("stream_type", streamUrl?.let { if (it.contains(".m3u8")) "HLS" else if (it.contains(".ts")) "MPEG-TS" else "other" })
            .put("last_error", lastError)
            .put("settings", JSONObject().put("buffer_size", Opt.str("buffer_size", "default")).put("realtime_live", Opt.bool("realtime_live", false))
                .put("force_hls", Opt.bool(Opt.FORCE_HLS, false)).put("cloudflare_dns", Net.cloudflareOn).put("video_decoder", Opt.str("video_decoder", "hw"))
                .put("tunneling", Opt.bool("tunneling", false)).put("live_reconnect", Opt.bool(Opt.LIVE_RECONNECT, false)).put("afr", Opt.bool(Afr.KEY, false)))
            .put("recommended_buffer", recommendBuffer(ctx, speed, streamMbps))
        return o.toString()
    }

    /**
     * The best buffer for this device and connection: room for bursts when the connection is only a little faster
     * than the stream, smaller on devices with little memory (Fire TV Stick), real-time when the connection is
     * far faster and nothing stalls.
     */
    fun recommendBuffer(ctx: Context, speedMbps: Double?, streamMbps: Double?): String {
        val ram = ramGb(ctx)
        val cap = when { ram < 1.6 -> "default"; ram < 2.5 -> "big"; else -> "xl" }
        val order = listOf("xs", "s", "default", "big", "xl")
        fun capped(b: String) = if (order.indexOf(b) > order.indexOf(cap)) cap else b
        val ratio = if (speedMbps != null && streamMbps != null && streamMbps > 0) speedMbps / streamMbps else null
        return capped(when {
            ratio == null -> if (stalls >= 2) "big" else "default"
            ratio < 1.2 -> "xl"                         // barely enough: as much buffer as memory allows (and see the advice)
            ratio < 2.0 -> "big"
            ratio < 4.0 -> if (stalls >= 2) "big" else "default"
            else -> if (stalls == 0) "s" else "default"  // plenty of speed: start faster
        })
    }

    /** Saves a setting the doctor (or the assistant) changed. */
    fun apply(key: String, value: String) {
        when (key) {
            "buffer_size", "video_decoder" -> Opt.set(key, value)
            "realtime_live", "tunneling", Opt.FORCE_HLS, Opt.LIVE_RECONNECT, Net.CLOUDFLARE, Afr.KEY -> Opt.set(key, value.toBoolean())
            else -> throw IllegalArgumentException("Not a playback setting: $key")
        }
    }

    /** Restarts TV Hub (the player is built at start) and opens Live TV on the same channel. */
    fun restart(activity: android.app.Activity, tab: String = "LIVE") {
        val i = Intent(activity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra("profile_chosen", true).putExtra(Shortcuts.EXTRA, "tab:$tab")
        activity.startActivity(i)
        activity.finishAffinity()
        Runtime.getRuntime().exit(0)
    }
}
