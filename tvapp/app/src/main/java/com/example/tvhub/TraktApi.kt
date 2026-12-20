package com.example.tvhub

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** One title from Trakt, with every ID Trakt knows for it, so it can be matched to Plex. */
data class TraktId(
    val title: String,
    val imdb: String?,
    val tmdb: String?,
    val tvdb: String?,
    val isShow: Boolean,
)

/** One line on the Trakt page: a title, a detail line, and the IDs used to find it in Plex. */
data class TraktEntry(val title: String, val subtitle: String, val id: TraktId, val poster: String? = null, val overview: String? = null,
                      val year: Int = 0, val badge: String? = null, val season: Int = 0, val episode: Int = 0, val airs: String? = null,
                      val facts: Facts = Facts())

/** A title's rating (Trakt's 0-10), running time in minutes, genres and age rating, for cards and the billboard. */
data class Facts(val rating: Double = 0.0, val runtime: Int = 0, val genres: List<String> = emptyList(), val cert: String? = null) {
    companion object {
        fun of(o: org.json.JSONObject?): Facts {
            if (o == null) return Facts()
            val g = o.optJSONArray("genres")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
                .filter { it.isNotBlank() }.map { it.split('-').joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercase() } } }
            return Facts(o.optDouble("rating", 0.0).takeIf { !it.isNaN() } ?: 0.0, o.optInt("runtime"), g,
                o.optString("certification").takeIf { it.isNotBlank() && it != "null" })
        }
    }
}

/** Thrown while a sign-in code is still waiting to be entered at trakt.tv/activate. */
class TraktPending : Exception("pending")

/**
 * Trakt client (api.trakt.tv). Public lists need only the app's Client ID; your recommendations,
 * calendar, watchlist, history and scrobbling need you to sign in (device code sign-in, made for TVs).
 */
object TraktApi {
    /** Called when Trakt rejects your sign-in (HTTP 401 on a signed-in request). */
    @Volatile var onUnauthorized: (() -> String?)? = null   // returns a renewed token, or null when you must sign in again
    class Renewed(val token: String) : IOException("Trakt sign-in renewed. Try again.")
    private val authed: MutableSet<HttpURLConnection> = java.util.Collections.synchronizedSet(java.util.Collections.newSetFromMap(java.util.WeakHashMap()))

    private fun failed(c: HttpURLConnection?, code: Int): IOException {
        if (code == 401 && c != null && authed.remove(c)) {
            onUnauthorized?.invoke()?.let { return Renewed(it) }
            return IOException("Your Trakt sign-in has expired. Sign in again in Settings › Trakt.")
        }
        return IOException("Trakt returned HTTP $code")
    }

    data class DeviceCode(val deviceCode: String, val userCode: String, val url: String, val interval: Int, val expiresIn: Int)
    data class Tokens(val access: String, val refresh: String, val expiresAtMs: Long)

