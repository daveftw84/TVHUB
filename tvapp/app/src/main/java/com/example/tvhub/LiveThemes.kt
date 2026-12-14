package com.example.tvhub

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Big-event Live TV categories made from the guide (🏅 Olympics, 🏆 World Cup, 🏈 Super Bowl, 🗳 Election Results,
 * 🎬 Awards Night): while one is on, a category holds every channel showing it. No AI and no everyday themes; a
 * category only shows when 4+ of your own country's channels have it, and disappears when it's over.
 */
object LiveThemes {
    const val KEY = "live_themes"         // on by default
    /** [sports]: games may count (Olympics, World Cup). Other themes skip sports channels. */
    data class Theme(val name: String, val keywords: List<String>, val sports: Boolean = false)
    /** A theme needs this many channels, or it isn't worth a category. */
    private const val MIN_CHANNELS = 4
    private val sportyRx = Regex("(?i)sport|espn|\\bppv\\b|event|\\b(nfl|nba|nhl|mlb|ahl|ncaa\\w*|ufc|wwe)\\b|golf|deporte")

    /** Theme name -> channels airing it (now first). */
    var groups by mutableStateOf<Map<String, List<Channel>>>(emptyMap()); private set

    private val themes = listOf(
        Theme("🏅 Olympics", listOf("olympic", "olympics", "paralympic", "juegos olímpicos"), sports = true),
        Theme("🏆 World Cup", listOf("world cup", "copa mundial", "copa del mundo"), sports = true),
        Theme("🏈 Super Bowl", listOf("super bowl"), sports = true),
        Theme("🗳 Election Results", listOf("election night", "election results", "decision 20", "america votes", "results night", "elecciones")),
        Theme("🎬 Awards Night", listOf("oscars", "academy awards", "golden globes", "grammy awards", "emmy awards")),
    )

    /** Rebuilds the categories from the guide (blocking: run off the main thread). */
    fun rebuild(live: LiveViewModel) {
        if (!Opt.bool(KEY, true)) { groups = emptyMap(); return }
        val now = System.currentTimeMillis()
        // Your own country's channels only (foreign channels made themes nobody here can follow).
        val chans = live.channels.distinctBy { it.key }.filter { PlaylistMix.regionOf(it) == null }
        // What's on each channel from 30 minutes ago to 4 hours from now.
        val window = chans.associateWith { ch -> live.programmesFor(ch).filter { it.end > now - 30 * 60_000L && it.start < now + 4 * 3_600_000L } }
        val out = LinkedHashMap<String, List<Channel>>()
        for (t in themes) {
            if (t.keywords.isEmpty()) continue
            val rx = Regex("(?i)(" + t.keywords.joinToString("|") { "\\b" + Regex.escape(it) } + ")")
            val hits = window.mapNotNull { (ch, ps) ->
                if (!t.sports && (EventName.event(ch.name) != null || sportyRx.containsMatchIn(ch.group + " " + ch.name))) return@mapNotNull null
                val p = ps.firstOrNull { p -> (t.sports || p.categories.none { it.contains("sport", true) }) &&
                    rx.containsMatchIn(p.title + " " + p.subTitle + " " + p.categories.joinToString(" ")) } ?: return@mapNotNull null
                Triple(ch, p.start <= now, p.start)
            }.sortedWith(compareBy({ !it.second }, { it.third })).map { it.first }
            if (hits.size >= MIN_CHANNELS) out[t.name] = hits
        }
        groups = out
    }
}
