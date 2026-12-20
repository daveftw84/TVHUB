package com.example.tvhub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Artwork and ratings for guide programmes, looked up when you stop on one (Guide info panel, channel banner):
 * the guide title is cleaned ("NEW: The Bear - S02E07: Forks (HD)" → "The Bear"), found on TMDB with your key
 * (posters, textless backdrops, title logos, age rating) or on Cinemeta without one, and the IMDb rating comes from
 * Cinemeta. Each answer is saved on the device: found titles for a week, misses for a day. Sports and news are skipped.
 */
object GuideMeta {
    data class Info(
        val imdb: String?, val show: Boolean, val name: String, val year: Int,
        val poster: String?, val backdrop: String?, val logo: String?,
        val rating: Double?, val certification: String?, val genres: List<String>, val overview: String,
        val tmdb: String? = null,
    )
    /** One episode's name and story, for guides that only give the show's title (and maybe its numbers). */
    data class Episode(val title: String, val overview: String)

    private const val DAY = 86_400_000L
    private const val IMG = "https://image.tmdb.org/t/p/"
    private val mem = HashMap<String, Info?>()

    // ---------------------------------------------------------------- Title cleanup

    private val prefix = Regex("(?i)^(new|live|premiere|encore|repeat|season premiere|series premiere|season finale|series finale|movie|film)\\s*[:\\-]\\s*")
    private val yearRx = Regex("\\((\\d{4})\\)")
    private val episodeCode = Regex("(?i)[\\s\\-:]*\\(?\\bS\\d{1,2}\\s*E\\d{1,3}\\b\\)?.*")
    private val dashSubtitle = Regex("\\s+-\\s+.+$")
    private val tags = Regex("(?i)\\s*[\\[(](HD|FHD|UHD|4K|CC|LIVE|NEW|SUB|SUBTITLED|DUB|DUBBED|R|PG|PG-13|TV-MA|TV-14|TV-PG|TV-G|TV-Y7?|\\d{4})[\\])]")

    /** The searchable title and a year when the guide title carries one ("Dune (2021)"). */
    fun clean(raw: String): Pair<String, Int> {
        var t = raw.trim()
        repeat(2) { t = t.replace(prefix, "") }
        val year = yearRx.find(t)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        t = t.replace(episodeCode, "").replace(dashSubtitle, "").replace(tags, "").replace(Regex("\\s{2,}"), " ").trim()
        return t to year
    }

    private val newsLike = Regex("(?i)\\b(news|noticias|noticiero|weather|paid programming|infomercial|sign off|to be announced|tba)\\b|\\bvs\\.?\\b|\\s@\\s")

    /** Live sports and news have no movie database entry: not looked up. */
    fun skip(p: Programme): Boolean = Sports.isSportsProgramme(p) || newsLike.containsMatchIn(p.title) ||
        p.categories.any { it.contains("news", true) || it.contains("sport", true) }

    private fun norm(s: String) = s.lowercase().replace("&", "and").replace(Regex("^the\\s+"), "").filter { it.isLetterOrDigit() }

    // ---------------------------------------------------------------- Lookup

    /** Cached details for this programme, or null when nothing matches (blocking calls run on IO). */
    private data class Query(val title: String, val year: Int, val hint: Boolean?, val key: String)

    private fun query(p: Programme): Query? {
        if (skip(p)) return null
        val (title, y) = clean(p.title)
        if (title.length < 2) return null
        val year = if (y > 0) y else p.year
        // A hint from the guide: numbered episodes are shows; "Movie" categories are films.
        val hint: Boolean? = when {
            p.season > 0 || p.episode > 0 || p.subTitle.isNotBlank() -> true
            p.categories.any { it.contains("movie", true) || it.contains("film", true) } -> false
            else -> null
        }
        return Query(title, year, hint, "gmeta:" + norm(title) + "|" + year + "|" + (hint?.toString() ?: "") + "|" + (if (Tmdb.configured) "t" + Tmdb.lang() else "c"))
    }

    /** The IMDb rating already saved for this programme, without asking anyone (blocking: reads the device's cache). */
    fun cachedRating(p: Programme): Double? {
        val q = query(p) ?: return null
        synchronized(mem) { if (q.key in mem) return mem[q.key]?.rating }
        val v = MetaDb.peek(q.key)?.first ?: return null
        return if (v == "{}") null else runCatching { fromJson(JSONObject(v)) }.getOrNull()?.also { synchronized(mem) { mem[q.key] = it } }?.rating
    }

