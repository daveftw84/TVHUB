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
    /** The playlist's own group when you (or smart categories) moved it, so its key, favorites and order stay the same. */
    val origGroup: String? = null,
) {
    /** Stable id used for favorites, order, hidden channels and watch history. Unique per channel. */
    val key: String get() = uid ?: ((tvgId?.let { "$it|" } ?: "") + name + "|" + (origGroup ?: group))
    /** The id older versions used (guide id or name), so saved favorites carry over. */
    val legacyKey: String get() = tvgId ?: name
}

object M3uParser {
    private val attr = Regex("""([\w-]+)="([^"]*)"""")

    fun fetch(playlistUrl: String): List<Channel> {
        // A playlist file copied onto this device.
        if (playlistUrl.startsWith("/")) return java.io.File(playlistUrl).bufferedReader().use { parse(it.lineSequence()) }
        // Read line by line as it downloads: a 50 MB playlist never sits in memory as one giant string (matters on Fire TV sticks).
        return Net.get(playlistUrl, USER_AGENT, 60, "Playlist").use { r ->
            r.body!!.charStream().buffered(64 * 1024).use { parse(it.lineSequence()) }
        }
    }

    fun parse(text: String): List<Channel> = parse(text.lineSequence())

    /** The display name: everything after the first comma that isn't inside a quoted attribute ("News, Live" keeps its comma). */
    private fun nameOf(info: String): String {
        var quoted = false
        for (i in info.indices) {
            when (info[i]) {
                '"' -> quoted = !quoted
                ',' -> if (!quoted) return info.substring(i + 1).trim()
            }
        }
        return info.substringAfterLast(',').trim()
    }

    fun parse(lines: Sequence<String>): List<Channel> {
        val out = mutableListOf<Channel>()
        var info: String? = null
        var extGroup: String? = null
        for (raw in lines) {
            val line = raw.trim()
            when {
                line.startsWith("#EXTINF") -> { info = line; extGroup = null }
                // Some playlists give the group on its own line instead of group-title.
                line.startsWith("#EXTGRP:") -> extGroup = line.removePrefix("#EXTGRP:").trim().ifEmpty { null }
                line.isNotEmpty() && !line.startsWith("#") && info != null -> {
                    val attrs = attr.findAll(info).associate { it.groupValues[1] to it.groupValues[2] }
                    out += Channel(
                        name = nameOf(info).ifEmpty { attrs["tvg-name"]?.ifEmpty { null } ?: "Channel ${out.size + 1}" },
                        url = line,
                        group = attrs["group-title"]?.ifEmpty { null } ?: extGroup ?: "Other",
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
