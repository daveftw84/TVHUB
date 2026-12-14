package com.example.tvhub

import android.content.Context

/**
 * App-wide keys built into the APK, so posters, Pick 3 and rating badges work with no setup.
 * They are never in the repository: the release build writes them from the repository's Actions secrets
 * (TMDB_API_KEY, MDBLIST_API_KEY) into assets/tmdb_key.txt and assets/mdblist_key.txt.
 * A key typed in Settings always wins; personal MDBList lists need your own key.
 */
object BuiltInKeys {
    var tmdb = ""; private set
    var mdblist = ""; private set
    /** Free AI keys (Gemini, Groq, OpenRouter): text AI works with no setup; see FreeAi. */
    var gemini = ""; private set
    var groq = ""; private set
    var openrouter = ""; private set
    /** YouTube Data API v3 key (Actions secret YOUTUBE_API_KEY): reviews and behind-the-scenes clips on title pages. */
    var youtube = ""; private set
    /** TheSportsDB v2 (premium) key (Actions secret THESPORTSDB_API_KEY). v2 has no free key, so without one these extras stay off. */
    var sportsdb = ""; private set
    /** Fanart.tv personal/project key (Actions secret FANART_API_KEY): title logos and backgrounds. */
    var fanart = ""; private set
    private var loaded = false

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        fun asset(n: String) = runCatching { ctx.assets.open(n).bufferedReader().use { it.readText() }.trim() }.getOrDefault("")
        tmdb = asset("tmdb_key.txt")
        mdblist = asset("mdblist_key.txt")
        gemini = asset("gemini_key.txt")
        groq = asset("groq_key.txt")
        openrouter = asset("openrouter_key.txt")
        youtube = asset("youtube_key.txt")
        sportsdb = asset("sportsdb_key.txt")
        fanart = asset("fanart_key.txt")
    }
}
