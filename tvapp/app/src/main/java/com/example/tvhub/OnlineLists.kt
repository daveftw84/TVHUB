package com.example.tvhub

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Cinemeta: Stremio's free, keyless catalog of movies and series (IMDb ids, posters, backgrounds, logos, runtimes).
 * TV Hub uses it everywhere the other services leave gaps:
 * - catalogs (popular, featured, new, by genre) as channel sources and rows;
 * - pictures and descriptions for titles from Trakt / MDBList / IMDb lists that have none;
 * - runtimes, so channel schedules are right for titles played from add-ons.
 * Order for art: Fanart.tv (with a key) → Plex → Cinemeta.
 */
object Cinemeta {
    const val BASE = "https://v3-cinemeta.strem.io"
    data class Title(val imdb: String, val show: Boolean, val name: String, val year: Int, val poster: String?, val background: String?,
                     val description: String, val runtimeMin: Int, val genres: List<String>)

    val GENRES = listOf("Action", "Adventure", "Animation", "Biography", "Comedy", "Crime", "Documentary", "Drama", "Family", "Fantasy",
        "History", "Horror", "Mystery", "Romance", "Sci-Fi", "Sport", "Thriller", "War", "Western")
    /** Catalogs: top = Popular, imdbRating = Featured, year = new (needs a year). */
    val CATALOGS = listOf("top" to "Popular", "imdbRating" to "Featured")

    fun poster(imdb: String) = "https://images.metahub.space/poster/medium/$imdb/img"
    fun background(imdb: String) = "https://images.metahub.space/background/medium/$imdb/img"
    fun logo(imdb: String) = "https://images.metahub.space/logo/medium/$imdb/img"

    private fun runtime(s: String): Int = Regex("(\\d+)\\s*h").find(s)?.groupValues?.get(1)?.toInt()?.times(60)?.plus(
        Regex("(\\d+)\\s*min").find(s)?.groupValues?.get(1)?.toInt() ?: 0) ?: Regex("(\\d+)").find(s)?.groupValues?.get(1)?.toInt() ?: 0

    private fun parse(o: JSONObject): Title {
        val id = o.optString("imdb_id").ifEmpty { o.optString("id") }
        return Title(id, o.optString("type") == "series", o.optString("name"),
            o.optString("year", o.optString("releaseInfo")).take(4).toIntOrNull() ?: 0,
            o.optString("poster").ifEmpty { null } ?: poster(id), o.optString("background").ifEmpty { null },
            o.optString("description"), runtime(o.optString("runtime")),
            o.optJSONArray("genres")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty())
    }
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** A catalog page (blocking). type: movie or series; extra like "genre=Action" or "search=alien". */
    fun catalog(type: String, catalog: String = "top", extra: String? = null, skip: Int = 0): List<Title> {
        val ex = listOfNotNull(extra, if (skip > 0) "skip=$skip" else null).joinToString("&")
        val url = "$BASE/catalog/$type/$catalog" + (if (ex.isNotEmpty()) "/$ex" else "") + ".json"
        val a = JSONObject(Net.cachedText(url, 12 * 3_600_000L, "Cinemeta")).optJSONArray("metas") ?: JSONArray()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { parse(it) }.filter { it.imdb.startsWith("tt") }
    }

    /** Up to [n] titles from a catalog (several pages). */
    fun many(type: String, catalog: String, genre: String?, n: Int = 100): List<Title> {
        val out = ArrayList<Title>()
        var skip = 0
        while (out.size < n) {
            val page = runCatching { catalog(type, catalog, genre?.let { "genre=" + enc(it) }, skip) }.getOrDefault(emptyList())
            if (page.isEmpty()) break
            out += page; skip += page.size
        }
        return out.distinctBy { it.imdb }.take(n)
    }

    fun search(query: String): List<Title> =
        listOf("movie", "series").flatMap { t -> runCatching { catalog(t, "top", "search=" + enc(query)) }.getOrDefault(emptyList()) }

    /** One title's details (blocking, cached a day). */
    fun meta(imdb: String, show: Boolean): Title? = runCatching {
        parse(JSONObject(Net.cachedText("$BASE/meta/${if (show) "series" else "movie"}/$imdb.json", 86_400_000L, "Cinemeta")).getJSONObject("meta"))
    }.getOrNull()
}

/**
 * Lists people find online, turned into channel sources: Trakt (popular, trending, search, any list link), MDBList
 * (top lists, your lists, links), IMDb list links, and Cinemeta catalogs. Every title is matched to your Plex library
 * by IMDb / TMDB / TVDB id; what isn't on Plex can play from a Stremio add-on that gives direct links.
 */
object OnlineLists {
    /** A movie or show on an online list. */
    data class Item(val id: TraktId, val year: Int, val runtimeMin: Int = 0, val poster: String? = null)

