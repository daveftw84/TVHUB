package com.example.tvhub

import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.ExoPlayer

/**
 * What's on screen, for questions like "what did she say?", "where is Luke during all this?", "how did the
 * Raiders score?" or "where do I go from here?": the title and position, the last minutes of dialogue (captions as
 * they show, or the Plex subtitle file around the current time), the live game's plays, the game being played.
 */
object SceneContext {
    private val lines = ArrayDeque<Pair<Long, String>>()     // wall clock, caption text
    /** The Plex player (set by the Plex player): for the position in the video. */
    var plexPlayer: ExoPlayer? = null
    /** The game being played (set by the game player). */
    var game: String? = null

    fun attach(p: ExoPlayer) {
        p.addListener(object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                val t = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString(" ").replace('\n', ' ').trim()
                if (t.isEmpty()) return
                synchronized(lines) {
                    if (lines.lastOrNull()?.second == t) return
                    lines.addLast(System.currentTimeMillis() to t)
                    while (lines.size > 400) lines.removeFirst()
                }
            }
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) { synchronized(lines) { lines.clear() } }
        })
    }

    /** Captions shown in the last [minutes]. */
    fun recentCaptions(minutes: Int = 5): String {
        val from = System.currentTimeMillis() - minutes * 60_000L
        return synchronized(lines) { lines.filter { it.first >= from }.joinToString("\n") { it.second } }
    }

    private fun ms(t: String): Long? = Regex("(\\d+):(\\d\\d):(\\d\\d)[,.](\\d{1,3})").find(t)?.destructured?.let { (h, m, s, f) ->
        ((h.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + f.padEnd(3, '0').toLong()
    }

    /** Dialogue from the Plex subtitle file between [fromMs] and [toMs] (blocking). */
    fun plexDialogue(plex: PlexViewModel, item: PlexItem, fromMs: Long, toMs: Long): String? {
        val s = plex.server ?: return null
        val sub = item.subtitles.sortedBy { if (it.language?.startsWith(if (Ui.spanish) "es" else LangMode.lang ?: "en") == true) 0 else if (it.language?.startsWith("en") == true) 1 else 2 }
            .firstOrNull { it.codec == null || it.codec.lowercase() in setOf("srt", "subrip", "vtt", "webvtt") } ?: return null
        val text = runCatching { Net.text(PlexApi.subtitleUrl(s, sub.key), USER_AGENT, 20, "Plex") }.getOrNull() ?: return null
        return text.replace("\r\n", "\n").split(Regex("\n{2,}")).mapNotNull { b ->
            val l = b.split('\n'); val t = l.indexOfFirst { "-->" in it }; if (t < 0) return@mapNotNull null
            val start = ms(l[t].substringBefore("-->")) ?: return@mapNotNull null
            if (start < fromMs || start > toMs) null
            else "[" + "%d:%02d".format(start / 60_000, start / 1000 % 60) + "] " + l.drop(t + 1).joinToString(" ").replace(Regex("<[^>]+>|\\{[^}]+\\}"), "")
        }.joinToString("\n").take(8000)
    }

    private fun clock(ms: Long) = if (ms >= 3_600_000) "%d:%02d:%02d".format(ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60) else "%d:%02d".format(ms / 60_000, ms / 1000 % 60)

    /** Everything about what's playing now, as text for the assistant (call on the main thread; it does network work on IO). */
    suspend fun describe(live: LiveViewModel, plex: PlexViewModel, tube: YouTubeViewModel, minutes: Int): String {
        val out = StringBuilder()
        plex.playing?.let { item ->
            val pos = plexPlayer?.currentPosition ?: item.viewOffset
            out.append("Plex: ").append(item.displayTitle)
            if (item.type == "episode") out.append(" S${item.season} E${item.index} \"${item.title}\"")
            if (item.year > 0) out.append(" (${item.year})")
            out.append(" — at ").append(clock(pos)).append(" of ").append(clock(item.duration)).append('\n')
            item.summary?.let { out.append("Summary: ").append(it.take(600)).append('\n') }
            val dialogue = recentCaptions(minutes).ifEmpty {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { plexDialogue(plex, item, (pos - minutes * 60_000L).coerceAtLeast(0), pos + 3000) }.orEmpty()
            }
            out.append(if (dialogue.isNotEmpty()) "Dialogue, last $minutes min (newest last):\n$dialogue\n" else "No subtitles available for the dialogue.\n")
            return out.toString()
        }
        tube.playing?.let { v -> out.append("YouTube: ").append(v.title).append(" by ").append(v.channel).append('\n'); recentCaptions(minutes).takeIf { it.isNotEmpty() }?.let { out.append("Captions:\n$it\n") }; return out.toString() }
        game?.let { g -> out.append("Game being played: ").append(g).append('\n') }
        live.current?.let { ch ->
            val (now, next) = live.nowNext(ch)
            out.append("Live TV: ").append(live.nameOf(ch)).append('\n')
            now?.let { out.append("On now: ").append(it.title).append(it.desc.takeIf { d -> d.isNotEmpty() }?.let { d -> " — " + d.take(400) } ?: "").append('\n') }
            next?.let { out.append("Next: ").append(it.title).append('\n') }
            recentCaptions(minutes).takeIf { it.isNotEmpty() }?.let { out.append("Captions, last $minutes min:\n$it\n") }
            // A live game: the play-by-play from ESPN.
            val hay = (live.nameOf(ch) + " " + (now?.title ?: "") + " " + now?.desc.orEmpty()).lowercase()
            val match = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { Espn.todayCached().values.flatten().flatMap { it.second }.filter { it.live || it.ended }
                    .firstOrNull { m -> listOfNotNull(m.away, m.home).count { t -> listOf(t.nick, t.name).any { it.length > 2 && hay.contains(it.lowercase()) } } >= 1 } }.getOrNull()
            }
            if (match != null) {
                out.append("Game: ${match.title} — ${match.away?.score ?: ""}-${match.home?.score ?: ""}, ${match.status}\n")
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Espn.recap(match) }.getOrNull() }?.let { out.append(it) }
            }
        }
        if (out.isEmpty()) out.append("Nothing is playing.")
        return out.toString()
    }
}
