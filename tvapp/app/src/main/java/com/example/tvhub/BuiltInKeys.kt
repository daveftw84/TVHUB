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
    private var loaded = false

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        fun asset(n: String) = runCatching { ctx.assets.open(n).bufferedReader().use { it.readText() }.trim() }.getOrDefault("")
        tmdb = asset("tmdb_key.txt")
        mdblist = asset("mdblist_key.txt")
    }
}
