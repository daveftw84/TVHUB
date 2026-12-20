package com.example.tvhub

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Plex as catch-up: guide programmes whose show or movie is in your Plex library get a "Plex" mark, and catch-up plays
 * your own copy first (no ads, full quality, and it doesn't use one of the provider's connections). Matching is by
 * title against the saved copy of your library, so the guide never asks the server while you scroll.
 */
object PlexGuide {
    /** Folded titles of every saved movie and show (only kids titles on a kids profile). */
    var titles by mutableStateOf<Set<String>>(emptySet())
        private set
    private var loadedAt = 0L

    /** The guide title folded the way library titles are ("Bluey (2018)" and "Bluey - Episode" → "bluey"). */
    private val bracketRx = Regex("\\(.*?\\)|\\[.*?\\]")
    private val theRx = Regex("^the\\s+")
    private val nonAlnumRx = Regex("[^a-z0-9]")
    fun key(t: String): String {
        val base = t.substringBefore(" - ").substringBefore(": S").replace(bracketRx, "")
        return base.lowercase().replace(theRx, "").replace(nonAlnumRx, "")
    }

    // Asked for every guide cell on every redraw: remembered per title until the library titles change.
    private val memo = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private var memoFor: Set<String>? = null
    fun has(p: Programme): Boolean {
        val t = titles
        if (t.isEmpty()) return false
        if (memoFor !== t) { memo.clear(); memoFor = t }
        return memo.getOrPut(p.title) { !GuideMeta.skip(p) && key(p.title).let { it.length >= 3 && it in t } }
    }

    /** Reads the titles from the saved library (at most every 10 minutes). */
    suspend fun refresh(ctx: Context) {
        if (System.currentTimeMillis() - loadedAt < 10 * 60_000L && titles.isNotEmpty()) return
        loadedAt = System.currentTimeMillis()
        titles = withContext(Dispatchers.IO) { runCatching { PlexIndex(ctx.applicationContext).use { it.titleKeys() } }.getOrDefault(emptySet()) }
    }
}