    /** Turns a pasted link into a channel source (null when it isn't a list TV Hub can read). */
    fun fromLink(raw: String): MyChannels.Source? {
        val u = raw.trim().removePrefix("https://").removePrefix("http://").removePrefix("www.").removePrefix("m.").substringBefore('?').trimEnd('/')
        Regex("^trakt\\.tv/users/([^/]+)/lists/([^/]+)").find(u)?.let { m ->
            return MyChannels.Source("trakt_ulist", "${m.groupValues[1]}/${m.groupValues[2]}", "Trakt: ${m.groupValues[2].replace('-', ' ')} (${m.groupValues[1]})") }
        Regex("^trakt\\.tv/lists/([^/]+)").find(u)?.let { m -> return MyChannels.Source("trakt_list", m.groupValues[1], "Trakt list ${m.groupValues[1]}") }
        Regex("^trakt\\.tv/users/([^/]+)/(watchlist|collection)").find(u)?.let { m ->
            return MyChannels.Source("trakt_uwatch", "${m.groupValues[1]}/${m.groupValues[2]}", "Trakt: ${m.groupValues[1]}'s ${m.groupValues[2]}") }
        Regex("^mdblist\\.com/lists/([^/]+)/([^/]+)").find(u)?.let { m ->
            return MyChannels.Source("mdb_list", "${m.groupValues[1]}/${m.groupValues[2]}", "MDBList: ${m.groupValues[2].replace('-', ' ')}") }
        Regex("imdb\\.com/(?:[a-z-]+/)?list/(ls\\d+)").find(u)?.let { m -> return MyChannels.Source("imdb_list", m.groupValues[1], "IMDb list ${m.groupValues[1]}") }
        Regex("imdb\\.com/(?:[a-z-]+/)?(?:chart/)?(top|moviemeter|toptv|tvmeter)").find(u)?.let { m ->
            val names = mapOf("top" to "IMDb Top 250", "moviemeter" to "IMDb most popular movies", "toptv" to "IMDb Top 250 TV", "tvmeter" to "IMDb most popular TV")
            return MyChannels.Source("imdb_chart", m.groupValues[1], names[m.groupValues[1]] ?: "IMDb chart") }
        return null
    }

    /** Lists that can't be read directly, with what to do instead. */
    fun unsupportedHint(raw: String): String? = when {
        "letterboxd.com" in raw -> "Letterboxd doesn't share lists with apps. Import it at mdblist.com (Lists > Import from Letterboxd) and paste the MDBList link."
        "justwatch" in raw || "tmdb.org" in raw || "themoviedb.org" in raw -> "Import it into Trakt or MDBList first, then paste that link."
        else -> null
    }

    /** Pulls IMDb ids (tt…) from an IMDb page (lists, charts), in page order. */
    private fun imdbIds(url: String): List<String> {
        val html = Net.cachedText(url, 12 * 3_600_000L, "IMDb")
        return Regex("/title/(tt\\d{7,})").findAll(html).map { it.groupValues[1] }.distinct().toList()
    }

    /** The titles of a source (blocking). Empty for sources that aren't online lists. */
    fun items(ctx: Context, s: MyChannels.Source): List<Item> {
        val tid = TraktAccount.clientId(ctx)
        fun trakt(l: List<TraktApi.Title>) = l.map { Item(it.id, it.year, poster = it.poster) }
        fun cine(l: List<Cinemeta.Title>) = l.map { Item(TraktId(it.name, it.imdb, null, null, it.show), it.year, it.runtimeMin, it.poster) }
        fun imdb(ids: List<String>) = ids.take(250).map { Item(TraktId("", it, null, null, false), 0) }   // type found later (Cinemeta)
        return when (s.kind) {
            "trakt_ulist" -> s.value.split('/').let { (u, slug) -> trakt(TraktApi.userListItems(tid, TraktAccount.token(ctx), u, slug)) }
            "trakt_uwatch" -> s.value.split('/').let { (u, what) -> trakt(TraktApi.userListItems(tid, TraktAccount.token(ctx), u, what, whole = true)) }
            "mdb_list" -> MdbList.items(s.value).map { Item(it.id, it.year) }
            "imdb_list" -> imdb(imdbIds("https://www.imdb.com/list/${s.value}/"))
            "imdb_chart" -> imdb(imdbIds("https://www.imdb.com/chart/${s.value}/"))
            "cinemeta" -> s.value.split('|').let { p -> cine(Cinemeta.many(p[0], p.getOrElse(1) { "top" }, p.getOrNull(2)?.ifEmpty { null }, 120)) }
            else -> emptyList()
        }
    }

    /** Sources the channel editor offers for Cinemeta: popular / featured movies and series, and each genre. */
    fun cinemetaSources(): List<MyChannels.Source> =
        listOf("movie" to "movies", "series" to "series").flatMap { (t, n) -> Cinemeta.CATALOGS.map { (c, cn) -> MyChannels.Source("cinemeta", "$t|$c|", "Cinemeta: $cn $n") } } +
            Cinemeta.GENRES.flatMap { g -> listOf("movie" to "movies", "series" to "series").map { (t, n) -> MyChannels.Source("cinemeta", "$t|top|$g", "Cinemeta: $g $n") } }

    /** Is there an installed add-on (other than Cinemeta) that gives streams? Then titles not on Plex can still play. */
    fun canStreamOffPlex(): Boolean = runCatching {
        kotlinx.coroutines.runBlocking { Stremio.addons().any { it.resources.containsKey("stream") } }
    }.getOrDefault(false)
}
