package com.example.tvhub

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Overseerr / Jellyseerr ("Seerr"): request titles that aren't in your library yet.
 * Uses your server's address and API key (Seerr > Settings > General > API Key).
 */
object Seerr {
    val url: String get() = Opt.str("seerr_url", "").trim().trimEnd('/')
    val key: String get() = Opt.str("seerr_key", "").trim()
    val configured: Boolean get() = url.isNotEmpty() && key.isNotEmpty()

    data class Result(val id: Int, val mediaType: String, val title: String, val year: String, val status: Int) {
        /** Seerr media status: 2 pending, 3 processing, 4 partly available, 5 available. */
        val statusLabel: String? get() = when (status) {
            2 -> "Requested"; 3 -> "Processing"; 4 -> "Partly available"; 5 -> "Available"; else -> null
        }
    }

    private fun call(path: String, method: String = "GET", body: String? = null): String {
        val c = URL(url + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 10_000
        c.readTimeout = 20_000
        c.setRequestProperty("X-Api-Key", key)
        c.setRequestProperty("Accept", "application/json")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        if (c.responseCode !in 200..299) {
            val err = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
            throw IOException("Seerr returned HTTP ${c.responseCode} ${JSONObject(err.ifEmpty { "{}" }).optString("message")}".trim())
        }
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    /** Checks the address and key. Returns the server's version. */
    fun test(): String = JSONObject(call("/api/v1/status")).optString("version", "OK")

    /** Finds a movie or show by title (and year when known). */
    fun find(title: String, year: Int, movie: Boolean?): Result? {
        val q = URLEncoder.encode(title, "UTF-8").replace("+", "%20")
        val results = JSONObject(call("/api/v1/search?query=$q&page=1")).optJSONArray("results") ?: return null
        val list = (0 until results.length()).mapNotNull { results.optJSONObject(it) }.filter { it.optString("mediaType") in setOf("movie", "tv") }
            .map { o ->
                Result(o.optInt("id"), o.optString("mediaType"), o.optString("title").ifEmpty { o.optString("name") },
                    o.optString("releaseDate").ifEmpty { o.optString("firstAirDate") }.take(4),
                    o.optJSONObject("mediaInfo")?.optInt("status") ?: 0)
            }
        return list.firstOrNull { (movie == null || (it.mediaType == "movie") == movie) && (year == 0 || it.year == year.toString()) && it.title.equals(title, true) }
            ?: list.firstOrNull { (movie == null || (it.mediaType == "movie") == movie) && (year == 0 || it.year == year.toString()) }
            ?: list.firstOrNull()
    }

    /** Requests need a Plex sign-in, so every request belongs to someone on your server. */
    val signedInToPlex: Boolean get() = !Opt.prefs()?.getString("plex_token", null).isNullOrEmpty()

    /** Requests it (all seasons for a show). */
    fun request(r: Result) {
        if (!signedInToPlex) throw IOException("Sign in to Plex first to request titles.")
        val body = JSONObject().put("mediaType", r.mediaType).put("mediaId", r.id)
        if (r.mediaType == "tv") body.put("seasons", "all")
        call("/api/v1/request", "POST", body.toString())
    }
}

/** MDBList: ratings from IMDb, Rotten Tomatoes, Metacritic, Letterboxd... and your MDBList lists (needs your free API key). */
object MdbList {
    /** Your own key from Settings (needed for your personal lists). */
    val ownKey: String get() = Opt.str("mdblist_key", "").trim()
    /** Your key, else the one built into the app (shared lists and ratings). */
    val key: String get() = ownKey.ifEmpty { BuiltInKeys.mdblist }

    /**
     * Answers are kept on the device: shared lists and ratings for a day, your own lists for an hour, so the
     * built-in key's daily limit is shared by fewer calls. A failed call falls back to the last saved answer.
     */
    private fun api(path: String, ttlMs: Long = 86_400_000L): String {
        val sep = if ('?' in path) "&" else "?"
        val own = ownKey.isNotEmpty()
        return MetaDb.cached("mdb:" + (if (own) "own:" else "") + path, ttlMs) {
            Net.text("https://api.mdblist.com$path${sep}apikey=${URLEncoder.encode(key, "UTF-8")}", "TVHub", 30, "MDBList")
        }
    }

    private fun lists(json: String): List<TraktApi.UserList> {
        val a = try { org.json.JSONArray(json) } catch (_: Exception) { JSONObject(json).optJSONArray("lists") ?: org.json.JSONArray() }
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
            TraktApi.UserList(it.optString("id"), it.optString("name"), it.optInt("items"), "mdblist",
                it.optString("mediatype").takeIf { m -> m.isNotEmpty() && m != "null" }, it.optInt("likes", -1))
        }.filter { it.id.isNotEmpty() && it.id != "null" }
    }

    /** Your own MDBList lists. */
    fun myLists(): List<TraktApi.UserList> = if (ownKey.isEmpty()) emptyList() else lists(api("/lists/user", 3_600_000L))

    /** The most liked public MDBList lists. */
    fun topLists(): List<TraktApi.UserList> = if (key.isEmpty()) emptyList() else lists(api("/lists/top"))

    /** Public MDBList lists whose name matches [q] (a genre, a mood, "best of"). Kept for a day. */
    fun searchLists(q: String): List<TraktApi.UserList> =
        if (key.isEmpty()) emptyList() else lists(api("/lists/search?query=" + URLEncoder.encode(q, "UTF-8")))

    /**
     * A wide, changing pick of public lists for one section: the top lists plus lists found by genre and mood
     * words, only ones made for movies (or shows) with enough titles, mixed differently each day.
     */
    fun variety(show: Boolean, words: List<String>): List<TraktApi.UserList> {
        val day = System.currentTimeMillis() / 86_400_000L
        val pool = ArrayList<TraktApi.UserList>()
        runCatching { pool += topLists() }
        // A few search words a day, not all of them: each search uses the shared key's daily limit.
        // Found lists must be well liked (or, when MDBList doesn't say, big): no obscure one-person lists.
        words.shuffled(java.util.Random(day + if (show) 7 else 3)).take(5).forEach { w ->
            runCatching { pool += searchLists(w).filter { it.likes >= 20 || (it.likes < 0 && it.count >= 40) }.sortedByDescending { it.likes }.take(6) }
        }
        val want = if (show) "show" else "movie"
        return pool.distinctBy { it.id }
            .filter { it.count >= 10 && (it.kind == null || it.kind.startsWith(want)) }
            .shuffled(java.util.Random(day * 31 + if (show) 1 else 0))
    }

    /** Movies and shows on a list, as Trakt-style entries (matched to Plex by IMDb / TMDB / TVDB). */
    fun items(listId: String): List<TraktEntry> {
        val body = api("/lists/$listId/items?limit=300")
        val arr = org.json.JSONArray()
        try { val a = org.json.JSONArray(body); for (i in 0 until a.length()) arr.put(a.get(i)) } catch (_: Exception) {
            val o = JSONObject(body)
            listOf("movies", "shows").forEach { k -> o.optJSONArray(k)?.let { a -> for (i in 0 until a.length()) arr.put(a.get(i)) } }
        }
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { o ->
            fun s(k: String) = o.optString(k).takeIf { it.isNotEmpty() && it != "null" && it != "0" }
            val show = o.optString("mediatype").startsWith("show") || o.optString("mediatype") == "tv"
            val ids = o.optJSONObject("ids")
            val imdb = s("imdb_id") ?: ids?.optString("imdb")?.takeIf { it.startsWith("tt") }
            val tmdb = s("tmdb_id") ?: ids?.optString("tmdb")?.takeIf { it.isNotEmpty() && it != "null" } ?: (if (o.has("ids")) null else s("id"))
            val tvdb = s("tvdb_id") ?: ids?.optString("tvdb")?.takeIf { it.isNotEmpty() && it != "null" }
            val year = o.optInt("release_year", o.optInt("year"))
            TraktEntry(o.optString("title"), listOfNotNull(year.takeIf { it > 0 }?.toString(), if (show) "Show" else "Movie").joinToString(" · "),
                TraktId(o.optString("title"), imdb, tmdb, tvdb, show), poster = imdb?.let { Cinemeta.poster(it) }, year = year)
        }
    }

    fun ratings(imdb: String): List<PlexRating> {
        if (key.isEmpty()) return emptyList()
        // Scores barely move: a week on the device.
        val o = JSONObject(MetaDb.cached("mdb:rate:$imdb", 7 * 86_400_000L) {
            val c = URL("https://mdblist.com/api/?apikey=${URLEncoder.encode(key, "UTF-8")}&i=$imdb").openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.inputStream.bufferedReader().use { it.readText() }
        })
        val arr = o.optJSONArray("ratings") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull { r ->
            val v = r.optDouble("value", -1.0).takeIf { it > 0 } ?: return@mapNotNull null
            when (r.optString("source")) {
                "imdb" -> PlexRating("imdb", v)
                "tomatoes" -> PlexRating("rt", v)
                "popcorn", "audience" -> PlexRating("rt-audience", v)
                "tmdb" -> PlexRating("tmdb", v)
                "metacritic" -> PlexRating("other-mc", v)
                "letterboxd" -> PlexRating("other-lb", v)
                else -> null
            }
        }
    }
}
