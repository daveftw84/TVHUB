package com.example.tvhub

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.text.Normalizer

/**
 * The list of every title in the user's Plex libraries, saved on the device (app-private) so search, matching and
 * "is it on Plex?" answer at once. Read in full the first time you sign in (or from your TV Hub server's catalog,
 * with IMDb / TVDB / Trakt IDs added there); after that only what changed is fetched (Plex's updatedAt and
 * lastViewedAt), and Plex's live notifications keep it current while the app is open. It only speeds things up:
 * the server is still asked when a title isn't in it. Only light fields (title, year, poster, IDs, ...); the full
 * item is fetched from the server when a result is opened. Signing out of Plex deletes it.
 */
class PlexIndex(context: Context) : SQLiteOpenHelper(context, "plex_library.db", null, 6) {
    init {
        runCatching { context.deleteDatabase("plex_index.db") }   // an older copy's name
    }


    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE items(" +
                "lib TEXT NOT NULL, rk TEXT NOT NULL, title TEXT NOT NULL, low TEXT NOT NULL, " +
                "type TEXT NOT NULL, year INTEGER, thumb TEXT, rating REAL, " +
                "leaf INTEGER, viewed INTEGER, views INTEGER, stamp INTEGER, imdb TEXT, guid TEXT, tmdb TEXT, tvdb TEXT, " +
                "PRIMARY KEY(lib, rk))"
        )
        db.execSQL("CREATE TABLE meta(k TEXT PRIMARY KEY, v TEXT)")
        // Episodes of shows, so new episodes / Continue Watching link to the exact episode without asking the server.
        db.execSQL("CREATE TABLE episodes(show TEXT NOT NULL, season INTEGER, ep INTEGER, rk TEXT NOT NULL, title TEXT, thumb TEXT, " +
            "views INTEGER, offset INTEGER, duration INTEGER, stamp INTEGER, PRIMARY KEY(show, season, ep))")
        db.execSQL("CREATE INDEX items_imdb ON items(imdb)")
        db.execSQL("CREATE INDEX items_guid ON items(guid)")
        db.execSQL("CREATE INDEX items_tmdb ON items(tmdb)")
        db.execSQL("CREATE INDEX items_tvdb ON items(tvdb)")
    }

    // Older copies lack newer columns: start over (the list is saved again in the background).
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS items")
        db.execSQL("DROP TABLE IF EXISTS meta")
        db.execSQL("DROP TABLE IF EXISTS episodes")
        onCreate(db)
    }

    // --- small key/value store (which server, when each library was last saved) ---

    fun getMeta(key: String): String? =
        readableDatabase.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(key)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun setMeta(key: String, value: String) {
        writableDatabase.execSQL("INSERT OR REPLACE INTO meta(k, v) VALUES(?, ?)", arrayOf(key, value))
    }

    /** Every movie or show in the saved list (for syncing with Trakt). */
    fun allOfType(type: String): List<PlexItem> =
        readableDatabase.rawQuery("SELECT $COLUMNS FROM items WHERE type = ?", arrayOf(type)).use { read(it) }

    /** A random handful (for Claude's picks), without loading a big library whole. */
    fun sample(watched: Boolean, n: Int): List<PlexItem> =
        readableDatabase.rawQuery("SELECT $COLUMNS FROM items WHERE type IN ('movie', 'show') AND " +
            (if (watched) "(views > 0 OR viewed > 0)" else "views = 0 AND viewed = 0") + " ORDER BY RANDOM() LIMIT ?", arrayOf(n.toString())).use { read(it) }

    /** Everything watched on Plex, most-watched first (shows by episodes seen), for what AI picks learns from. */
    fun mostWatched(n: Int): List<PlexItem> =
        readableDatabase.rawQuery("SELECT $COLUMNS FROM items WHERE type IN ('movie', 'show') AND (views > 0 OR viewed > 0) " +
            "ORDER BY MAX(views, viewed) DESC LIMIT ?", arrayOf(n.toString())).use { read(it) }

    /** How many titles are watched on Plex. */
    fun watchedCount(): Int =
        readableDatabase.rawQuery("SELECT COUNT(*) FROM items WHERE type IN ('movie', 'show') AND (views > 0 OR viewed > 0)", null)
            .use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /** Plex number → (TMDB, IMDb) for every title that has one, kept in memory (artwork lookups); refreshed every 10 minutes. */
    @Volatile private var idMap: Map<String, Pair<String?, String?>> = emptyMap()
    @Volatile private var idMapAt = 0L
    @Volatile private var idMapLoading = false

    /** The TMDB and IMDb numbers the library copy has for [ratingKey]. Never blocks: loads in the background the first time. */
    fun ids(ratingKey: String?): Pair<String?, String?>? {
        if (ratingKey == null) return null
        if (System.currentTimeMillis() - idMapAt > 600_000L && !idMapLoading) {
            idMapLoading = true
            Thread {
                runCatching {
                    val m = HashMap<String, Pair<String?, String?>>()
                    readableDatabase.rawQuery("SELECT rk, tmdb, imdb FROM items WHERE tmdb IS NOT NULL OR imdb IS NOT NULL", null).use { c ->
                        while (c.moveToNext()) m[c.getString(0)] = c.getString(1) to c.getString(2)
                    }
                    idMap = m
                }
                idMapAt = System.currentTimeMillis(); idMapLoading = false
            }.start()
        }
        return idMap[ratingKey]
    }

    /** Just these titles, by Plex number. */
    fun byKeys(keys: Collection<String>): List<PlexItem> =
        keys.distinct().chunked(500).flatMap { part ->
            readableDatabase.rawQuery("SELECT $COLUMNS FROM items WHERE rk IN (${part.joinToString(",") { "?" }})", part.toTypedArray()).use { read(it) }
        }.distinctBy { it.ratingKey }

    fun count(lib: String? = null): Int {
        val sql = if (lib == null) "SELECT COUNT(*) FROM items" else "SELECT COUNT(*) FROM items WHERE lib = ?"
        return readableDatabase.rawQuery(sql, if (lib == null) null else arrayOf(lib)).use {
            if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    fun clear() {
        val db = writableDatabase
        db.execSQL("DELETE FROM items")
        db.execSQL("DELETE FROM meta")
        db.execSQL("DELETE FROM episodes")
    }

    /** A title removed from Plex (live notification). */
    fun remove(ratingKey: String) {
        writableDatabase.execSQL("DELETE FROM items WHERE rk = ?", arrayOf(ratingKey))
        writableDatabase.execSQL("DELETE FROM episodes WHERE rk = ? OR show = ?", arrayOf(ratingKey, ratingKey))
    }

    // --- saving ---

    /** Saves a show's episodes (light copies: enough to link and resume; the full item is fetched to play). */
    fun saveEpisodes(show: String, items: List<PlexItem>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("episodes", "show = ?", arrayOf(show))
            val st = db.compileStatement("INSERT OR REPLACE INTO episodes(show, season, ep, rk, title, thumb, views, offset, duration, stamp) VALUES(?,?,?,?,?,?,?,?,?,?)")
            val now = System.currentTimeMillis()
            for (e in items) {
                val rk = e.ratingKey ?: continue
                st.clearBindings()
                st.bindString(1, show); st.bindLong(2, e.season.toLong()); st.bindLong(3, e.index.toLong()); st.bindString(4, rk)
                st.bindString(5, e.title); (e.thumb)?.let { st.bindString(6, it) } ?: st.bindNull(6)
                st.bindLong(7, e.viewCount.toLong()); st.bindLong(8, e.viewOffset); st.bindLong(9, e.duration); st.bindLong(10, now)
                st.executeInsert()
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** A show's saved episodes if saved within [maxAgeMs], else null. */
    fun episodes(show: String, maxAgeMs: Long): List<PlexItem>? {
        val since = System.currentTimeMillis() - maxAgeMs
        return readableDatabase.rawQuery("SELECT rk, season, ep, title, thumb, views, offset, duration FROM episodes WHERE show = ? AND stamp >= ?",
            arrayOf(show, since.toString())).use { c ->
            val out = ArrayList<PlexItem>()
            while (c.moveToNext()) out += PlexItem(title = c.getString(3) ?: "", type = "episode", ratingKey = c.getString(0), season = c.getInt(1), index = c.getInt(2),
                thumb = if (c.isNull(4)) null else c.getString(4), viewCount = c.getInt(5), viewOffset = c.getLong(6), duration = c.getLong(7), light = true)
            out.takeIf { it.isNotEmpty() }
        }
    }

    fun upsert(lib: String, items: List<PlexItem>, stamp: Long) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val st = db.compileStatement(
                "INSERT OR REPLACE INTO items(lib, rk, title, low, type, year, thumb, rating, leaf, viewed, views, stamp, imdb, guid, tmdb, tvdb) " +
                    "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"
            )
            for (item in items) {
                val rk = item.ratingKey ?: continue
                st.clearBindings()
                st.bindString(1, lib)
                st.bindString(2, rk)
                st.bindString(3, item.title)
                st.bindString(4, fold(item.title))
                st.bindString(5, item.type)
                st.bindLong(6, item.year.toLong())
                val poster = item.posterThumb ?: item.thumb
                if (poster != null) st.bindString(7, poster) else st.bindNull(7)
                st.bindDouble(8, item.rating)
                st.bindLong(9, item.leafCount.toLong())
                st.bindLong(10, item.viewedLeafCount.toLong())
                st.bindLong(11, item.viewCount.toLong())
                st.bindLong(12, stamp)
                val imdb = item.imdb
                if (imdb != null) st.bindString(13, imdb.lowercase()) else st.bindNull(13)
                val guid = item.guid
                if (guid != null) st.bindString(14, guid) else st.bindNull(14)
                val tmdb = item.tmdb
                if (tmdb != null) st.bindString(15, tmdb) else st.bindNull(15)
                val tvdb = item.tvdb
                if (tvdb != null) st.bindString(16, tvdb) else st.bindNull(16)
                st.executeInsert()
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Watched state for this person: everything not in [unwatched] is watched; shows in it keep their watched-episode count. */
    fun markWatched(lib: String, unwatched: Map<String, PlexItem>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL("UPDATE items SET viewed = leaf, views = 1 WHERE lib = ?", arrayOf(lib))
            val st = db.compileStatement("UPDATE items SET viewed = ?, views = ? WHERE lib = ? AND rk = ?")
            for ((rk, it) in unwatched) {
                st.clearBindings(); st.bindLong(1, it.viewedLeafCount.toLong()); st.bindLong(2, it.viewCount.toLong()); st.bindString(3, lib); st.bindString(4, rk)
                st.executeUpdateDelete()
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    /** After a full pass over a library: forget titles that were not seen again (removed from Plex). */
    fun deleteOlder(lib: String, stamp: Long) {
        writableDatabase.execSQL("DELETE FROM items WHERE lib = ? AND stamp < ?", arrayOf<Any>(lib, stamp))
    }

    /** Folded titles of every saved movie and show, for the guide's "on your Plex" mark (kids profiles: kids titles only). */
    fun titleKeys(): Set<String> = readableDatabase.rawQuery("SELECT title, rk FROM items WHERE type IN ('movie', 'show')", null).use { c ->
        val out = HashSet<String>()
        val kids = if (Profiles.kids) kidsKeys ?: emptySet() else null
        while (c.moveToNext()) if (kids == null || c.getString(1) in kids) out += PlexGuide.key(c.getString(0))
        out
    }

    // --- searching ---

    /** Every word typed must appear somewhere in the title; titles that start with the text come first. */
    /** Titles of [type] whose name has any of [words] (e.g. Christmas, Santa): for seasonal rows from your own library. */
    fun titleHasAny(words: List<String>, type: String, limit: Int = 60): List<PlexItem> {
        if (words.isEmpty()) return emptyList()
        val where = words.joinToString(" OR ") { "low LIKE ? ESCAPE '\\'" }
        val sql = "SELECT $COLUMNS FROM items WHERE type = ? AND ($where) ORDER BY year DESC LIMIT ${limit * 4}"
        val args = listOf(type) + words.map { "%${escape(fold(it))}%" }
        // Whole words only ("elf" is the movie, not "Shelf" or "Himself").
        val rx = Regex("\\b(" + words.joinToString("|") { Regex.escape(fold(it)) } + ")\\b")
        return readableDatabase.rawQuery(sql, args.toTypedArray()).use { read(it) }
            .filter { rx.containsMatchIn(fold(it.title)) }.distinctBy { it.title.lowercase() + it.year }.take(limit)
    }

    fun search(query: String, limit: Int = 120): List<PlexItem> {
        imdbIdIn(query)?.let { return byIds(listOf(it), emptyList()) }
        val tokens = fold(query).split(spaceRx).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        val where = tokens.joinToString(" AND ") { "low LIKE ? ESCAPE '\\'" }
        val args = tokens.map { "%${escape(it)}%" } + "${escape(tokens.joinToString(" "))}%"
        val sql = "SELECT $COLUMNS FROM items " +
            "WHERE $where ORDER BY CASE WHEN low LIKE ? ESCAPE '\\' THEN 0 ELSE 1 END, low LIMIT $limit"
        return readableDatabase.rawQuery(sql, args.toTypedArray()).use { read(it) }
    }

    /**
     * Titles in the saved copy that have one of these IMDb numbers or Plex IDs. Used to turn
     * the answers of Plex's online catalog (Discover) into items that exist in this library.
     */
    fun byIds(imdbIds: List<String>, plexGuids: List<String>): List<PlexItem> {
        val args = ArrayList<String>()
        val parts = ArrayList<String>()
        // Chunked so the number of "?" stays small.
        for (chunk in imdbIds.distinct().chunked(200)) {
            parts += "imdb IN (${chunk.joinToString(",") { "?" }})"
            args += chunk.map { it.lowercase() }
        }
        for (chunk in plexGuids.distinct().chunked(200)) {
            parts += "guid IN (${chunk.joinToString(",") { "?" }})"
            args += chunk
        }
        if (parts.isEmpty()) return emptyList()
        val sql = "SELECT $COLUMNS FROM items WHERE ${parts.joinToString(" OR ")} ORDER BY low LIMIT 200"
        return readableDatabase.rawQuery(sql, args.toTypedArray()).use { read(it) }
    }

    /**
     * Matches titles from an outside list (such as Trakt) to this library, keeping the list's order.
     * A title matches by IMDb number, or by TMDB number (movie with movie, show with show), or, for
     * shows, by TVDB number.
     */
    fun matchExternal(ids: List<TraktId>): List<PlexItem> =
        matchEach(ids).filterNotNull().distinctBy { it.ratingKey }

    /** Like [matchExternal], but one answer per input (null when that title isn't in the library). */
    /** Which library a saved title belongs to. */
    fun libOf(ratingKey: String): String? =
        readableDatabase.rawQuery("SELECT lib FROM items WHERE rk = ? LIMIT 1", arrayOf(ratingKey)).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    /**
     * Like [matchEach], but looks in [onlyLibs] (when given) and never in [skipLibs]. [prefer] libraries are
     * tried first, then the rest, so a title in both a normal and a 4K library opens the normal copy.
     */
    fun matchIn(ids: List<TraktId>, onlyLibs: Collection<String>? = null, skipLibs: Collection<String> = emptyList(),
                avoidLibs: Collection<String> = emptyList()): List<PlexItem?> {
        val allowed = { lib: String -> (onlyLibs == null || lib in onlyLibs) && lib !in skipLibs }
        val first = matchEach(ids) { allowed(it) && it !in avoidLibs }
        if (avoidLibs.isEmpty() || first.all { it != null }) return first
        val second = matchEach(ids) { allowed(it) }
        return first.mapIndexed { i, m -> m ?: second[i] }
    }

    fun matchEach(ids: List<TraktId>, libOk: ((String) -> Boolean)? = null): List<PlexItem?> {
        // Looked up 150 titles per query (so the number of "?" stays small), never cut off: a long list's
        // titles past the first 200 used to come back as "not on Plex" even when they were.
        val byImdb = HashMap<String, PlexItem>(); val byTmdb = HashMap<String, PlexItem>(); val byTvdb = HashMap<String, PlexItem>()
        for (part in ids.chunked(150)) {
            val conds = ArrayList<String>()
            val args = ArrayList<String>()
            for (id in part) {
                if (id.imdb != null) { conds += "imdb = ?"; args += id.imdb.lowercase() }
                if (id.tmdb != null) { conds += "(tmdb = ? AND type = ?)"; args += id.tmdb; args += if (id.isShow) "show" else "movie" }
                if (id.tvdb != null && id.isShow) { conds += "(tvdb = ? AND type = 'show')"; args += id.tvdb }
            }
            if (conds.isEmpty()) continue
            readableDatabase.rawQuery("SELECT $COLUMNS, lib FROM items WHERE ${conds.joinToString(" OR ")}", args.toTypedArray()).use { c ->
                while (c.moveToNext()) {
                    val lib = c.getString(13)
                    if (libOk != null && !libOk(lib)) continue
                    val it = readRow(c).takeIf { x -> kidsAllow(x) }?.copy(sectionId = lib) ?: continue
                    it.imdb?.let { k -> byImdb.putIfAbsent(k.lowercase(), it) }
                    it.tmdb?.let { k -> byTmdb.putIfAbsent(it.type + ":" + k, it) }
                    if (it.type == "show") it.tvdb?.let { k -> byTvdb.putIfAbsent(k, it) }
                }
            }
        }
        return ids.map { id ->
            val kind = if (id.isShow) "show" else "movie"
            id.imdb?.let { byImdb[it.lowercase()] } ?: id.tmdb?.let { byTmdb["$kind:$it"] } ?: id.tvdb?.takeIf { id.isShow }?.let { byTvdb[it] }
        }
    }

    private fun read(c: Cursor): List<PlexItem> {
        val out = ArrayList<PlexItem>()
        while (c.moveToNext()) readRow(c).takeIf { kidsAllow(it) }?.let { out += it }
        return out
    }

    /** Kid mode: only titles rated for the kids' age (the list is filled when a Kids profile starts). */
    private fun kidsAllow(i: PlexItem): Boolean = !Profiles.kids || i.ratingKey in (kidsKeys ?: emptySet())

    private fun readRow(c: Cursor): PlexItem {
            val thumb = if (c.isNull(4)) null else c.getString(4)
            return PlexItem(
                title = c.getString(1),
                type = c.getString(2),
                ratingKey = c.getString(0),
                year = c.getInt(3),
                thumb = thumb,
                posterThumb = thumb,
                rating = c.getDouble(5),
                leafCount = c.getInt(6),
                viewedLeafCount = c.getInt(7),
                viewCount = c.getInt(8),
                imdb = if (c.isNull(9)) null else c.getString(9),
                guid = if (c.isNull(10)) null else c.getString(10),
                tmdb = if (c.isNull(11)) null else c.getString(11),
                tvdb = if (c.isNull(12)) null else c.getString(12),
                light = true,
            )
    }

    private fun escape(s: String) = s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private val marksRx = Regex("\\p{Mn}+")
    private val spaceRx = Regex("\\s+")
    private fun fold(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(marksRx, "").lowercase()

    companion object {
        /** Kid mode: rating keys of titles rated for the kids' age. */
        @Volatile var kidsKeys: Set<String>? = null
        private const val COLUMNS = "rk, title, type, year, thumb, rating, leaf, viewed, views, imdb, guid, tmdb, tvdb"
        private val IMDB = Regex("(?i)\\btt\\d{6,10}\\b")

        /** The IMDb number in what the user typed ("tt0118375", or a pasted imdb.com link), else null. */
        fun imdbIdIn(query: String): String? = IMDB.find(query)?.value?.lowercase()
    }
}