    private fun call(clientId: String, path: String, method: String = "GET", body: JSONObject? = null, token: String? = null, readMs: Int = 20_000): HttpURLConnection {
        val c = URL("https://api.trakt.tv$path").openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 15_000
        c.readTimeout = readMs
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("trakt-api-version", "2")
        c.setRequestProperty("trakt-api-key", clientId)
        c.setRequestProperty("User-Agent", "TVHub/2.3")
        if (token != null) { c.setRequestProperty("Authorization", "Bearer $token"); authed += c }
        if (body != null) {
            c.doOutput = true
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        return c
    }

    private fun text(c: HttpURLConnection): String {
        if (c.responseCode !in 200..299) throw failed(c, c.responseCode)
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    // Public lists come from the device database for 6 hours; your own lists are always fresh, with the last copy kept for outages.
    private fun get(clientId: String, path: String, token: String? = null): String =
        if (token == null) MetaDb.cached("trakt:$path", 6 * 3_600_000L) { text(call(clientId, path, token = null)) }
        else MetaDb.fallback("trakt:me:${token.hashCode()}:$path") {
            try { text(call(clientId, path, token = token)) }
            catch (e: Renewed) { text(call(clientId, path, token = e.token)) }   // the saved sign-in was renewed: ask once more
        }

    // --- IDs ---

    private fun idsOf(obj: JSONObject, isShow: Boolean): TraktId? {
        val ids = obj.optJSONObject("ids") ?: return null
        fun id(key: String): String? =
            if (ids.isNull(key)) null else ids.opt(key)?.toString()?.takeIf { it.isNotEmpty() }
        return TraktId(obj.optString("title"), id("imdb"), id("tmdb"), id("tvdb"), isShow)
    }

    /**
     * The ID crosswalk: an IMDb number (from IMDb lists, Cinemeta, ...) to the title's TMDB and TVDB numbers and
     * whether it's a show. IDs never change, so each answer is kept on the device for good (one lookup per title, ever).
     */
    fun idsForImdb(clientId: String, imdb: String): TraktId? {
        val a = JSONArray(MetaDb.cached("ids:imdb:$imdb", 3650L * 86_400_000L) { text(call(clientId, "/search/imdb/$imdb?type=movie,show")) })
        val el = a.optJSONObject(0) ?: return null
        val show = el.optString("type") == "show"
        return idsOf(el.optJSONObject(if (show) "show" else "movie") ?: return null, show)
    }

    /** Pulls the movie or show out of any Trakt list item (wrapped or plain). */
    private fun parseItems(arr: JSONArray, kindHint: String?): List<Pair<JSONObject, TraktId>> {
        val out = ArrayList<Pair<JSONObject, TraktId>>()
        for (i in 0 until arr.length()) {
            val el = arr.optJSONObject(i) ?: continue
            val movie = el.optJSONObject("movie")
            val show = el.optJSONObject("show")
            val id = when {
                movie != null -> idsOf(movie, false)
                show != null -> idsOf(show, true)
                else -> idsOf(el, kindHint == "shows")
            } ?: continue
            out += el to id
        }
        return out
    }

    /** Public lists: trending, popular, watched/weekly, ... */
    fun list(clientId: String, kind: String, list: String, limit: Int = 100, page: Int = 1): List<TraktId> =
        parseItems(JSONArray(get(clientId, "/$kind/$list?limit=$limit&page=$page")), kind).map { it.second }

    // --- sign-in (device code) ---

    // PKCE: a random verifier per sign-in, and its SHA-256 (base64url) as the challenge. Apps set up
    // for PKCE on Trakt have no Client Secret; the device code plus the verifier prove the sign-in.
    fun newVerifier(): String {
        val bytes = ByteArray(48)
        java.security.SecureRandom().nextBytes(bytes)
        return android.util.Base64.encodeToString(bytes, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
    }

    private fun challenge(verifier: String): String {
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return android.util.Base64.encodeToString(hash, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)
    }

    fun deviceCode(clientId: String, verifier: String?): DeviceCode {
        val body = JSONObject().put("client_id", clientId)
        if (verifier != null) body.put("code_challenge", challenge(verifier)).put("code_challenge_method", "S256")
        var c = call(clientId, "/oauth/device/code", "POST", body)
        // Older setups may not accept the PKCE fields here: try again without them.
        if (c.responseCode in 400..499 && verifier != null) c = call(clientId, "/oauth/device/code", "POST", JSONObject().put("client_id", clientId))
        val o = JSONObject(text(c))
        return DeviceCode(
            o.getString("device_code"), o.getString("user_code"),
            o.optString("verification_url", "https://trakt.tv/activate"),
            o.optInt("interval", 5), o.optInt("expires_in", 600),
        )
    }

    /** Returns tokens once the code was entered; throws [TraktPending] while still waiting. [secret] may be empty (PKCE apps). */
    fun pollToken(clientId: String, secret: String, deviceCode: String, verifier: String?): Tokens {
        val body = JSONObject().put("code", deviceCode).put("client_id", clientId)
        if (secret.isNotEmpty()) body.put("client_secret", secret)
        if (verifier != null) body.put("code_verifier", verifier)
        val c = call(clientId, "/oauth/device/token", "POST", body)
        return when (c.responseCode) {
            200 -> tokens(JSONObject(c.inputStream.bufferedReader().use { it.readText() }))
            400, 429 -> throw TraktPending()
            404 -> throw IOException("That sign-in code isn't valid. Start again.")
            409 -> throw IOException("That code was already used.")
            410 -> throw IOException("The code expired. Start again.")
            418 -> throw IOException("Sign-in was declined on trakt.tv.")
            401, 403 -> throw IOException("Trakt refused the sign-in (HTTP ${c.responseCode}). Check the Client ID.")
            else -> throw IOException("Trakt returned HTTP ${c.responseCode}.")
        }
    }

    fun refresh(clientId: String, secret: String, refreshToken: String): Tokens {
        val body = JSONObject()
            .put("refresh_token", refreshToken).put("client_id", clientId)
            .put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob").put("grant_type", "refresh_token")
        if (secret.isNotEmpty()) body.put("client_secret", secret)
        return tokens(JSONObject(text(call(clientId, "/oauth/token", "POST", body))))
    }

    private fun tokens(o: JSONObject): Tokens {
        val created = o.optLong("created_at", System.currentTimeMillis() / 1000)
        return Tokens(o.getString("access_token"), o.optString("refresh_token"), (created + o.optLong("expires_in", 7776000)) * 1000)
    }

    fun username(clientId: String, token: String): String {
        val o = JSONObject(get(clientId, "/users/settings", token))
        val u = o.optJSONObject("user")
        return u?.optString("name")?.ifEmpty { null } ?: u?.optString("username").orEmpty()
    }

    // --- your data ---

    fun recommendations(clientId: String, token: String, kind: String, limit: Int = 50): List<TraktEntry> =
        parseItems(JSONArray(get(clientId, "/recommendations/$kind?limit=$limit&ignore_collected=false", token)), kind)
            .map { (o, id) -> TraktEntry(id.title, listOfNotNull(o.optInt("year").takeIf { it > 0 }?.toString(), if (id.isShow) "Show" else "Movie").joinToString(" · "), id) }

    fun watchlist(clientId: String, token: String, kind: String): List<TraktEntry> =
        parseItems(JSONArray(get(clientId, "/sync/watchlist/$kind?sort=added", token)), kind).map { (el, id) ->
            val obj = el.optJSONObject(if (id.isShow) "show" else "movie") ?: el
            TraktEntry(id.title, listOfNotNull(obj.optInt("year").takeIf { it > 0 }?.toString(), if (id.isShow) "Show" else "Movie").joinToString(" · "), id)
        }

    fun history(clientId: String, token: String, limit: Int = 50): List<TraktEntry> =
        parseItems(JSONArray(get(clientId, "/sync/history?limit=$limit", token)), null).map { (el, id) ->
            val ep = el.optJSONObject("episode")
            val what = if (ep != null) "S${ep.optInt("season")} E${ep.optInt("number")} · ${ep.optString("title")}" else "Movie"
            TraktEntry(id.title, "$what · watched ${el.optString("watched_at").take(10)}", id)
        }

    /** Episodes of shows you follow airing from [start] (yyyy-MM-dd) for [days] days, plus movies releasing. */
    fun calendar(clientId: String, token: String, start: String, days: Int): List<TraktEntry> {
        val shows = parseItems(JSONArray(get(clientId, "/calendars/my/shows/$start/$days", token)), "shows").map { (el, id) ->
            val ep = el.optJSONObject("episode")
            val whenText = el.optString("first_aired").take(16).replace('T', ' ')
            TraktEntry(id.title, "$whenText · S${ep?.optInt("season")} E${ep?.optInt("number")} · ${ep?.optString("title").orEmpty()}", id) to whenText
        }
        val movies = parseItems(JSONArray(get(clientId, "/calendars/my/movies/$start/$days", token)), "movies").map { (el, id) ->
            val whenText = el.optString("released")
            TraktEntry(id.title, "$whenText · Movie release", id) to whenText
        }
        return (shows + movies).sortedBy { it.second }.map { it.first }
    }

    // --- Home hub: titles with pictures, and where you stopped watching ---

    /** A movie or show with its year, overview and poster (when Trakt has one). */
    data class Title(val id: TraktId, val year: Int, val overview: String?, val poster: String?, val facts: Facts = Facts())

    /** Something you paused part-way (movie, or an episode of [id]'s show). */
    data class Playback(
        val id: TraktId,
        val season: Int,
        val episode: Int,
        val episodeTitle: String?,
        val progress: Double,       // 0-100
        val pausedAt: String,       // when paused (or, for Up Next, when you last watched the show)
        val poster: String?,
        val upNext: Boolean = false, // the next episode you haven't watched, not a paused one
        val playbackId: Long = 0,    // Trakt's id for a paused item (to remove it from Continue Watching)
    )

    /** Trakt has no picture: Cinemeta's poster for the IMDb id (free, no key). */
    private fun cinemetaPoster(id: TraktId): String? = id.imdb?.takeIf { it.startsWith("tt") }?.let { Cinemeta.poster(it) }

    /** Trakt image paths come without "https://"; first poster (or other kind) of an object. */
    private fun image(obj: JSONObject?, kind: String = "poster"): String? {
        val arr = obj?.optJSONObject("images")?.optJSONArray(kind) ?: return null
        val s = arr.optString(0).takeIf { it.isNotEmpty() } ?: return null
        return if (s.startsWith("http")) s else "https://$s"
    }

    private fun titles(clientId: String, path: String, kind: String, token: String? = null): List<Title> =
        parseItems(JSONArray(get(clientId, path, token)), kind).map { (el, id) ->
            val obj = el.optJSONObject(if (id.isShow) "show" else "movie") ?: el
            Title(id, obj.optInt("year"), obj.optString("overview").takeIf { it.isNotEmpty() && it != "null" }, image(obj) ?: cinemetaPoster(id), Facts.of(obj))
        }

    /** What people are watching on Trakt right now. kind: movies or shows. */
    fun trending(clientId: String, kind: String, limit: Int = 20): List<Title> =
        titles(clientId, "/$kind/trending?limit=$limit&extended=full,images", kind)

    /** Your personal recommendations. kind: movies or shows. */
    fun recommended(clientId: String, token: String, kind: String, limit: Int = 20): List<Title> =
        titles(clientId, "/recommendations/$kind?limit=$limit&ignore_collected=false&extended=full,images", kind, token)

    /** Movies and episodes you paused, newest first, one per show. */
    fun playback(clientId: String, token: String): List<Playback> {
        val out = parseItems(JSONArray(get(clientId, "/sync/playback?limit=40&extended=images", token)), null).map { (el, id) ->
            val ep = el.optJSONObject("episode")
            val owner = el.optJSONObject(if (id.isShow) "show" else "movie")
            Playback(
                id = id,
                season = ep?.optInt("season") ?: 0,
                episode = ep?.optInt("number") ?: 0,
                episodeTitle = ep?.optString("title")?.takeIf { it.isNotEmpty() && it != "null" },
                progress = el.optDouble("progress", 0.0),
                pausedAt = el.optString("paused_at"),
                poster = image(owner),
                playbackId = el.optLong("id"),
            )
        }
        return out.sortedByDescending { it.pausedAt }
            .distinctBy { (if (it.id.isShow) "s:" else "m:") + (it.id.imdb ?: it.id.tmdb ?: it.id.tvdb ?: it.id.title) }
    }

    /**
     * Trakt's own Continue Watching, as on trakt.tv: its Up Next list of shows you're watching
     * (sync/progress/up_next_nitro, intent=continue) merged with movies you paused, newest first.
     * Paused episodes keep their progress. Returns null if Trakt doesn't answer, so the caller can
     * build the list another way.
     */
    fun continueWatching(clientId: String, token: String): List<Playback>? {
        val arr = try {
            JSONArray(get(clientId, "/sync/progress/up_next_nitro?intent=continue&limit=100&page=1&extended=images", token))
        } catch (_: Exception) {
            return null
        }
        val paused = try { playback(clientId, token) } catch (_: Exception) { emptyList() }
        fun showKey(id: TraktId) = id.imdb ?: id.tmdb ?: id.tvdb ?: id.title
        val shows = (0 until arr.length()).mapNotNull { i ->
            val el = arr.optJSONObject(i) ?: return@mapNotNull null
            val show = el.optJSONObject("show") ?: el
            val id = idsOf(show, true) ?: return@mapNotNull null
            val prog = el.optJSONObject("progress") ?: el
            val next = prog.optJSONObject("next_episode") ?: el.optJSONObject("next_episode") ?: el.optJSONObject("episode")
                ?: return@mapNotNull null
            val season = next.optInt("season")
            val number = next.optInt("number")
            // If you paused this very episode, keep where you stopped.
            val pausedHere = paused.firstOrNull { it.id.isShow && showKey(it.id) == showKey(id) && it.season == season && it.episode == number }
            val time = listOf(prog.optString("last_watched_at"), el.optString("last_watched_at"), el.optString("updated_at"))
                .firstOrNull { it.isNotEmpty() && it != "null" }.orEmpty()
            Playback(
                id = id,
                season = season,
                episode = number,
                episodeTitle = next.optString("title").takeIf { it.isNotEmpty() && it != "null" },
                progress = pausedHere?.progress ?: 0.0,
                pausedAt = maxOf(time, pausedHere?.pausedAt.orEmpty()),
                poster = image(show),
                upNext = pausedHere == null,
            )
        }
        // Trakt answered with something this app can't read: build the list the other way.
        if (arr.length() > 0 && shows.isEmpty()) return null
        val listed = shows.map { showKey(it.id) }.toSet()
        // Movies you paused, plus any paused episode of a show the Up Next list didn't include.
        val extra = paused.filter { !it.id.isShow || showKey(it.id) !in listed }
        return (shows + extra).sortedByDescending { it.pausedAt }
    }

    /**
     * Up Next, like Trakt's own: for the shows you watched most recently, the next aired episode you
     * haven't seen. Finished shows and shows you hid from progress on trakt.tv are left out.
     */
    fun upNext(clientId: String, token: String, maxShows: Int = 20): List<Playback> {
        val hidden = try {
            val a = JSONArray(get(clientId, "/users/hidden/progress_watched?type=show&limit=200", token))
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optJSONObject("show")?.optJSONObject("ids")?.optInt("trakt") }.toSet()
        } catch (_: Exception) {
            emptySet()
        }
        val watched = JSONArray(get(clientId, "/sync/watched/shows?extended=noseasons,images", token))
        val shows = (0 until watched.length()).mapNotNull { watched.optJSONObject(it) }
            .filter { (it.optJSONObject("show")?.optJSONObject("ids")?.optInt("trakt") ?: 0) !in hidden }
            .sortedByDescending { it.optString("last_watched_at") }
            .take(maxShows)
        // One progress call per show, a few at a time.
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val tasks = shows.map { el ->
                java.util.concurrent.Callable<Playback?> {
                    val show = el.optJSONObject("show") ?: return@Callable null
                    val id = idsOf(show, true) ?: return@Callable null
                    val traktId = show.optJSONObject("ids")?.optInt("trakt") ?: return@Callable null
                    val prog = try {
                        JSONObject(get(clientId, "/shows/$traktId/progress/watched?hidden=false&specials=false&count_specials=false", token))
                    } catch (_: Exception) {
                        return@Callable null
                    }
                    val next = prog.optJSONObject("next_episode") ?: return@Callable null
                    Playback(
                        id = id,
                        season = next.optInt("season"),
                        episode = next.optInt("number"),
                        episodeTitle = next.optString("title").takeIf { it.isNotEmpty() && it != "null" },
                        progress = 0.0,
                        pausedAt = el.optString("last_watched_at"),
                        poster = image(show),
                        upNext = true,
                    )
                }
            }
            return pool.invokeAll(tasks).mapNotNull { f -> try { f.get() } catch (_: Exception) { null } }
        } finally {
            pool.shutdown()
        }
    }

    // --- Every public list, for Home's Movies / TV Shows / 4K / Spanish sections ---

    /** A Trakt list a section can show. [path] is e.g. "trending", "watched/weekly", "boxoffice". */
    data class ListSpec(val path: String, val label: String, val moviesOnly: Boolean = false)

    val PUBLIC_LISTS = listOf(
        ListSpec("trending", "Trending Today"),
        ListSpec("popular", "Popular"),
        ListSpec("watched/weekly", "Most Watched This Week"),
        ListSpec("played/weekly", "Most Played This Week"),
        ListSpec("collected/weekly", "Most Collected This Week"),
        ListSpec("favorited/weekly", "Most Favorited This Week"),
        ListSpec("watched/all", "Most Watched of All Time"),
        ListSpec("boxoffice", "Box Office This Weekend", moviesOnly = true),
    )

    /** kind: movies or shows. */
    fun publicList(clientId: String, kind: String, path: String, limit: Int = 100, page: Int = 1, network: String? = null): List<Title> {
        val lim = if (path == "boxoffice") "" else "limit=$limit&page=$page&"
        val net = network?.let { "&networks=" + java.net.URLEncoder.encode(it, "UTF-8") }.orEmpty()
        return titles(clientId, "/$kind/$path?${lim}extended=full,images$net", kind)
    }

    /** Movie studios to filter movie libraries by (as Plex names them). */
    val STUDIOS = listOf("Marvel Studios", "Walt Disney Pictures", "Pixar", "Lucasfilm", "Warner Bros. Pictures", "DC Studios",
        "Universal Pictures", "Paramount Pictures", "Columbia Pictures", "Sony Pictures Animation", "20th Century Studios",
        "Lionsgate", "A24", "Neon", "Blumhouse Productions", "Legendary Pictures", "New Line Cinema", "DreamWorks Animation",
        "Illumination", "Studio Ghibli", "Netflix", "Amazon MGM Studios", "Apple Studios", "Focus Features", "Searchlight Pictures",
        "Metro-Goldwyn-Mayer", "Miramax", "Summit Entertainment", "Toho")

    /** TV networks you can filter shows by (Trakt's names). */
    val NETWORKS = listOf("Netflix", "HBO", "Max", "Disney+", "Prime Video", "Apple TV+", "Hulu", "Paramount+", "Peacock",
        "ABC", "CBS", "NBC", "FOX", "The CW", "AMC", "FX", "Showtime", "Starz", "Adult Swim", "Comedy Central",
        "Cartoon Network", "Nickelodeon", "Disney Channel", "Disney XD", "PBS", "HGTV", "Food Network", "Discovery", "History",
        "National Geographic", "Bravo", "TLC", "A&E", "USA Network", "TNT", "TBS", "Syfy", "BBC One", "BBC Two", "ITV", "Crunchyroll",
        "Telemundo", "Univision")

    // --- Signed-in lists ---

    fun watchlistTitles(clientId: String, token: String, kind: String): List<Title> =
        titles(clientId, "/sync/watchlist/$kind/added?extended=full,images", kind, token)

    fun favorites(clientId: String, token: String, kind: String): List<Title> =
        titles(clientId, "/users/me/favorites/$kind?extended=full,images", kind, token)

    fun collection(clientId: String, token: String, kind: String): List<Title> =
        titles(clientId, "/sync/collection/$kind?extended=full,images", kind, token)

    /** Titles you rated 4 or less (for AI picks: "avoid what's like these"), as IDs. */
    fun ratedLow(clientId: String, token: String, kind: String): List<TraktId> =
        parseItems(JSONArray(get(clientId, "/sync/ratings/$kind", token)), kind).filter { it.first.optInt("rating") in 1..4 }.map { it.second }

    /** Shows you dropped (hidden from progress) on Trakt, as IDs. */
    fun droppedShows(clientId: String, token: String): List<TraktId> =
        parseItems(JSONArray(get(clientId, "/users/hidden/progress_watched?type=show&limit=500", token)), "shows").map { it.second }

    /** Titles you rated 8 or more, best first. */
    fun ratedHigh(clientId: String, token: String, kind: String): List<Title> =
        parseItems(JSONArray(get(clientId, "/sync/ratings/$kind?extended=full,images", token)), kind)
            .filter { it.first.optInt("rating") >= 8 }
            .sortedByDescending { it.first.optInt("rating") }
            .map { (el, id) ->
                val obj = el.optJSONObject(if (id.isShow) "show" else "movie") ?: el
                Title(id, obj.optInt("year"), obj.optString("overview").takeIf { it.isNotEmpty() && it != "null" }, image(obj) ?: cinemetaPoster(id), Facts.of(obj))
            }

    data class UserList(val id: String, val name: String, val count: Int, val owner: String? = null, val kind: String? = null, val likes: Int = -1)

    /** Your own lists, plus lists you liked. */
    fun myLists(clientId: String, token: String): List<UserList> {
        val out = ArrayList<UserList>()
        val own = JSONArray(get(clientId, "/users/me/lists", token))
        for (i in 0 until own.length()) {
            val o = own.optJSONObject(i) ?: continue
            out += UserList(o.optJSONObject("ids")?.optString("trakt").orEmpty(), o.optString("name"), o.optInt("item_count"))
        }
        try {
            val liked = JSONArray(get(clientId, "/users/likes/lists?limit=50", token))
            for (i in 0 until liked.length()) {
                val o = liked.optJSONObject(i)?.optJSONObject("list") ?: continue
                out += UserList(o.optJSONObject("ids")?.optString("trakt").orEmpty(), o.optString("name"), o.optInt("item_count"))
            }
        } catch (_: Exception) {
        }
        return out.filter { it.id.isNotEmpty() }
    }

    /** Movies and shows on a list (episodes and people are skipped). */
    fun listItems(clientId: String, token: String?, listId: String): List<Title> =
        titles(clientId, "/lists/$listId/items/movie,show?extended=full,images", "movies", token)

    /** Someone's public list by username and slug (from a trakt.tv/users/NAME/lists/SLUG link); with [whole], their watchlist or collection. */
    fun userListItems(clientId: String, token: String?, user: String, slug: String, whole: Boolean = false): List<Title> {
        val u = java.net.URLEncoder.encode(user, "UTF-8")
        return if (whole) listOf("movies", "shows").flatMap { k -> runCatching { titles(clientId, "/users/$u/$slug/$k?extended=full,images", k, token) }.getOrDefault(emptyList()) }
        else titles(clientId, "/users/$u/lists/${java.net.URLEncoder.encode(slug, "UTF-8")}/items/movie,show?extended=full,images", "movies", token)
    }

    /** Popular lists other people made (public). */
    fun popularLists(clientId: String, limit: Int = 20): List<UserList> {
        val a = JSONArray(get(clientId, "/lists/popular?limit=$limit"))
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optJSONObject("list") }.map {
            UserList(it.optJSONObject("ids")?.optString("trakt").orEmpty(), it.optString("name"), it.optInt("item_count"))
        }.filter { it.id.isNotEmpty() && it.count > 0 }
    }