    /** Everything already saved for this programme, without asking anyone (blocking: reads the device's cache). */
    fun cachedInfo(p: Programme): Info? {
        val q = query(p) ?: return null
        synchronized(mem) { if (q.key in mem) return mem[q.key] }
        val v = MetaDb.peek(q.key)?.first ?: return null
        return if (v == "{}") null else runCatching { fromJson(JSONObject(v)) }.getOrNull()?.also { synchronized(mem) { mem[q.key] = it } }
    }

    /** Looks up programmes not saved yet, up to [max] (for the Top Rated On Now category). */
    suspend fun warm(programmes: List<Programme>, max: Int) {
        var n = 0
        for (p in programmes) {
            val q = query(p) ?: continue
            if (synchronized(mem) { q.key in mem } || MetaDb.peek(q.key) != null) { if (q.key !in mem) cachedRating(p); continue }
            runCatching { lookup(p) }
            if (++n >= max) return
        }
    }

    suspend fun lookup(p: Programme): Info? {
        val (title, year, hint, key) = query(p) ?: return null
        synchronized(mem) { if (key in mem) return mem[key] }
        val info = withContext(Dispatchers.IO) {
            MetaDb.peek(key)?.let { (v, at) ->
                val age = System.currentTimeMillis() - at
                val none = v == "{}"
                if ((none && age < DAY) || (!none && age < 7 * DAY)) return@withContext if (none) null else fromJson(JSONObject(v))
            }
            val found = runCatching { find(title, year, hint) ?: title.substringBefore(':').trim().takeIf { ':' in title && it.length >= 3 }?.let { find(it, year, hint) } }
                .getOrElse { return@withContext null }   // offline: try again next time, don't save a miss
            val full = found?.let { f -> try { fanartFill(f) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { f } }
            MetaDb.put(key, full?.let { toJson(it).toString() } ?: "{}")
            full
        }
        synchronized(mem) { mem[key] = info }
        return info
    }

    /** Fanart.tv fills a missing title logo or background (shows are keyed by TVDB number, from TMDB's external IDs). */
    private suspend fun fanartFill(i: Info): Info {
        if (!Fanart.configured || (i.logo != null && i.backdrop != null)) return i
        val tvdb = if (i.show && i.tmdb != null && Tmdb.configured)
            runCatching { Tmdb.get("/tv/${i.tmdb}/external_ids", 30 * DAY).optInt("tvdb_id").takeIf { it > 0 }?.toString() }.getOrNull() else null
        val a = Fanart.art(i.show, i.imdb, i.tmdb, tvdb) ?: return i
        return i.copy(logo = i.logo ?: a.logo, backdrop = i.backdrop ?: a.background)
    }

    private fun find(title: String, year: Int, hint: Boolean?): Info? {
        val base = if (Tmdb.configured) runCatching { tmdb(title, year, hint) }.getOrNull() else null
        val hit = base ?: cinemetaSearch(title, year, hint) ?: return null
        // IMDb rating (and a logo or backdrop TMDB didn't have) from Cinemeta, no key needed.
        val c = hit.imdb?.let { cinemetaMeta(it, hit.show) } ?: return hit
        return hit.copy(
            rating = hit.rating ?: c.optString("imdbRating").toDoubleOrNull()?.takeIf { it > 0 },
            logo = hit.logo ?: c.optString("logo").ifEmpty { null },
            backdrop = hit.backdrop ?: c.optString("background").ifEmpty { null },
            poster = hit.poster ?: c.optString("poster").ifEmpty { null },
            overview = hit.overview.ifEmpty { c.optString("description") },
            genres = hit.genres.ifEmpty { c.optJSONArray("genres").strings() },
        )
    }

    private fun JSONArray?.strings(): List<String> = this?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }.orEmpty()
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun yearOf(o: JSONObject) = (o.optString("first_air_date").ifEmpty { o.optString("release_date") }).take(4).toIntOrNull() ?: 0

