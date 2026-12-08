package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import kotlinx.coroutines.delay

/**
 * Player extras from Settings > Player Behavior:
 * - Stats for nerds: a small corner box with resolution, frame rate, codecs, bitrate, buffer and dropped frames, to tell
 *   a bad stream from slow Wi-Fi.
 */
object PlayerExtras {
    const val STATS = "player_stats"

    /** The latest network speed estimate, per player (bits per second). */
    private val bandwidth = java.util.WeakHashMap<ExoPlayer, Long>()
    fun track(p: ExoPlayer) {
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) {
                synchronized(bandwidth) { bandwidth[p] = bitrateEstimate }
            }
        })
    }

    fun lines(p: ExoPlayer): List<String> {
        val v = p.videoFormat
        val a = p.audioFormat
        val out = ArrayList<String>()
        if (v != null) out += "${v.width}×${v.height}" + (v.frameRate.takeIf { it > 0 }?.let { " @ %.2f fps".format(it) } ?: "") +
            "  " + (v.codecs ?: v.sampleMimeType?.substringAfter('/') ?: "") +
            (v.colorInfo?.let { c -> if (c.colorTransfer == androidx.media3.common.C.COLOR_TRANSFER_ST2084) "  HDR10" else if (c.colorTransfer == androidx.media3.common.C.COLOR_TRANSFER_HLG) "  HLG" else "" } ?: "")
        if (a != null) out += "Audio " + (a.codecs ?: a.sampleMimeType?.substringAfter('/') ?: "") + "  ${a.channelCount} ch  ${a.sampleRate / 1000} kHz"
        val kbps = (v?.bitrate?.takeIf { it > 0 } ?: v?.averageBitrate?.takeIf { it > 0 })?.div(1000)
        val net = synchronized(bandwidth) { bandwidth[p] }?.div(1000)
        out += listOfNotNull(kbps?.let { "Video $it kbps" }, net?.let { "Network %.1f Mbps".format(it / 1000.0) }).joinToString("  ·  ").ifEmpty { "Bitrate unknown" }
        val dropped = p.videoDecoderCounters?.let { it.droppedBufferCount + it.skippedOutputBufferCount } ?: 0
        out += "Buffer %.1f s  ·  Dropped %d".format(p.totalBufferedDuration / 1000.0, dropped)
        out += when (p.playbackState) { Player.STATE_BUFFERING -> "Buffering…"; Player.STATE_READY -> if (p.isPlaying) "Playing" else "Paused"; Player.STATE_ENDED -> "Ended"; else -> "Idle" }
        return out
    }
}

/** Stats for nerds, in a corner over the video (when turned on in Settings > Player Behavior). */
@Composable
fun NerdStats(p: ExoPlayer, modifier: Modifier = Modifier) {
    if (!Opt.bool(PlayerExtras.STATS, false)) return
    var lines by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(p) { while (true) { lines = runCatching { PlayerExtras.lines(p) }.getOrDefault(emptyList()); delay(1000) } }
    Column(modifier.padding(16.dp).background(Color(0xB3000000), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 6.dp)) {
        lines.forEach { Text(it, color = Color.White, fontSize = 12.sp, fontFamily = FontFamily.Monospace) }
    }
}