    // --- One title ---

    /** Titles like this one. kind: movies or shows. */
    fun related(clientId: String, kind: String, imdb: String, limit: Int = 30): List<Title> =
        titles(clientId, "/$kind/$imdb/related?limit=$limit&extended=full,images", kind)

    data class Rating(val rating: Double, val votes: Int)

    fun rating(clientId: String, kind: String, imdb: String): Rating {
        val o = JSONObject(get(clientId, "/$kind/$imdb/ratings"))
        return Rating(o.optDouble("rating", 0.0), o.optInt("votes"))
    }

    /**
     * A movie's or show's story in [lang] (two letters) from Trakt's translations (no AI), or null when there's none.
     * Spanish prefers Latin America: Mexico, then any other country, then Spain.
     */
    fun overviewIn(clientId: String, kind: String, imdb: String, lang: String): String? {
        val arr = JSONArray(get(clientId, "/$kind/$imdb/translations/$lang"))
        val all = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            .filter { !it.isNull("overview") && it.optString("overview").isNotBlank() }
        fun country(o: JSONObject) = if (o.isNull("country")) "" else o.optString("country").lowercase()
        val pick = if (lang == "es") all.firstOrNull { country(it) == "mx" } ?: all.firstOrNull { country(it) != "es" } ?: all.firstOrNull()
            else all.firstOrNull()
        return pick?.optString("overview")?.trim()
    }

