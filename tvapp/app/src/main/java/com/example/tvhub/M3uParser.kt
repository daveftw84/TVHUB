package com.example.tvhub

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

// A player name IPTV providers accept (some refuse apps they don't recognise). Settings can override it.
const val USER_AGENT = "VLC/3.0.20 LibVLC/3.0.20"

data class Channel(
    val name: String,
    val url: String,
    val group: String,
    val logo: String?,
    val tvgId: String?,
    val archiveDays: Int = 0,            // catch-up: how many days back the provider keeps
    val catchupSource: String? = null,   // catch-up address template (see Catchup)
    /** Unique id from the provider (Xtream Codes stream id), so channels that share a guide id stay separate. */
    val uid: String? = null,
) {
    /** Stable id used for favorites, order, hidden channels and watch history. Unique per channel. */
    val key: String get() = uid ?: ((tvgId?.let { "$it|" } ?: "") + name + "|" + group)
    /** The id older versions used (guide id or name), so saved favorites carry over. */
    val legacyKey: String get() = tvgId ?: name
}

object M3uParser {
    private val attr = Regex("""([\w-]+)="([^"]*)"""")

    fun fetch(playlistUrl: String): List<Channel> {
        // A playlist file copied onto this device.
        if (playlistUrl.startsWith("/")) return parse(java.io.File(playlistUrl).readText())
        val conn = URL(playlistUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        if (conn.responseCode !in 200..299) throw IOException("Playlist returned HTTP ${conn.responseCode}")
        return conn.inputStream.bufferedReader().use { parse(it.readText()) }
    }

    fun parse(text: String): List<Channel> {
        val out = mutableListOf<Channel>()
        var info: String? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.startsWith("#EXTINF") -> info = line
                line.isNotEmpty() && !line.startsWith("#") && info != null -> {
                    val attrs = attr.findAll(info).associate { it.groupValues[1] to it.groupValues[2] }
                    out += Channel(
                        name = info.substringAfterLast(',').trim().ifEmpty { "Channel ${out.size + 1}" },
                        url = line,
                        group = attrs["group-title"].orEmpty().ifEmpty { "Other" },
                        logo = attrs["tvg-logo"]?.ifEmpty { null },
                        tvgId = attrs["tvg-id"]?.ifEmpty { null },
                        archiveDays = (attrs["catchup-days"] ?: attrs["tvg-rec"] ?: attrs["timeshift"])?.toIntOrNull() ?: 0,
                        catchupSource = attrs["catchup-source"]?.ifEmpty { null }
                            ?: if (attrs["catchup"] in setOf("default", "append", "shift", "flussonic")) "@" + attrs["catchup"] else null,
                    )
                    info = null
                }
            }
        }
        return out
    }
}
