package com.example.tvhub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The Movie Database (TMDB) artwork with the user's own free key (Settings > Services): posters in your language,
 * textless backdrops and title logos. Order for the billboard and title pages: Fanart.tv logos and backgrounds first,
 * then TMDB, then Plex's own art, then Cinemeta. Answers are kept on the device for a week (MetaDb).
 * "This product uses the TMDB API but is not endorsed or certified by TMDB."
 */
object Tmdb {
    const val KEY = "tmdb_key"
    private const val IMG = "https://image.tmdb.org/t/p/"
    /** [plain]: a poster with no title on it, for places that write the title themselves. */
    data class Art(val poster: String?, val backdrop: String?, val logo: String?, val plain: String? = null)
    private val cache = HashMap<String, Art?>()
    /** Your key from Settings, else the one built into the app. */
    val key: String get() = Opt.str(KEY, "").trim().ifEmpty { BuiltInKeys.tmdb }
    val configured: Boolean get() = key.isNotBlank()

    /** The artwork language: the app's (Spanish) or the language mode's, else English. */
    fun lang(): String = LangMode.storyLang ?: "en"

    /** Accepts either kind of TMDB key: the short "API key" or the long "API Read Access Token". */
    fun get(path: String, ttlMs: Long? = null): JSONObject {
        val key = key
        val token = key.length > 60
        val url = "https://api.themoviedb.org/3$path" + if (token) "" else (if ('?' in path) "&" else "?") + "api_key=$key"
        // IMDb → TMDB number lookups never change: kept for good. Pictures: a week.
        val ttl = ttlMs ?: if (path.startsWith("/find/")) 3650L * 86_400_000L else 7 * 86_400_000L
        val text = MetaDb.cached("tmdb:$path", ttl) {
            val req = okhttp3.Request.Builder().url(url).header("User-Agent", "TVHub")
            if (token) req.header("Authorization", "Bearer $key")
            Net.client(30).newCall(req.build()).execute().use { r ->
                if (!r.isSuccessful) throw java.io.IOException("TMDB returned HTTP ${r.code}")
                r.body?.string().orEmpty()
            }
        }
        return JSONObject(text)
    }

    /** TMDB's number for a title: the one Plex or Trakt already has, else looked up by its IMDb number. */
    private fun idFor(isShow: Boolean, imdb: String?, tmdb: String?): String? {
        tmdb?.takeIf { it.isNotBlank() }?.let { return it }
        if (imdb.isNullOrBlank()) return null
        val o = get("/find/$imdb?external_source=imdb_id")
        return o.optJSONArray(if (isShow) "tv_results" else "movie_results")?.optJSONObject(0)?.optInt("id")?.takeIf { it > 0 }?.toString()
    }

    /**
     * The streaming services that include a title with a subscription (or free with ads) in this country, from TMDB's
     * "where to watch" data (JustWatch). Names as TMDB gives them ("Netflix", "Disney Plus"); empty without a key.
     */
    fun streamingOn(isShow: Boolean, imdb: String?, tmdb: String?): List<String> {
        if (!configured) return emptyList()
        val id = idFor(isShow, imdb, tmdb) ?: return emptyList()
        val country = java.util.Locale.getDefault().country.ifEmpty { "US" }
        val r = get("/${if (isShow) "tv" else "movie"}/$id/watch/providers").optJSONObject("results")?.optJSONObject(country) ?: return emptyList()
        return listOf("flatrate", "free", "ads").flatMap { k ->
            r.optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("provider_name")?.ifEmpty { null } } }.orEmpty()
        }.distinct()
    }

    /** Posters, backdrops and logos for a title; null without a key or when TMDB has nothing. */
    suspend fun art(isShow: Boolean, imdb: String?, tmdb: String?): Art? {
        if (!configured) return null
        val l = lang()
        val ck = (if (isShow) "tv:" else "movie:") + (tmdb ?: imdb ?: return null) + ":" + l
        synchronized(cache) { if (ck in cache) return cache[ck] }
        val art = withContext(Dispatchers.IO) {
            runCatching {
                val id = idFor(isShow, imdb, tmdb) ?: return@runCatching null
                val o = get("/${if (isShow) "tv" else "movie"}/$id/images?include_image_language=$l,en,null")
                // Best image: the wanted languages in order (null = no text on it), then the best rated.
                fun pick(name: String, langs: List<String?>, png: Boolean = false, only: Boolean = false): String? {
                    val a = o.optJSONArray(name) ?: return null
                    return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
                        .filter { !only || (if (it.isNull("iso_639_1")) null else it.optString("iso_639_1")) in langs }
                        .filter { !png || it.optString("file_path").endsWith(".png") }   // logos: PNG only (SVG doesn't draw)
                        .sortedWith(compareBy({ x -> langs.indexOf(if (x.isNull("iso_639_1")) null else x.optString("iso_639_1")).let { i -> if (i < 0) 9 else i } },
                            { x -> -x.optDouble("vote_average", 0.0) }))
                        .firstOrNull()?.optString("file_path")?.takeIf { it.isNotBlank() }
                }
                Art(
                    poster = pick("posters", listOf(l, "en", null))?.let { IMG + "w500" + it },
                    backdrop = pick("backdrops", listOf(null, l, "en"))?.let { IMG + "w1280" + it },   // textless first
                    logo = pick("logos", listOf(l, "en", null), png = true)?.let { IMG + "w500" + it },
                    plain = pick("posters", listOf(null), only = true)?.let { IMG + "w780" + it },
                )
            }.getOrNull()
        }
        synchronized(cache) { cache[ck] = art }
        return art
    }

    /** Movies and shows only: an episode's numbers point at the episode, which has no posters or logos of its own. */
    suspend fun forItem(item: PlexItem): Art? =
        if (item.type == "episode" || item.type == "season") null else art(item.type == "show", item.imdb, item.tmdb)
}