    /** IDs body for sync calls: {"movies":[{"ids":{...}}]} or {"shows":[...]}. */
    private fun syncBody(id: TraktId, extra: JSONObject.() -> Unit = {}): JSONObject {
        val ids = JSONObject()
        id.imdb?.let { ids.put("imdb", it) }
        id.tmdb?.toIntOrNull()?.let { ids.put("tmdb", it) }
        id.tvdb?.toIntOrNull()?.let { ids.put("tvdb", it) }
        val item = JSONObject().put("ids", ids).apply(extra)
        return JSONObject().put(if (id.isShow) "shows" else "movies", JSONArray().put(item))
    }

    /** POSTs [body]; waits and retries when Trakt says slow down (429, allowed about 1 write a second) or has a hiccup (5xx). */
    /** Like send, but returns Trakt's answer (what it added and what it couldn't find). */
    private fun sendRead(clientId: String, token0: String, path: String, body: JSONObject): JSONObject {
        var tries = 0
        var token = token0; var renewed = false
        while (true) {
            val c = runCatching { call(clientId, path, "POST", body, token, readMs = 90_000) }.getOrNull()
            val code = runCatching { c?.responseCode }.getOrNull() ?: -1
            if (code in 200..299) return runCatching { JSONObject(c!!.inputStream.bufferedReader().use { it.readText() }) }.getOrDefault(JSONObject())
            if ((code == 429 || code >= 500 || code == -1) && tries++ < 5) {
                val wait = c?.getHeaderField("Retry-After")?.toLongOrNull()?.coerceIn(1, 60) ?: (2L shl tries)
                Thread.sleep(wait * 1000); continue
            }
            val e = failed(c, code)
            // The saved sign-in was renewed: send it once more with the new one instead of failing the change.
            if (e is Renewed && !renewed) { renewed = true; token = e.token; continue }
            throw e
        }
    }