    /** TMDB: search (with the year when known), then one call for details, IDs, pictures and age rating. */
    private fun tmdb(title: String, year: Int, hint: Boolean?): Info? {
        val want = norm(title)
        fun search(tv: Boolean): List<Pair<Boolean, JSONObject>> {
            val y = if (year > 0) (if (tv) "&first_air_date_year=$year" else "&year=$year") else ""
            val a = Tmdb.get("/search/${if (tv) "tv" else "movie"}?query=${enc(title)}$y&language=${Tmdb.lang()}").optJSONArray("results") ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { tv to it }
        }
        val kinds = when (hint) { true -> listOf(true); false -> listOf(false); null -> listOf(true, false) }
        val match = kinds.flatMap { search(it) }.filter { (_, o) ->
            norm(o.optString("name").ifEmpty { o.optString("title") }) == want ||
                norm(o.optString("original_name").ifEmpty { o.optString("original_title") }) == want
        }.sortedWith(compareBy<Pair<Boolean, JSONObject>>({ (_, o) -> if (year > 0 && kotlin.math.abs(yearOf(o) - year) <= 1) 0 else 1 },
            { (_, o) -> -o.optDouble("popularity", 0.0) })).firstOrNull() ?: return null
        val (tv, s) = match
        val l = Tmdb.lang()
        val d = Tmdb.get("/${if (tv) "tv" else "movie"}/${s.optInt("id")}?language=$l&append_to_response=images,external_ids," +
            (if (tv) "content_ratings" else "release_dates") + "&include_image_language=$l,en,null")
        val imgs = d.optJSONObject("images") ?: JSONObject()
        fun pick(name: String, langs: List<String?>, png: Boolean = false): String? {
            val a = imgs.optJSONArray(name) ?: return null
            return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
                .filter { !png || it.optString("file_path").endsWith(".png") }
                .sortedWith(compareBy({ x -> langs.indexOf(if (x.isNull("iso_639_1")) null else x.optString("iso_639_1")).let { i -> if (i < 0) 9 else i } },
                    { x -> -x.optDouble("vote_average", 0.0) }))
                .firstOrNull()?.optString("file_path")?.takeIf { it.isNotBlank() }
        }
        val imdb = (if (tv) d.optJSONObject("external_ids")?.optString("imdb_id") else d.optString("imdb_id"))?.takeIf { it.startsWith("tt") }
        val cert = if (tv) d.optJSONObject("content_ratings")?.optJSONArray("results")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { it.optString("iso_3166_1") == "US" }?.optString("rating")
        } else d.optJSONObject("release_dates")?.optJSONArray("results")?.let { a ->
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.firstOrNull { it.optString("iso_3166_1") == "US" }
                ?.optJSONArray("release_dates")?.let { r -> (0 until r.length()).mapNotNull { r.optJSONObject(it)?.optString("certification") }.firstOrNull { it.isNotBlank() } }
        }
        return Info(
            imdb = imdb, show = tv, name = d.optString("name").ifEmpty { d.optString("title") }, year = yearOf(d),
            poster = (pick("posters", listOf(l, "en", null)) ?: d.optString("poster_path").ifEmpty { null })?.let { IMG + "w500" + it },
            backdrop = (pick("backdrops", listOf(null, l, "en")) ?: d.optString("backdrop_path").ifEmpty { null })?.let { IMG + "w1280" + it },
            logo = pick("logos", listOf(l, "en", null), png = true)?.let { IMG + "w500" + it },
            rating = null, certification = cert?.ifBlank { null }, tmdb = s.optInt("id").toString(),
            genres = d.optJSONArray("genres")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("name") } }.orEmpty(),
            overview = d.optString("overview"),
        )
    }

    /** Cinemeta (no key): its search, matched by exact title (and year, when known). */
    private fun cinemetaSearch(title: String, year: Int, hint: Boolean?): Info? {
        val want = norm(title)
        val t = Cinemeta.search(title).filter { norm(it.name) == want && (hint == null || it.show == hint) }
            .sortedBy { if (year > 0 && kotlin.math.abs(it.year - year) <= 1) 0 else 1 }.firstOrNull() ?: return null
        return Info(t.imdb, t.show, t.name, t.year, t.poster, t.background, null, null, null, t.genres, t.description)
    }

    private fun cinemetaMeta(imdb: String, show: Boolean): JSONObject? = runCatching {
        JSONObject(Net.cachedText("${Cinemeta.BASE}/meta/${if (show) "series" else "movie"}/$imdb.json", 7 * DAY, "Cinemeta")).getJSONObject("meta")
    }.getOrNull()

    private fun toJson(i: Info) = JSONObject().put("imdb", i.imdb).put("show", i.show).put("name", i.name).put("year", i.year)
        .put("poster", i.poster).put("backdrop", i.backdrop).put("logo", i.logo).put("rating", i.rating ?: 0.0)
        .put("cert", i.certification).put("genres", JSONArray(i.genres)).put("overview", i.overview).put("tmdb", i.tmdb)

    private fun fromJson(o: JSONObject) = Info(
        imdb = o.optString("imdb").ifEmpty { null }, show = o.optBoolean("show"), name = o.optString("name"), year = o.optInt("year"),
        poster = o.optString("poster").ifEmpty { null }, backdrop = o.optString("backdrop").ifEmpty { null }, logo = o.optString("logo").ifEmpty { null },
        rating = o.optDouble("rating", 0.0).takeIf { it > 0 }, certification = o.optString("cert").ifEmpty { null },
        genres = o.optJSONArray("genres").strings(), overview = o.optString("overview"), tmdb = o.optString("tmdb").ifEmpty { null },
    )

    // ---------------------------------------------------------------- Episodes

    private val htmlTags = Regex("<[^>]+>")

    /**
     * The episode on air, when the guide only names the show: by its season and episode numbers (TMDB with your key,
     * else TVMaze), or, without numbers, by the day it airs (TVMaze). Saved for a month (misses a day).
     */
    suspend fun episode(p: Programme, info: Info?): Episode? {
        if (info == null || !info.show) return null
        if (p.subTitle.isNotBlank() && p.desc.isNotBlank()) return null
        val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(p.start))
        val numbered = p.season > 0 && p.episode > 0
        // Without numbers, only a slot marked new can be matched by its air date (a rerun would get the wrong episode).
        if (!numbered && !Regex("(?i)^(new|premiere|season premiere|series premiere)\\b").containsMatchIn(p.title.trim())) return null
        val key = "gep:" + (info.imdb ?: info.tmdb ?: norm(info.name)) + "|" + (if (numbered) "${p.season}x${p.episode}" else day) + "|" + Tmdb.lang()
        return withContext(Dispatchers.IO) {
            MetaDb.peek(key)?.let { (v, at) ->
                val age = System.currentTimeMillis() - at
                if (v == "{}" && age < DAY) return@withContext null
                if (v != "{}" && age < 30 * DAY) return@withContext JSONObject(v).let { Episode(it.optString("t"), it.optString("o")) }
            }
            val e = runCatching {
                if (numbered && Tmdb.configured && info.tmdb != null) {
                    val o = Tmdb.get("/tv/${info.tmdb}/season/${p.season}/episode/${p.episode}?language=${Tmdb.lang()}")
                    Episode(o.optString("name"), o.optString("overview"))
                } else {
                    val show = JSONObject(Net.cachedText(
                        if (info.imdb != null) "https://api.tvmaze.com/lookup/shows?imdb=${info.imdb}" else "https://api.tvmaze.com/singlesearch/shows?q=" + enc(info.name),
                        30 * DAY, "TVMaze")).optInt("id")
                    if (show <= 0) null
                    else if (numbered) JSONObject(Net.cachedText("https://api.tvmaze.com/shows/$show/episodebynumber?season=${p.season}&number=${p.episode}", 30 * DAY, "TVMaze"))
                        .let { Episode(it.optString("name"), it.optString("summary").replace(htmlTags, "").trim()) }
                    else JSONArray(Net.cachedText("https://api.tvmaze.com/shows/$show/episodesbydate?date=$day", DAY, "TVMaze")).let { a ->
                        // Only when one episode aired that day; two or more would be a guess.
                        if (a.length() != 1) null else a.getJSONObject(0).let { Episode(it.optString("name"), it.optString("summary").replace(htmlTags, "").trim()) }
                    }
                }
            }.getOrNull()?.takeIf { it.title.isNotBlank() || it.overview.isNotBlank() }
            MetaDb.put(key, e?.let { JSONObject().put("t", it.title).put("o", it.overview).toString() } ?: "{}")
            e
        }
    }
}
