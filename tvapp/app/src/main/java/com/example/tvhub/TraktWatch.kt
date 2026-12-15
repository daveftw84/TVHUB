package com.example.tvhub

import android.content.Context
import org.json.JSONObject

/** What a video is, for Trakt: a movie, or an episode of a show (season and episode numbers). */
data class TraktMedia(
    val show: Boolean, val title: String, val year: Int, val tmdb: String?,
    val imdb: String? = null, val season: Int = 0, val episode: Int = 0,
) {
    fun toJson(): String = JSONObject().put("show", show).put("title", title).put("year", year).put("tmdb", tmdb).put("imdb", imdb)
        .put("season", season).put("episode", episode).toString()

    companion object {
        fun fromJson(s: String?): TraktMedia? = s?.let { runCatching { JSONObject(it) }.getOrNull() }?.let { o ->
            TraktMedia(o.optBoolean("show"), o.optString("title"), o.optInt("year"), o.optString("tmdb").ifEmpty { null },
                o.optString("imdb").ifEmpty { null }, o.optInt("season"), o.optInt("episode"))
        }
    }
}

/**
 * Trakt for videos that aren't Plex (your provider's movies and series): scrobbles start, pause and stop so they show in
 * your history and Continue Watching, and resumes where Trakt says you stopped, whichever app or source that was in.
 */
object TraktWatch {
    private fun norm(s: String) = s.lowercase().replace("&", "and").filter { it.isLetterOrDigit() }

    /** Trakt's scrobble body: by TMDB or IMDb number, else found on Trakt by exact title and year. Blocking. */
    fun body(ctx: Context, m: TraktMedia): JSONObject? {
        val ids = JSONObject()
        m.tmdb?.toIntOrNull()?.let { ids.put("tmdb", it) }
        m.imdb?.takeIf { it.startsWith("tt") }?.let { ids.put("imdb", it) }
        if (ids.length() == 0) {
            val client = TraktAccount.clientId(ctx).ifEmpty { return null }
            val hit = runCatching { TraktApi.search(client, if (m.show) "show" else "movie", m.title) }.getOrDefault(emptyList())
                .firstOrNull { norm(it.title) == norm(m.title) && (m.year == 0 || it.year == 0 || kotlin.math.abs(it.year - m.year) <= 1) }
                ?: return null
            ids.put("trakt", hit.traktId)
        }
        return if (m.show) {
            if (m.season <= 0 || m.episode <= 0) return null
            JSONObject().put("show", JSONObject().put("title", m.title).put("ids", ids))
                .put("episode", JSONObject().put("season", m.season).put("number", m.episode))
        } else JSONObject().put("movie", JSONObject().put("title", m.title).put("year", m.year).put("ids", ids))
    }

    /** Where you stopped this on Trakt (percent), from any device or source. Blocking. */
    fun resumePercent(ctx: Context, m: TraktMedia, body: JSONObject): Double? {
        val client = TraktAccount.clientId(ctx).ifEmpty { return null }
        val token = TraktAccount.token(ctx) ?: return null
        val ids = (body.optJSONObject("movie") ?: body.optJSONObject("show"))?.optJSONObject("ids") ?: return null
        val tmdb = ids.optString("tmdb").ifEmpty { null }
        val imdb = ids.optString("imdb").ifEmpty { null }
        return runCatching { TraktApi.playback(client, token) }.getOrDefault(emptyList()).firstOrNull { p ->
            p.id.isShow == m.show && ((tmdb != null && p.id.tmdb == tmdb) || (imdb != null && p.id.imdb == imdb) || norm(p.id.title) == norm(m.title)) &&
                (!m.show || (p.season == m.season && p.episode == m.episode))
        }?.progress?.takeIf { it in 1.0..95.0 }
    }

    /** start, pause or stop at [percent]. Blocking; failures are ignored. */
    fun scrobble(ctx: Context, body: JSONObject, action: String, percent: Double) {
        if (Profiles.kids) return
        val client = TraktAccount.clientId(ctx).ifEmpty { return }
        val token = TraktAccount.token(ctx) ?: return
        runCatching { TraktApi.scrobble(client, token, action, body, percent) }
    }
}
