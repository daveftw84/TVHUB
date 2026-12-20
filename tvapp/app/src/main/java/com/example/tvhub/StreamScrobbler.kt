package com.example.tvhub

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import org.json.JSONObject

/**
 * Trakt for Netflix, Hulu, Prime Video, Disney+ and the other streaming apps: while one of them plays,
 * TV Hub reads what's playing (the same info Android shows in its media controls) and tells Trakt, so it
 * shows in your history, Continue Watching and Up Next. Needs Trakt sign-in and notification access.
 */
object StreamScrobbler {
    const val KEY = "scrobble_apps"
    private data class Session(val key: String, val media: JSONObject, val pkg: String, var progress: Double = 0.0)
    private var current: Session? = null
    private val cache = HashMap<String, JSONObject?>()

    fun enabled(ctx: Context) = ctx.getSharedPreferences("tvhub", Context.MODE_PRIVATE).getBoolean(KEY, true)

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    private val se = Regex("(?i)\\bS(?:eason)?\\s*(\\d{1,2})\\s*[:.,\\- ]?\\s*E(?:p(?:isode)?)?\\s*(\\d{1,3})\\b")

    /** Looks at what's playing in the streaming apps and updates Trakt. Call every half a minute or so (off the main thread). */
    fun check(ctx: Context) {
        if (!enabled(ctx)) return
        TraktAccount.load(ctx)
        if (!TraktAccount.signedIn || !TraktAccount.scrobbleOn) return
        val packages = StreamingApps.all.flatMap { it.packages }.toSet()
        val sessions = try {
            (ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager).getActiveSessions(ComponentName(ctx, MediaListener::class.java))
        } catch (_: SecurityException) { return }
        val c: MediaController? = sessions.firstOrNull { it.packageName in packages && it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: sessions.firstOrNull { it.packageName == current?.pkg }
        val playing = c?.playbackState?.state == PlaybackState.STATE_PLAYING
        val m = c?.metadata
        val match = m?.let { identify(ctx, it) }
        val cur = current
        val progress = c?.let { progressOf(it) } ?: 0.0
        if (cur != null && (match == null || match.first != cur.key)) {
            // The app closed or lost its info: stop at the last place we saw, not at 100% (which Trakt counts as watched).
            TraktAccount.scrobble(ctx, cur.key, "stopped", if (match == null) cur.progress else progress, cur.media)
            current = null
        }
        if (match != null && c != null) {
            val s = current ?: Session(match.first, match.second, c.packageName).also { current = it }
            s.progress = progress
            TraktAccount.scrobble(ctx, s.key, if (playing) "playing" else "paused", progress, s.media)
        }
    }

    private fun progressOf(c: MediaController): Double {
        val dur = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val st = c.playbackState ?: return 0.0
        if (dur <= 0) return 0.0
        val pos = st.position + if (st.state == PlaybackState.STATE_PLAYING) ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong() else 0
        return (pos * 100.0 / dur).coerceIn(0.0, 100.0)
    }

    /** Works out the show and episode (or movie) from the app's media info and finds it on Trakt. */
    private fun identify(ctx: Context, m: MediaMetadata): Pair<String, JSONObject>? {
        val texts = listOfNotNull(m.getString(MediaMetadata.METADATA_KEY_TITLE), m.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE),
            m.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE), m.getString(MediaMetadata.METADATA_KEY_ARTIST),
            m.getString(MediaMetadata.METADATA_KEY_ALBUM)).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (texts.isEmpty()) return null
        val epText = texts.firstOrNull { se.containsMatchIn(it) }
        val ep = epText?.let { se.find(it) }
        val show = when {
            ep == null -> null
            // "Stranger Things: S4:E1 Chapter One" -> the part before the episode code
            epText.substring(0, ep.range.first).trim().trimEnd(':', '-', '·').isNotEmpty() -> epText.substring(0, ep.range.first).trim().trimEnd(':', '-', '·').trim()
            else -> texts.firstOrNull { it != epText && !se.containsMatchIn(it) }
        }
        val id = TraktAccount.clientId(ctx).ifEmpty { return null }
        val duration = m.getLong(MediaMetadata.METADATA_KEY_DURATION)
        return if (ep != null && show != null) {
            val season = ep.groupValues[1].toInt(); val number = ep.groupValues[2].toInt()
            val k = "show:${norm(show)}"
            val hit = synchronized(cache) { if (cache.containsKey(k)) cache[k] else null } ?: runCatching {
                TraktApi.search(id, "show", show).firstOrNull { norm(it.title) == norm(show) }?.let { JSONObject().put("trakt", it.traktId) }
            }.getOrNull().also { synchronized(cache) { cache[k] = it } } ?: return null
            "app:${hit.optInt("trakt")}:$season:$number" to JSONObject().put("show", JSONObject().put("ids", JSONObject(hit.toString())))
                .put("episode", JSONObject().put("season", season).put("number", number))
        } else if (duration >= 60 * 60_000L) {
            val title = texts.first()
            val k = "movie:${norm(title)}"
            val hit = synchronized(cache) { if (cache.containsKey(k)) cache[k] else null } ?: runCatching {
                TraktApi.search(id, "movie", title).filter { norm(it.title) == norm(title) }.singleOrNull()?.let { JSONObject().put("trakt", it.traktId) }
            }.getOrNull().also { synchronized(cache) { cache[k] = it } } ?: return null
            "app:movie:${hit.optInt("trakt")}" to JSONObject().put("movie", JSONObject().put("ids", JSONObject(hit.toString())))
        } else null
    }
}
