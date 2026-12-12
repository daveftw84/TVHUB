package com.example.tvhub

import org.json.JSONArray
import org.json.JSONObject

/**
 * "Pick 3 you like": titles the viewer chose on day one, so recommendations are personal straight away.
 * Kept per profile (TV Hub's settings are per profile), rated 9/10 on Trakt when signed in, and turned into rows:
 * "Because you picked …" (TMDB's recommendations, else Trakt's related titles), "Top picks for you" (titles several
 * picks share, watched ones left out) and a row of the picks' two main genres.
 */
object Taste {
    private const val KEY = "taste_seeds"
    data class Seed(val tmdb: String?, val imdb: String?, val show: Boolean, val title: String, val year: Int,
                    val genres: List<Int>, val poster: String?, val onPlex: Boolean = false)

    fun seeds(): List<Seed> = runCatching {
        val a = JSONArray(Opt.prefs()?.getString(KEY, null) ?: return emptyList())
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            Seed(o.optString("tmdb").ifEmpty { null }, o.optString("imdb").ifEmpty { null }, o.optBoolean("show"), o.optString("title"),
                o.optInt("year"), o.optJSONArray("g")?.let { g -> (0 until g.length()).map { g.getInt(it) } }.orEmpty(), o.optString("poster").ifEmpty { null })
        }
    }.getOrDefault(emptyList())

    val picked: Boolean get() = seeds().size >= 3

    /** Saves the picks; on Trakt they're rated 9 so every Trakt-powered app learns them too. */
    fun save(ctx: android.content.Context, list: List<Seed>) {
        val a = JSONArray()
        list.forEach { s ->
            a.put(JSONObject().put("tmdb", s.tmdb ?: "").put("imdb", s.imdb ?: "").put("show", s.show).put("title", s.title)
                .put("year", s.year).put("g", JSONArray(s.genres)).put("poster", s.poster ?: ""))
        }
        Opt.prefs()?.edit()?.putString(KEY, a.toString())?.putLong("taste_at", System.currentTimeMillis())?.apply()
        if (TraktAccount.signedIn) Thread {
            runCatching {
                val token = TraktAccount.token(ctx) ?: return@runCatching
                val key = TraktAccount.clientId(ctx)
                list.forEach { s -> runCatching { TraktApi.rate(key, token, TraktId(s.title, s.imdb, s.tmdb, null, s.show), 9) } }
            }
        }.start()
    }

    /** Posters to choose from: well-known hits across genres, movies and shows mixed (TMDB). Empty without a TMDB key. */
    fun gridFromTmdb(): List<Seed> {
        if (!Tmdb.configured) return emptyList()
        val lang = Tmdb.lang()
        fun list(path: String, show: Boolean?): List<Seed> = runCatching {
            val a = Tmdb.get(path + (if ('?' in path) "&" else "?") + "language=$lang", 86_400_000L).optJSONArray("results") ?: return@runCatching emptyList()
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
                val isShow = show ?: (o.optString("media_type") == "tv")
                if (show == null && o.optString("media_type") !in setOf("tv", "movie")) return@mapNotNull null
                val poster = o.optString("poster_path").ifEmpty { return@mapNotNull null }
                val date = o.optString(if (isShow) "first_air_date" else "release_date")
                Seed(o.optInt("id").toString(), null, isShow, o.optString(if (isShow) "name" else "title"), date.take(4).toIntOrNull() ?: 0,
                    o.optJSONArray("genre_ids")?.let { g -> (0 until g.length()).map { g.getInt(it) } }.orEmpty(), "https://image.tmdb.org/t/p/w342$poster")
            }
        }.getOrDefault(emptyList())
        val year = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val sources = listOf(
            list("/trending/all/week", null),
            list("/discover/movie?sort_by=vote_count.desc&primary_release_date.gte=${year - 12}-01-01", false),
            list("/discover/tv?sort_by=vote_count.desc&first_air_date.gte=${year - 15}-01-01", true),
            list("/discover/movie?sort_by=popularity.desc&vote_count.gte=500", false),
            list("/discover/tv?sort_by=popularity.desc&vote_count.gte=300", true),
        )
        // Take turns from each list so comedy, drama, horror, kids and true crime all show up near the top.
        val out = LinkedHashMap<String, Seed>()
        var i = 0
        while (out.size < 48 && sources.any { i < it.size }) {
            sources.forEach { l -> l.getOrNull(i)?.let { s -> out.putIfAbsent((if (s.show) "tv" else "m") + s.tmdb, s) } }
            i++
        }
        return out.values.toList()
    }

    data class Rec(val title: TraktApi.Title, val genres: List<Int>)

    /** TMDB's recommendations for one pick. */
    fun recommendations(s: Seed): List<Rec> {
        val id = s.tmdb ?: return emptyList()
        if (!Tmdb.configured) return emptyList()
        val kind = if (s.show) "tv" else "movie"
        val a = runCatching { Tmdb.get("/$kind/$id/recommendations?language=${Tmdb.lang()}").optJSONArray("results") }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { o ->
            val date = o.optString(if (s.show) "first_air_date" else "release_date")
            Rec(TraktApi.Title(TraktId(o.optString(if (s.show) "name" else "title"), null, o.optInt("id").toString(), null, s.show),
                date.take(4).toIntOrNull() ?: 0, o.optString("overview").ifEmpty { null },
                o.optString("poster_path").ifEmpty { null }?.let { "https://image.tmdb.org/t/p/w342$it" }),
                o.optJSONArray("genre_ids")?.let { g -> (0 until g.length()).map { g.getInt(it) } }.orEmpty())
        }
    }

    /** The two genres the picks share most, with their names, and TMDB's popular titles in both. */
    fun genreRow(seeds: List<Seed>): Pair<String, List<TraktApi.Title>>? {
        if (!Tmdb.configured) return null
        val show = seeds.count { it.show } > seeds.size / 2
        val top = seeds.filter { it.show == show }.flatMap { it.genres }.groupingBy { it }.eachCount().entries
            .sortedByDescending { it.value }.take(2).map { it.key }.ifEmpty { return null }
        val kind = if (show) "tv" else "movie"
        val names = runCatching {
            val g = Tmdb.get("/genre/$kind/list?language=${Tmdb.lang()}").optJSONArray("genres")
            (0 until (g?.length() ?: 0)).associate { g!!.getJSONObject(it).let { o -> o.optInt("id") to o.optString("name") } }
        }.getOrDefault(emptyMap())
        val label = top.mapNotNull { names[it] }.joinToString(" & ").ifEmpty { return null }
        val a = runCatching { Tmdb.get("/discover/$kind?with_genres=${top.joinToString(",")}&sort_by=popularity.desc&vote_count.gte=100&language=${Tmdb.lang()}").optJSONArray("results") }.getOrNull() ?: return null
        val list = (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { o ->
            TraktApi.Title(TraktId(o.optString(if (show) "name" else "title"), null, o.optInt("id").toString(), null, show),
                o.optString(if (show) "first_air_date" else "release_date").take(4).toIntOrNull() ?: 0, o.optString("overview").ifEmpty { null },
                o.optString("poster_path").ifEmpty { null }?.let { "https://image.tmdb.org/t/p/w342$it" })
        }
        return label to list
    }
}
