package com.example.tvhub

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/** Which copy of a channel works: links that buffered, froze or failed in the last day are tried last. */
object StreamHealth {
    private val fails = HashMap<String, MutableList<Long>>()
    private const val DAY = 86_400_000L

    @Synchronized fun bad(url: String) {
        val l = fails.getOrPut(url) { mutableListOf() }
        l += System.currentTimeMillis(); while (l.size > 10) l.removeAt(0)
    }
    @Synchronized private fun score(url: String): Int {
        val now = System.currentTimeMillis()
        return fails[url]?.count { now - it < DAY } ?: 0
    }
    /** The primary link unless a backup has failed less often today. */
    fun best(primary: String, backups: List<String>): String =
        (listOf(primary) + backups).distinct().minByOrNull { score(it) } ?: primary
}

/**
 * What this TV can show and play: 4K, HDR10 / Dolby Vision, HEVC / AV1, and Dolby audio (passthrough to the receiver).
 * Used to pick the best Plex version of a title and shown in Settings > Player Behavior.
 */
object DeviceCaps {
    var uhd = false; private set
    var hdr10 = false; private set
    var dolbyVision = false; private set
    var hevc = false; private set
    var av1 = false; private set
    var dvDecoder = false; private set
    var eac3 = false; private set
    var atmos = false; private set
    var truehd = false; private set
    var dts = false; private set
    private var ready = false

    fun init(ctx: Context) {
        if (ready) return
        ready = true
        runCatching {
            val types = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
                .flatMap { it.supportedTypes.map { t -> t.lowercase() } }.toSet()
            hevc = "video/hevc" in types; av1 = "video/av01" in types; dvDecoder = "video/dolby-vision" in types
        }
        runCatching {
            val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
            @Suppress("DEPRECATION") val d = wm.defaultDisplay
            if (Build.VERSION.SDK_INT >= 23) uhd = d.supportedModes.any { maxOf(it.physicalWidth, it.physicalHeight) >= 3840 }
            if (Build.VERSION.SDK_INT >= 24) {
                @Suppress("DEPRECATION") val h = d.hdrCapabilities?.supportedHdrTypes ?: intArrayOf()
                hdr10 = android.view.Display.HdrCapabilities.HDR_TYPE_HDR10 in h
                dolbyVision = android.view.Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION in h && dvDecoder
            }
        }
        runCatching {
            val a = androidx.media3.exoplayer.audio.AudioCapabilities.getCapabilities(ctx)
            eac3 = a.supportsEncoding(androidx.media3.common.C.ENCODING_E_AC3)
            atmos = a.supportsEncoding(androidx.media3.common.C.ENCODING_E_AC3_JOC)
            truehd = a.supportsEncoding(androidx.media3.common.C.ENCODING_DOLBY_TRUEHD)
            dts = a.supportsEncoding(androidx.media3.common.C.ENCODING_DTS)
        }
    }

    fun summary(): String = listOfNotNull(
        if (uhd) "4K" else "HD only", if (dolbyVision) "Dolby Vision" else null, if (hdr10) "HDR10" else null,
        if (hevc) "HEVC" else null, if (av1) "AV1" else null,
        if (atmos) "Dolby Atmos out" else if (eac3) "Dolby Digital Plus out" else null,
        if (truehd) "TrueHD out" else null, if (dts) "DTS out" else null,
    ).joinToString(" · ")

    /**
     * Plex keeps several versions of a title (4K DV, 1080p...). Plays the best one this TV handles natively, so the
     * server never has to transcode: 4K only on a 4K screen (unless the user asked for 1080p), Dolby Vision only where
     * the screen and decoder do it, HEVC/AV1 only with a decoder.
     */
    fun pickMedia(media: JSONArray?): JSONObject? {
        if (media == null || media.length() == 0) return null
        if (media.length() == 1) return media.optJSONObject(0)
        val want4k = Opt.bool(PREFER_4K, true)
        return (0 until media.length()).mapNotNull { media.optJSONObject(it) }.maxByOrNull { m ->
            val res = m.optString("videoResolution").lowercase()
            val codec = m.optString("videoCodec").lowercase()
            val dv = m.optString("videoProfile").contains("dv", true) || streams(m).any { it.optBoolean("DOVIPresent") }
            val hdr = dv || streams(m).any { it.optString("colorTrc").let { t -> t == "smpte2084" || t == "arib-std-b67" } }
            var s = when (res) { "4k", "2160" -> 40; "1080" -> 30; "720" -> 20; else -> 10 }
            if (res == "4k" || res == "2160") { if (!uhd || !want4k) s -= 35 }
            if (codec == "hevc" && !hevc) s -= 50
            if (codec == "av1" && !av1) s -= 50
            if (dv) s += if (dolbyVision) 6 else if (hdr10) -2 else -20
            else if (hdr) s += if (hdr10) 4 else -15
            if (m.optString("audioCodec").lowercase() == "truehd" && !truehd) s -= 1
            s * 1000 + m.optInt("bitrate").coerceAtMost(999) / 1000
        }
    }
    private fun streams(m: JSONObject): List<JSONObject> {
        val st = m.optJSONArray("Part")?.optJSONObject(0)?.optJSONArray("Stream") ?: return emptyList()
        return (0 until st.length()).mapNotNull { st.optJSONObject(it) }.filter { it.optInt("streamType") == 1 }
    }
    const val PREFER_4K = "prefer_4k"
}
