package com.example.tvhub

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Everything you download or record goes into your Trakt collection, so it shows up wherever your
 * Trakt collection does (Trakt's site and apps, TV Hub's Trakt page, other Trakt apps).
 */
object TraktCollect {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** A movie, or an episode of [show] (season / episode). Quietly does nothing when not signed in to Trakt. */
    fun add(ctx: Context, id: TraktId, season: Int = 0, episode: Int = 0) {
        scope.launch {
            runCatching {
                val token = TraktAccount.token(ctx) ?: return@launch
                val key = TraktAccount.clientId(ctx)
                if (id.isShow && season > 0) TraktApi.addCollection(key, token, emptyList(), mapOf(id to setOf(season to episode)))
                else if (!id.isShow) TraktApi.addCollection(key, token, listOf(id), emptyMap())
            }
        }
    }

    /** A recording: found on Trakt by its guide title (an episode when the guide gives season / episode). */
    fun addRecording(ctx: Context, title: String, season: Int, episode: Int) {
        scope.launch {
            runCatching {
                val key = TraktAccount.clientId(ctx)
                TraktAccount.token(ctx) ?: return@launch
                val clean = title.substringBefore(" · ").replace(Regex("(?i)\\b(new|live|en vivo|\\(.*?\\))\\b"), "").trim()
                val hit = TraktApi.searchTitles(key, clean).firstOrNull { it.title.equals(clean, true) } ?: TraktApi.searchTitles(key, clean).firstOrNull() ?: return@launch
                if (hit.id.isShow && season == 0) return@launch   // a show without an episode number: nothing exact to collect
                add(ctx, hit.id, season, episode)
            }
        }
    }
}

/**
 * Favorite shows downloaded automatically: every episode on Plex now, and each new one as it arrives
 * (checked when TV Hub starts and every few hours while it runs). Episodes go into your Trakt collection.
 */
object AutoDownloads {
    private const val KEY = "auto_dl_shows"   // "ratingKey|title"

    fun shows(): List<Pair<String, String>> = Opt.set(KEY).map { it.substringBefore('|') to it.substringAfter('|') }.sortedBy { it.second }
    fun isOn(showRk: String?) = showRk != null && shows().any { it.first == showRk }
    fun add(showRk: String, title: String) = Opt.set(KEY, Opt.set(KEY).filterNot { it.startsWith("$showRk|") }.toSet() + "$showRk|$title")
    fun remove(showRk: String) = Opt.set(KEY, Opt.set(KEY).filterNot { it.startsWith("$showRk|") }.toSet())
}

/**
 * Series recordings: a show recorded every time it's in the guide, including episodes that haven't
 * aired yet (checked whenever the guide loads and every hour).
 */
object SeriesRecordings {
    private const val KEY = "rec_series"   // "title|channelKey or empty"

    fun rules(): List<Pair<String, String?>> = Opt.set(KEY).map { it.substringBefore('|') to it.substringAfter('|', "").ifEmpty { null } }
    fun add(title: String, channelKey: String?) = Opt.set(KEY, Opt.set(KEY).filterNot { it.substringBefore('|').equals(title, true) }.toSet() + "$title|${channelKey.orEmpty()}")
    fun remove(title: String) = Opt.set(KEY, Opt.set(KEY).filterNot { it.substringBefore('|').equals(title, true) }.toSet())

    /** Schedules every upcoming airing of every rule that isn't scheduled yet. Returns how many were added. */
    fun apply(ctx: Context, live: LiveViewModel): Int {
        var n = 0
        for ((title, ch) in rules()) {
            val airings = live.findAirings(title, 40).filter { ch == null || it.first.key == ch }
            // The same episode on several channels (or repeated): record it once, the first time.
            for ((c, p) in airings.distinctBy { (_, p) -> if (p.season > 0) "${p.season}x${p.episode}" else p.subTitle.ifEmpty { p.start.toString() } }) {
                if (ScheduledRecordings.isScheduled(p.start, p.title)) continue
                ScheduledRecordings.schedule(ctx, c.url, p.title, p.start, p.end, p.season, p.episode)
                n++
            }
        }
        return n
    }
}

/**
 * Titles watched often go into the Trakt collection by themselves (Settings > Trakt: "Add what I watch often"):
 * a movie watched twice, a show after three episodes (then each episode watched). Something the user took out of
 * the collection is never added again.
 */
object AutoCollect {
    const val KEY = "trakt_auto_collect"
    private const val COUNTS = "auto_collect_counts"
    private const val ADDED = "auto_collect_added"
    private const val NEVER = "auto_collect_never"
    private const val SNAP = "auto_collect_snapshot"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var keys: Set<String>? = null
    private var keysAt = 0L

    private fun set(k: String): MutableSet<String> = runCatching { org.json.JSONArray(Opt.str(k, "[]")).let { a -> (0 until a.length()).map { a.getString(it) } } }
        .getOrDefault(emptyList()).toMutableSet()
    private fun save(k: String, s: Set<String>) = Opt.set(k, org.json.JSONArray(s.toList().takeLast(3000)).toString())

    /** The collection's IMDb ids (cached 30 min); also notices titles the user removed since last time. */
    private fun collection(ctx: Context): Set<String>? {
        if (keys != null && System.currentTimeMillis() - keysAt < 30 * 60_000L) return keys
        val token = TraktAccount.token(ctx) ?: return null
        val now = runCatching { TraktApi.collectionKeys(TraktAccount.clientId(ctx), token) }.getOrNull() ?: return null
        val before = set(SNAP)
        val removed = (before - now) + (set(ADDED) - now)
        if (removed.isNotEmpty()) save(NEVER, set(NEVER) + removed)
        save(SNAP, now)
        keys = now; keysAt = System.currentTimeMillis()
        return now
    }

    /** The collection's IMDb ids, for "collection first" ordering (blocking, cached). */
    fun collected(ctx: Context): Set<String> = runCatching { collection(ctx) }.getOrNull().orEmpty()

    /** A Plex movie or episode was watched to the end. [imdb] is the movie's or the show's. */
    fun finished(ctx: Context, item: PlexItem, imdb: String?, tmdb: String?) {
        if (imdb == null || !Opt.bool(KEY, true) || Profiles.kids) return
        scope.launch {
            runCatching {
                val counts = runCatching { org.json.JSONObject(Opt.str(COUNTS, "{}")) }.getOrDefault(org.json.JSONObject())
                val n = counts.optInt(imdb) + 1
                counts.put(imdb, n); Opt.set(COUNTS, counts.toString())
                val show = item.type == "episode"
                if (n < (if (show) 3 else 2)) return@launch
                if (imdb in set(NEVER)) return@launch
                val have = collection(ctx) ?: return@launch
                if (imdb in set(NEVER)) return@launch      // removed by the user since we added it
                if (!show && imdb in have) return@launch
                val id = TraktId(item.displayTitle, imdb, tmdb, null, show)
                TraktCollect.add(ctx, id, item.season, item.index)
                save(ADDED, set(ADDED) + imdb)
                keys = have + imdb
            }
        }
    }
}
