package com.example.tvhub

import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.withPermit

/**
 * "Pick 3 you like": titles the viewer chose on day one, so recommendations are personal straight away.
 * Kept per profile (TV Hub's settings are per profile), rated 9/10 on Trakt when signed in, fed to the AI rows as taste
 * signals, and blended into "Top picks for you" (titles several picks' recommendations share, watched ones left out)
 * plus a row of the picks' two main genres. No separate row per pick.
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
    /**
     * The posters to pick from, built for variety: eight genre buckets (action, comedy, sci-fi & fantasy, crime &
     * thrillers, drama, horror, adult animation, documentaries & true crime) taken in turn, so any 8 posters in a row
     * cover all eight. Well-known released titles only (1500+ votes for films), no talk shows, news or reality, one
     * title per franchise (TMDB collection, Marvel / DC / Lucasfilm, or the same base title) and no title twice.
     * [round] picks other pages for "Show different titles"; [exclude] keys ("m123" / "tv123") are already on screen.
     */
    suspend fun gridFromTmdb(round: Int = 0, exclude: Set<String> = emptySet()): List<Seed> {
        if (!Tmdb.configured) return emptyList()
        val lang = Tmdb.lang()
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        val page = round % 5 + 1
        val sort = if (round % 2 == 0) "popularity.desc" else "vote_count.desc"
        val noTalk = "10767%2C10763%2C10764"
        fun movie(q: String) = "/discover/movie?$q&vote_count.gte=1500&primary_release_date.lte=$today&sort_by=$sort&page=$page"
        fun tv(q: String, votes: Int = 500) = "/discover/tv?$q&vote_count.gte=$votes&first_air_date.lte=$today&sort_by=$sort&page=$page"
        fun list(path: String, show: Boolean): List<Seed> = runCatching {
            val a = Tmdb.get("$path&language=$lang", 86_400_000L).optJSONArray("results") ?: return@runCatching emptyList()
            (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
                val poster = o.optString("poster_path").ifEmpty { return@mapNotNull null }
                val genres = o.optJSONArray("genre_ids")?.let { g -> (0 until g.length()).map { g.getInt(it) } }.orEmpty()
                if (genres.any { it in TALK }) return@mapNotNull null
                val date = o.optString(if (show) "first_air_date" else "release_date")
                Seed(o.optInt("id").toString(), null, show, o.optString(if (show) "name" else "title"), date.take(4).toIntOrNull() ?: 0,
                    genres, "https://image.tmdb.org/t/p/w342$poster")
            }
        }.getOrDefault(emptyList())
        // Each bucket: its films and its shows, alternating.
        val bucketPaths: List<List<Pair<String, Boolean>>> = listOf(
            listOf(movie("with_genres=28%7C12&without_genres=16") to false, tv("with_genres=10759&without_genres=16%2C$noTalk") to true),
            listOf(movie("with_genres=35&without_genres=16") to false, tv("with_genres=35&without_genres=16%2C$noTalk") to true),
            listOf(movie("with_genres=878%7C14&without_genres=16") to false, tv("with_genres=10765&without_genres=16%2C$noTalk") to true),
            listOf(movie("with_genres=80%7C53%7C9648") to false, tv("with_genres=80%7C9648&without_genres=$noTalk") to true),
            listOf(movie("with_genres=18&without_genres=35%2C28%2C27%2C16") to false, tv("with_genres=18&without_genres=35%2C80%2C10765%2C16%2C$noTalk") to true),
            listOf(movie("with_genres=27") to false),
            listOf(movie("with_genres=16&without_genres=10751") to false, tv("with_genres=16&without_genres=10751%2C10762%2C$noTalk", 300) to true),
            listOf(movie("with_genres=99").replace("vote_count.gte=1500", "vote_count.gte=300") to false, tv("with_genres=99&without_genres=$noTalk", 100) to true),
        )
        val buckets = kotlinx.coroutines.coroutineScope {
            bucketPaths.map { paths -> paths.map { (p, show) -> async(kotlinx.coroutines.Dispatchers.IO) { list(p, show).shuffled(kotlin.random.Random(round * 31 + p.hashCode())) } } }
                .map { parts -> parts.awaitAll().let { l -> (0 until (l.maxOfOrNull { it.size } ?: 0)).flatMap { i -> l.mapNotNull { it.getOrNull(i) } } } }
        }
        // Franchise of each film: its TMDB collection, or Marvel / DC / Lucasfilm (looked up once, kept a month).
        val films = buckets.flatMap { b -> b.filter { !it.show }.take(12) }.distinctBy { it.tmdb }
        val gate = kotlinx.coroutines.sync.Semaphore(6)
        val franchise: Map<String, String?> = kotlinx.coroutines.coroutineScope {
            films.mapNotNull { f -> f.tmdb }.map { id -> async(kotlinx.coroutines.Dispatchers.IO) { gate.withPermit { id to franchiseOf(id) } } }.awaitAll().toMap()
        }
        val out = ArrayList<Seed>()
        val keys = HashSet(exclude); val titles = HashSet<String>(); val bases = HashSet<String>(); val sets = HashSet<String>()
        var i = 0
        while (out.size < 48 && buckets.any { i < it.size }) {
            for (b in buckets) {
                // Each bucket gives one title per turn: the next one that isn't a repeat.
                var j = i
                while (j < b.size) {
                    val sd = b[j]; j++
                    val key = (if (sd.show) "tv" else "m") + sd.tmdb
                    val title = sd.title.lowercase().trim()
                    val base = baseTitle(sd.title)
                    val set = if (sd.show) null else sd.tmdb?.let { franchise[it] }
                    if (key in keys || title in titles || base in bases || (set != null && set in sets)) continue
                    keys += key; titles += title; bases += base; set?.let { sets += it }
                    out += sd; break
                }
            }
            i++
        }
        return out
    }

    private val TALK = setOf(10767, 10763, 10764)
    /** Marvel Studios, Marvel Entertainment, DC Entertainment, DC Films, DC Comics, Lucasfilm. */
    private val FRANCHISE_STUDIOS = setOf(420, 7505, 9993, 128064, 429, 1)

    /** A film's franchise: "c<collection>" or "s<studio>" for the big shared universes, else null. */
    private fun franchiseOf(tmdb: String): String? = runCatching {
        val o = Tmdb.get("/movie/$tmdb", 30 * 86_400_000L)
        o.optJSONArray("production_companies")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).optInt("id") }.firstOrNull { it in FRANCHISE_STUDIOS } }?.let { return@runCatching "s$it" }
        o.optJSONObject("belongs_to_collection")?.optInt("id")?.takeIf { it > 0 }?.let { "c$it" }
    }.getOrNull()

    /** "Avengers: Endgame", "Dune: Part Two", "Toy Story 3" -> "avengers", "dune", "toy story". */
    private fun baseTitle(t: String): String = t.lowercase()
        .substringBefore(":").substringBefore(" - ").substringBefore(" – ")
        .replace(Regex("\\s+(part\\s+\\w+|chapter\\s+\\w+|\\d+|[ivx]+)$"), "")
        .replace(Regex("^the\\s+"), "").trim()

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
