package com.example.tvhub

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import kotlinx.coroutines.delay

/**
 * Voice control with Google Assistant ("Hey Google") and Alexa on Fire TV.
 *
 * - "Pause", "resume", "stop", "skip ahead 30 seconds": TV Hub's videos share one media session, which follows
 *   whichever video started playing last (Live TV, Plex, YouTube, recordings, casts, My Channels, web videos).
 *   Music has its own session (MusicService). The assistant sends those commands to the app that's playing.
 * - "Hey Google, play ESPN on TV Hub" / "search for Dune on TV Hub": the request arrives as an intent (MainActivity
 *   gives it to [target]); [carryOut] plays the matching live channel or Plex title, or opens the search with the words.
 * - "Alexa, play … on TV Hub" would need Amazon's Video Skill (a cloud service with a catalog), so on Fire TV Alexa
 *   opens the app and controls playback, and the search is the microphone button inside TV Hub.
 */
object VoiceControl {
    private var app: Context? = null
    private var session: MediaSession? = null

    /** Words for Home's search (from a voice "search for …"); Home's search takes them. */
    var searchText by mutableStateOf<String?>(null)

    fun init(ctx: Context) { app = ctx.applicationContext }

    /** Call once for each video player (next to RingDoor.track). */
    fun track(p: Player) {
        p.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) attach(p) }
        })
    }

    private fun attach(p: Player) {
        val ctx = app ?: return
        if (p.applicationLooper != Looper.getMainLooper()) return
        runCatching {
            val s = session
            if (s == null) {
                val open = PendingIntent.getActivity(ctx, 7, Intent(ctx, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                session = MediaSession.Builder(ctx, p).setId("tvhub_video").setSessionActivity(open).build()
            } else if (s.player !== p) {
                s.player = p
            }
        }
    }

    /** The request in a voice intent as a shortcut target ("play:…" or "search:…"), or null for other intents. */
    fun target(i: Intent?): String? {
        val q = (i?.getStringExtra(android.app.SearchManager.QUERY) ?: i?.getStringExtra("query")).orEmpty().trim()
        return when (i?.action) {
            "android.media.action.MEDIA_PLAY_FROM_SEARCH" -> "play:$q"
            Intent.ACTION_SEARCH, "com.google.android.gms.actions.SEARCH_ACTION" -> "search:$q"
            else -> null
        }
    }

    enum class Where { LIVE, LIBRARY, YOUTUBE, SEARCH, HOME, GUIDE, NONE }

    /** A channel name for comparing: "US| ESPN HD" and "espn" both become "espn". */
    // Built once: norm runs for every channel on each voice command.
    private val prefixRx = Regex("^\\W*[a-z]{2,4}\\s*[:|]+\\s*")
    private val fillerRx = Regex("\\b(channel|tv|hd|fhd|uhd|sd|4k|live)\\b")
    private val symbolsRx = Regex("[^\\p{L}\\p{N}]+")
    private fun norm(s: String): String {
        val n = s.lowercase().replace(prefixRx, "").replace(fillerRx, " ").replace(symbolsRx, "")
        return n.ifEmpty { s.lowercase().replace(symbolsRx, "") }
    }

    /** The best channel for [q] and how good the match is: 3 same name, 2 starts with it, 1 contains it. */
    private fun bestChannel(chs: List<Channel>, q: String): Pair<Channel, Int>? {
        val n = norm(q)
        if (n.isEmpty()) return null
        return chs.mapNotNull { c ->
            val cn = norm(c.name)
            val score = when {
                cn == n -> 3
                cn.startsWith(n) -> 2
                n.length >= 3 && cn.contains(n) -> 1
                else -> 0
            }
            if (score > 0) Triple(c, score, cn.length) else null
        }.sortedWith(compareByDescending<Triple<Channel, Int, Int>> { it.second }.thenBy { it.third })
            .firstOrNull()?.let { it.first to it.second }
    }

    /**
     * Carries out a voice request, from Google Assistant or a watch. "Play …": "home" and "guide" open them, "… on
     * YouTube" plays the first video, a channel with that exact name wins, then a Plex title with that exact name
     * (or the only match), then a show on a channel right now, then a channel whose name starts with or contains the
     * words; otherwise the search opens with them. "Hey Google, play TV Hub" (nothing said) resumes the last channel.
     */
    suspend fun carryOut(target: String, live: LiveViewModel, plex: PlexViewModel, tube: YouTubeViewModel): Where {
        val said = target.substringAfter(':').trim().replace(Regex("(?i)\\s+on\\s+(tv\\s*hub|live\\s*tv|plex)$"), "")
        if (!target.startsWith("play:")) { searchText = said; return Where.SEARCH }
        val q = said.replace(Regex("(?i)^(play|watch|put on|open)\\s+"), "").trim()
        when (q.lowercase()) {
            "home", "go home" -> return Where.HOME
            "guide", "tv guide", "the guide" -> return Where.GUIDE
        }
        Regex("(?i)^(?:youtube\\s+(.+)|(.+?)\\s+on\\s+youtube)$").find(q)?.let { m ->
            val term = m.groupValues[1].ifEmpty { m.groupValues[2] }
            val v = tube.quickSearch(term).firstOrNull()
            if (v == null) { searchText = term; return Where.SEARCH }
            tube.play(v); return Where.YOUTUBE
        }
        // Started by the voice request: the playlist is still loading.
        var waited = 0
        while (live.channels.isEmpty() && waited < 30) { delay(500); waited++ }
        if (q.isEmpty()) { (live.current ?: live.recentChannels.firstOrNull())?.let { live.play(it) }; return Where.LIVE }
        val chs = live.channels.distinctBy { it.key }
        // The name you see (your renames, event titles) counts as much as the playlist's name.
        val shown = chs.map { it.copy(name = live.nameOf(it)) }
        val ch = listOfNotNull(bestChannel(chs, q), bestChannel(shown, q)?.let { (c, sc) -> chs[shown.indexOfFirst { it === c }] to sc })
            .maxByOrNull { it.second }
        if (ch != null && ch.second == 3) { live.play(ch.first); return Where.LIVE }
        plex.voiceFind(q)?.let { plex.voicePlay(it); return Where.LIBRARY }
        val now = System.currentTimeMillis()
        live.findAirings(q).firstOrNull { it.second.start <= now }?.let { (c, _) -> live.play(c); return Where.LIVE }
        if (ch != null) { live.play(ch.first); return Where.LIVE }
        searchText = q
        return Where.SEARCH
    }
}