    private fun send(clientId: String, token0: String, path: String, body: JSONObject) {
        var tries = 0
        var token = token0; var renewed = false
        while (true) {
            val c = call(clientId, path, "POST", body, token)
            val code = c.responseCode
            if (code in 200..299) return
            if ((code == 429 || code >= 500) && tries++ < 5) {
                val wait = c.getHeaderField("Retry-After")?.toLongOrNull()?.coerceIn(1, 60) ?: (2L shl tries)
                Thread.sleep(wait * 1000); continue
            }
            val e = failed(c, code)
            if (e is Renewed && !renewed) { renewed = true; token = e.token; continue }
            throw e
        }
    }

    /** Whether a show is hidden from progress on trakt.tv (dropped). */
    fun isHidden(clientId: String, token: String, id: TraktId): Boolean {
        val a = JSONArray(get(clientId, "/users/hidden/progress_watched?type=show&limit=500", token))
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optJSONObject("show")?.optJSONObject("ids") }.any { o ->
            (id.imdb != null && o.optString("imdb") == id.imdb) || (id.tmdb != null && o.optInt("tmdb").toString() == id.tmdb)
        }
    }

    fun setWatchlist(clientId: String, token: String, id: TraktId, add: Boolean) =
        send(clientId, token, if (add) "/sync/watchlist" else "/sync/watchlist/remove", syncBody(id))

    /** Your Trakt collection: what you own. Shows in it count as "your shows" (Calendar, Up Next). */
    fun setCollection(clientId: String, token: String, id: TraktId, add: Boolean) =
        send(clientId, token, if (add) "/sync/collection" else "/sync/collection/remove", syncBody(id))

    /** IMDb numbers of everything in your collection (so pages know whether a title is in it). */
    fun collectionKeys(clientId: String, token: String): Set<String> =
        (parseItems(JSONArray(get(clientId, "/sync/collection/movies", token)), "movies") +
            parseItems(JSONArray(get(clientId, "/sync/collection/shows", token)), "shows")).mapNotNull { it.second.imdb }.toSet()

    fun setFavorite(clientId: String, token: String, id: TraktId, add: Boolean) =
        send(clientId, token, if (add) "/sync/favorites" else "/sync/favorites/remove", syncBody(id))

    /** Marks a movie (or a whole show) watched now. */
    fun markWatched(clientId: String, token: String, id: TraktId) =
        send(clientId, token, "/sync/history", syncBody(id))

    /** rating 1-10, or 0 to remove. */
    fun rate(clientId: String, token: String, id: TraktId, rating: Int) =
        if (rating == 0) send(clientId, token, "/sync/ratings/remove", syncBody(id))
        else send(clientId, token, "/sync/ratings", syncBody(id) { put("rating", rating) })

    /** Your watchlist IMDb/TMDB keys, so detail pages know whether a title is on it. */
    fun watchlistKeys(clientId: String, token: String): Set<String> =
        (parseItems(JSONArray(get(clientId, "/sync/watchlist/movies", token)), "movies") +
            parseItems(JSONArray(get(clientId, "/sync/watchlist/shows", token)), "shows"))
            .flatMap { listOfNotNull(it.second.imdb, it.second.tmdb?.let { t -> "tmdb:$t" }) }.toSet()

    // --- TV calendar ---

    /** An episode airing soon for a show you follow. */
    data class Airing(val show: TraktId, val season: Int, val episode: Int, val episodeTitle: String?, val airsAt: String, val poster: String?)

    fun myShowsAiring(clientId: String, token: String, start: String, days: Int): List<Airing> {
        val a = JSONArray(get(clientId, "/calendars/my/shows/$start/$days?extended=images", token))
        return parseItems(a, "shows").map { (el, id) ->
            val ep = el.optJSONObject("episode")
            Airing(id, ep?.optInt("season") ?: 0, ep?.optInt("number") ?: 0,
                ep?.optString("title")?.takeIf { it.isNotEmpty() && it != "null" },
                el.optString("first_aired"), image(el.optJSONObject("show")))
        }.sortedBy { it.airsAt }
    }

    /** Your airing calendar, only shows in your Watchlist or Collection (hidden shows left out). */
    fun trackedAiring(clientId: String, token: String, start: String, days: Int): List<Airing> {
        val (keep, hide) = trackedShows(clientId, token)
        return myShowsAiring(clientId, token, start, days).filter { a -> val k = keysOf(a.show); k.any { it in keep } && k.none { it in hide } }
    }

    /** Poster (and whether it's a movie) for a title seen in the TV guide, by name. */
    fun lookupArtwork(clientId: String, title: String): String? {
        val q = java.net.URLEncoder.encode(title, "UTF-8")
        val a = JSONArray(get(clientId, "/search/show,movie?query=$q&limit=3&extended=images"))
        val norm = title.lowercase().filter { it.isLetterOrDigit() }
        for (i in 0 until a.length()) {
            val el = a.optJSONObject(i) ?: continue
            val obj = el.optJSONObject("show") ?: el.optJSONObject("movie") ?: continue
            if (obj.optString("title").lowercase().filter { it.isLetterOrDigit() } != norm) continue
            return image(obj) ?: image(obj, "fanart")
        }
        return null
    }

    // --- search (used to match Live TV programmes) ---

    data class Match(val traktId: Int, val title: String, val year: Int)

    /** type: "show" or "movie". */
    fun search(clientId: String, type: String, query: String): List<Match> {
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        val a = JSONArray(get(clientId, "/search/$type?query=$q&limit=10"))
        return (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i).optJSONObject(type) ?: return@mapNotNull null
            val id = o.optJSONObject("ids")?.optInt("trakt") ?: 0
            if (id == 0) null else Match(id, o.optString("title"), o.optInt("year"))
        }
    }

    // --- More lists: new and upcoming episodes, coming soon, genres, list discovery ---

    private fun day(offsetDays: Int): String =
        java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date(System.currentTimeMillis() + offsetDays * 86_400_000L))

    private fun niceDate(iso: String): String = try {
        val inFmt = java.text.SimpleDateFormat(if (iso.length > 10) "yyyy-MM-dd'T'HH:mm" else "yyyy-MM-dd", java.util.Locale.US)
        if (iso.length > 10) inFmt.timeZone = java.util.TimeZone.getTimeZone("UTC")
        val d = inFmt.parse(iso.take(if (iso.length > 10) 16 else 10)) ?: throw IllegalArgumentException()
        java.text.SimpleDateFormat(if (iso.length > 10) "EEE, MMM d · h:mm a" else "EEE, MMM d", java.util.Locale.getDefault()).format(d)
    } catch (_: Exception) { iso.take(10) }

    private fun obj(el: JSONObject, id: TraktId) = el.optJSONObject(if (id.isShow) "show" else "movie") ?: el

    private fun entry(el: JSONObject, id: TraktId, subtitle: String? = null, badge: String? = null): TraktEntry {
        val o = obj(el, id)
        val year = o.optInt("year")
        return TraktEntry(id.title, subtitle ?: listOfNotNull(year.takeIf { it > 0 }?.toString(), if (id.isShow) "Show" else "Movie").joinToString(" · "),
            id, image(o) ?: cinemetaPoster(id), o.optString("overview").takeIf { it.isNotEmpty() && it != "null" }, year, badge, facts = Facts.of(o))
    }

    // --- Which shows count as "yours" for New Episodes: on your Watchlist or in your Collection, not hidden ---

    private fun keysOf(id: TraktId): List<String> = listOfNotNull(id.imdb?.let { "i:$it" }, id.tmdb?.let { "t:$it" }, id.tvdb?.let { "v:$it" })
    @Volatile private var tracked: Pair<Long, Pair<Set<String>, Set<String>>>? = null
    /** Forgets the saved Watchlist / Collection / hidden shows (after you add, drop or hide one). */
    fun forgetTracked() { tracked = null }

    /**
     * (shows on your Watchlist or in your Collection, shows hidden from progress or from the calendar), as ID keys.
     * Kept 10 minutes. Shows you only watched once (or that only came from Plex history) aren't in the first set.
     */
    fun trackedShows(clientId: String, token: String): Pair<Set<String>, Set<String>> {
        tracked?.let { (at, v) -> if (System.currentTimeMillis() - at < 600_000L) return v }
        fun ids(path: String) = runCatching { parseItems(JSONArray(get(clientId, path, token)), "shows").flatMap { keysOf(it.second) } }.getOrDefault(emptyList())
        val keep = (ids("/sync/watchlist/shows") + ids("/sync/collection/shows")).toSet()
        val hide = (ids("/users/hidden/progress_watched?type=show&limit=1000") + ids("/users/hidden/calendar?type=show&limit=1000")).toSet()
        return (keep to hide).also { tracked = System.currentTimeMillis() to it }
    }

    private fun episodeEntries(path: String, token: String, clientId: String, past: Boolean): List<TraktEntry> {
        val (keep, hide) = trackedShows(clientId, token)
        return parseItems(JSONArray(get(clientId, path, token)), "shows")
            .filter { (_, id) -> val k = keysOf(id); k.any { it in keep } && k.none { it in hide } }
            .map { (el, id) ->
            val ep = el.optJSONObject("episode")
            val aired = el.optString("first_aired")
            val code = "S${ep?.optInt("season")} E${ep?.optInt("number")}"
            val epTitle = ep?.optString("title")?.takeIf { it.isNotEmpty() && it != "null" }
            entry(el, id, listOfNotNull(code, epTitle, niceDate(aired)).joinToString(" · "),
                badge = if (past) "NEW" else niceDate(aired).substringBefore(" ·"))
                .copy(season = ep?.optInt("season") ?: 0, episode = ep?.optInt("number") ?: 0, airs = aired) to aired
        }.let { l ->
            val now = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date())
            if (past) l.filter { it.second < now }.sortedByDescending { it.second } else l.filter { it.second >= now }.sortedBy { it.second }
        }.map { it.first }
    }

    /** Episodes of your shows that aired in the last [days] days, newest first. */
    fun newEpisodes(clientId: String, token: String, days: Int = 10): List<TraktEntry> =
        episodeEntries("/calendars/my/shows/${day(-days)}/${days + 1}?extended=full,images", token, clientId, past = true)

    /** Episodes of your shows airing in the next [days] days, soonest first. */
    fun upcomingEpisodes(clientId: String, token: String, days: Int = 30): List<TraktEntry> =
        episodeEntries("/calendars/my/shows/${day(0)}/$days?extended=full,images", token, clientId, past = false)

    /** Movies coming out soon: the ones you follow, then the most anticipated on Trakt. */
    fun comingSoon(clientId: String, token: String?): List<TraktEntry> {
        val mine = if (token == null) emptyList() else try {
            parseItems(JSONArray(get(clientId, "/calendars/my/movies/${day(0)}/90?extended=full,images", token)), "movies").map { (el, id) ->
                entry(el, id, "Out ${niceDate(el.optString("released"))}", badge = niceDate(el.optString("released")))
            }
        } catch (_: Exception) { emptyList() }
        val premieres = try {
            parseItems(JSONArray(get(clientId, "/calendars/all/movies/${day(0)}/30?extended=full,images", token)), "movies")
                .filter { obj(it.first, it.second).optInt("votes") > 0 || obj(it.first, it.second).optJSONObject("images") != null }
                .take(60).map { (el, id) -> entry(el, id, "Out ${niceDate(el.optString("released"))}", badge = niceDate(el.optString("released"))) }
        } catch (_: Exception) { emptyList() }
        val anticipated = parseItems(JSONArray(get(clientId, "/movies/anticipated?limit=60&extended=full,images")), "movies").map { (el, id) ->
            val o = obj(el, id)
            entry(el, id, listOfNotNull(o.optString("released").takeIf { it.length >= 10 }?.let { "Out ${niceDate(it)}" } ?: "Coming soon",
                "${el.optInt("list_count")} lists").joinToString(" · "), badge = "SOON")
        }
        return (mine + anticipated + premieres).distinctBy { it.id.imdb ?: it.id.tmdb ?: it.title }
    }

    /** Shows premiering soon (new shows and new seasons). */
    fun newShows(clientId: String): List<TraktEntry> =
        parseItems(JSONArray(get(clientId, "/calendars/all/shows/premieres/${day(0)}/30?extended=full,images")), "shows").map { (el, id) ->
            val ep = el.optJSONObject("episode")
            entry(el, id, "Season ${ep?.optInt("season")} · ${niceDate(el.optString("first_aired"))}",
                badge = if (ep?.optInt("season") == 1) "NEW SHOW" else "NEW SEASON")
        }.distinctBy { it.id.imdb ?: it.id.tmdb ?: it.title }.take(60)

    val GENRES = listOf("action" to "Action", "adventure" to "Adventure", "animation" to "Animation", "anime" to "Anime",
        "comedy" to "Comedy", "crime" to "Crime", "documentary" to "Documentary", "drama" to "Drama", "family" to "Family",
        "fantasy" to "Fantasy", "history" to "History", "holiday" to "Holiday", "horror" to "Horror", "music" to "Music",
        "musical" to "Musical", "mystery" to "Mystery", "reality" to "Reality", "romance" to "Romance",
        "science-fiction" to "Sci-Fi", "sporting-event" to "Sports", "superhero" to "Superhero", "suspense" to "Suspense",
        "thriller" to "Thriller", "war" to "War", "western" to "Western")
    val DECADES = listOf("2020-2029" to "2020s", "2010-2019" to "2010s", "2000-2009" to "2000s", "1990-1999" to "90s",
        "1980-1989" to "80s", "1970-1979" to "70s", "1960-1969" to "60s", "1950-1959" to "50s")

    /** Popular titles by genre and/or decade. kind: movies or shows; sort: popular, trending, watched/weekly, ... */
    fun browse(clientId: String, kind: String, genre: String?, years: String?, sort: String = "popular", limit: Int = 60, extra: String? = null, page: Int = 1): List<TraktEntry> {
        val q = listOfNotNull(genre?.let { "genres=$it" }, years?.let { "years=$it" }, extra, "limit=$limit", "page=$page", "extended=full,images").joinToString("&")
        return parseItems(JSONArray(get(clientId, "/$kind/$sort?$q")), kind).map { (el, id) -> entry(el, id) }
    }

    private fun userLists(a: JSONArray): List<UserList> =
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { el -> el.optJSONObject("list") ?: el } }.map {
            UserList(it.optJSONObject("ids")?.optString("trakt").orEmpty(), it.optString("name"), it.optInt("item_count"),
                it.optJSONObject("user")?.optString("username"))
        }.filter { it.id.isNotEmpty() && it.count > 0 }

    /** Lists people are liking right now. */
    fun trendingLists(clientId: String, limit: Int = 30): List<UserList> = userLists(JSONArray(get(clientId, "/lists/trending?limit=$limit")))

    /** Searches every public Trakt list by name. */
    fun searchLists(clientId: String, query: String): List<UserList> =
        userLists(JSONArray(get(clientId, "/search/list?query=${java.net.URLEncoder.encode(query, "UTF-8")}&limit=40")))

    /** Searches movies and shows (with posters), for the Trakt page. */
    fun searchTitles(clientId: String, query: String): List<TraktEntry> =
        parseItems(JSONArray(get(clientId, "/search/movie,show?query=${java.net.URLEncoder.encode(query, "UTF-8")}&limit=40&extended=full,images")), null)
            .map { (el, id) -> entry(el, id) }

    /** Signed-in lists as entries with posters (watchlist, collection, favorites, recommendations...). */
    fun entries(clientId: String, path: String, kind: String, token: String?): List<TraktEntry> =
        parseItems(JSONArray(get(clientId, path, token)), kind).map { (el, id) -> entry(el, id) }

    /** Your watch history with posters; [TraktEntry.badge] holds the history id (for removing one play). */
    fun historyEntries(clientId: String, token: String, limit: Int = 100): List<TraktEntry> =
        parseItems(JSONArray(get(clientId, "/sync/history?limit=$limit&extended=full,images", token)), null).map { (el, id) ->
            val ep = el.optJSONObject("episode")
            val what = if (ep != null) "S${ep.optInt("season")} E${ep.optInt("number")} · ${ep.optString("title")}" else "Movie"
            entry(el, id, "$what · ${niceDate(el.optString("watched_at"))}")
        }

    // --- Two-way watched sync with Plex (like PlexTraktSync) ---

    /** Movies you've watched on Trakt. */
    fun watchedMovies(clientId: String, token: String): List<TraktId> =
        parseItems(JSONArray(get(clientId, "/sync/watched/movies", token)), "movies").map { it.second }

    /** Shows you've watched on Trakt, with every watched (season, episode). */
    fun watchedShows(clientId: String, token: String): List<Pair<TraktId, Set<Pair<Int, Int>>>> =
        parseItems(JSONArray(get(clientId, "/sync/watched/shows", token)), "shows").map { (el, id) ->
            val eps = HashSet<Pair<Int, Int>>()
            el.optJSONArray("seasons")?.let { ss -> for (i in 0 until ss.length()) {
                val s = ss.getJSONObject(i); val n = s.optInt("number")
                s.optJSONArray("episodes")?.let { es -> for (j in 0 until es.length()) eps += n to es.getJSONObject(j).optInt("number") }
            } }
            id to eps
        }

    private fun idsJson(id: TraktId): JSONObject = JSONObject().apply {
        id.imdb?.let { put("imdb", it) }; id.tmdb?.toIntOrNull()?.let { put("tmdb", it) }; id.tvdb?.toIntOrNull()?.let { put("tvdb", it) }
    }

    /** Adds plays to your Trakt history: movies, and episodes of shows. */
    /** Adds movies and episodes to your Trakt collection (what you own: downloads and recordings). */
    fun addCollection(clientId: String, token: String, movies: List<TraktId>, shows: Map<TraktId, Set<Pair<Int, Int>>>) = addTo("/sync/collection", clientId, token, movies, shows)

    fun addHistory(clientId: String, token: String, movies: List<TraktId>, shows: Map<TraktId, Set<Pair<Int, Int>>>) = addTo("/sync/history", clientId, token, movies, shows)

    /** A play to add to your Trakt history, with when it happened (seconds since 1970; 0 = unknown, Trakt uses its release date). */
    data class Play(val season: Int, val episode: Int, val at: Long)

    private fun iso(at: Long): String {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.000'Z'", java.util.Locale.US); f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        return f.format(java.util.Date(at * 1000))
    }

    /**
     * Adds plays with their real watch dates (watched_at), so old Plex history lands on the right days instead of today.
     * Sent in batches of 100 titles.
     */
    data class HistoryResult(val movies: Int, val episodes: Int, val notFound: Int, val failed: Int)

    fun addHistoryDated(clientId: String, token: String, movies: List<Pair<TraktId, Long>>, shows: Map<TraktId, List<Play>>,
                        progress: (Int, Int) -> Unit = { _, _ -> }): HistoryResult {
        var m = 0; var e = 0; var nf = 0; var failed = 0
        // Batches of about 250 plays: big enough to be quick, small enough that Trakt answers before timing out.
        val batches = ArrayList<JSONObject>()
        movies.chunked(250).forEach { chunk ->
            batches += JSONObject().put("movies", JSONArray(chunk.map { (id, at) ->
                JSONObject().put("ids", idsJson(id)).put("watched_at", if (at > 0) iso(at) else "released")
            }))
        }
        var cur = JSONArray(); var size = 0
        fun flush() { if (cur.length() > 0) batches += JSONObject().put("shows", cur); cur = JSONArray(); size = 0 }
        for ((show, plays) in shows) {
            for (part in plays.chunked(250)) {
                if (size + part.size > 250) flush()
                cur.put(JSONObject().put("ids", idsJson(show)).put("seasons", JSONArray(part.groupBy { it.season }.map { (sn, list) ->
                    JSONObject().put("number", sn).put("episodes", JSONArray(list.map {
                        JSONObject().put("number", it.episode).put("watched_at", if (it.at > 0) iso(it.at) else "released")
                    }))
                })))
                size += part.size
            }
        }
        flush()
        batches.forEachIndexed { i, body ->
            progress(i + 1, batches.size)
            val res = runCatching { sendRead(clientId, token, "/sync/history", body) }.getOrNull()
            if (res == null) failed++ else {
                res.optJSONObject("added")?.let { m += it.optInt("movies"); e += it.optInt("episodes") }
                res.optJSONObject("not_found")?.let { o -> nf += (o.optJSONArray("movies")?.length() ?: 0) + (o.optJSONArray("shows")?.length() ?: 0) + (o.optJSONArray("episodes")?.length() ?: 0) }
            }
            Thread.sleep(1100)   // Trakt allows about one write a second
        }
        return HistoryResult(m, e, nf, failed)
    }

    private fun addTo(path: String, clientId: String, token: String, movies: List<TraktId>, shows: Map<TraktId, Set<Pair<Int, Int>>>) {
        movies.chunked(200).forEach { chunk ->
            send(clientId, token, path, JSONObject().put("movies", JSONArray(chunk.map { JSONObject().put("ids", idsJson(it)) })))
        }
        shows.entries.chunked(30).forEach { chunk ->
            val arr = JSONArray(chunk.map { (show, eps) ->
                JSONObject().put("ids", idsJson(show)).put("seasons", JSONArray(eps.groupBy { it.first }.map { (s, list) ->
                    JSONObject().put("number", s).put("episodes", JSONArray(list.map { JSONObject().put("number", it.second) }))
                }))
            })
            send(clientId, token, path, JSONObject().put("shows", arr))
        }
    }

    // --- Changing your Trakt data ---

    private fun delete(clientId: String, token: String, path: String) {
        val c = call(clientId, path, "DELETE", null, token)
        if (c.responseCode in 200..299) return
        val e = failed(c, c.responseCode)
        if (e !is Renewed) throw e
        val c2 = call(clientId, path, "DELETE", null, e.token)
        if (c2.responseCode !in 200..299) throw failed(c2, c2.responseCode)
    }

    /** Only the lists you made (the ones you can add to). */
    fun ownLists(clientId: String, token: String): List<UserList> {
        val a = JSONArray(get(clientId, "/users/me/lists", token))
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
            UserList(it.optJSONObject("ids")?.optString("trakt").orEmpty(), it.optString("name"), it.optInt("item_count"), "me")
        }.filter { it.id.isNotEmpty() }
    }

    fun createList(clientId: String, token: String, name: String): UserList {
        val c = call(clientId, "/users/me/lists", "POST", JSONObject().put("name", name).put("privacy", "private"), token)
        val o = JSONObject(text(c))
        return UserList(o.optJSONObject("ids")?.optString("trakt").orEmpty(), o.optString("name"), 0, "me")
    }

    fun addToList(clientId: String, token: String, listId: String, id: TraktId) =
        send(clientId, token, "/users/me/lists/$listId/items", syncBody(id))

    /** Adds many titles to one of your lists at once. */
    fun addManyToList(clientId: String, token: String, listId: String, ids: List<TraktId>) {
        ids.chunked(100).forEach { chunk ->
            val movies = JSONArray(chunk.filter { !it.isShow }.map { JSONObject().put("ids", idsJson(it)) })
            val shows = JSONArray(chunk.filter { it.isShow }.map { JSONObject().put("ids", idsJson(it)) })
            send(clientId, token, "/users/me/lists/$listId/items", JSONObject().put("movies", movies).put("shows", shows))
        }
    }

    fun removeFromList(clientId: String, token: String, listId: String, id: TraktId) =
        send(clientId, token, "/users/me/lists/$listId/items/remove", syncBody(id))

    /** Removes every play of a movie or show from your history ("unwatch"). */
    fun unwatch(clientId: String, token: String, id: TraktId) = send(clientId, token, "/sync/history/remove", syncBody(id))

    /** Hides a show you've given up on from Up Next and progress ("drop"); [drop] false brings it back. */
    fun dropShow(clientId: String, token: String, id: TraktId, drop: Boolean = true) {
        // Hidden from both Up Next / progress and the calendar, so its new episodes stop showing too.
        for (section in listOf("progress_watched", "calendar"))
            send(clientId, token, if (drop) "/users/hidden/$section" else "/users/hidden/$section/remove", syncBody(id))
        forgetTracked()
    }

    /** Removes a paused movie or episode from Continue Watching. */
    fun clearPlayback(clientId: String, token: String, playbackId: Long) = delete(clientId, token, "/sync/playback/$playbackId")

    // --- scrobbling ---

    /** action: start, pause or stop. [media] is {"movie": {"ids": ...}} or {"episode": {"ids": ...}}. */
    fun scrobble(clientId: String, token: String, action: String, media: JSONObject, progress: Double) {
        val body = JSONObject(media.toString()).put("progress", progress.coerceIn(0.0, 100.0))
        val c = call(clientId, "/scrobble/$action", "POST", body, token)
        // 409 = already scrobbled recently; not an error worth showing.
        if (c.responseCode !in 200..299 && c.responseCode != 409) throw failed(c, c.responseCode)
    }
}
