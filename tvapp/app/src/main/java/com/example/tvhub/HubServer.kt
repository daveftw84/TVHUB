package com.example.tvhub

import android.content.Context
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Your TV Hub server's catalog service (server/catalog): the Plex library with IMDb / TVDB / TMDB / Trakt IDs
 * and audio languages, read with the person's own Plex token (only accounts that can reach the Plex server get it),
 * and subtitles from OpenSubtitles, SubDL, YIFY and Addic7ed.
 */
object HubServer {
    /** Settings > Network > TV Hub server, else the game server's address on port 8792. */
    fun base(ctx: Context? = null): String? {
        val typed = Opt.str("hub_server", "").trim()
        val raw = typed.ifEmpty {
            val game = Opt.str("game_server", "").trim().ifEmpty { ctx?.let { OnlineRooms.server(it) }.orEmpty() }
            if (game.isEmpty()) return null
            game.substringAfter("://").substringBefore("/").substringBefore(":") + ":8792"
        }
        return (if (raw.startsWith("http")) raw else "http://$raw").trimEnd('/')
    }
    val configured: Boolean get() = base() != null

    data class Item(val item: PlexItem, val lib: String, val langs: List<String>, val trakt: Long?, val studio: String?, val added: Long = 0)

    private fun get(path: String, token: String): okhttp3.Response {
        val b = base() ?: throw IllegalStateException("No TV Hub server set (Settings > Network).")
        return Net.client().newCall(Request.Builder().url(b + path).header("X-Plex-Token", token).build()).execute()
    }

    /** Every title on the server (blocking). Null when the server can't be reached or the account has no access. */
    fun catalog(token: String): List<Item>? = runCatching {
        get("/catalog", token).use { r ->
            if (!r.isSuccessful) return null
            val a = JSONObject(r.body!!.string()).getJSONArray("items")
            (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                val type = o.optString("type")
                Item(PlexItem(
                    title = o.optString("title"), type = type, ratingKey = o.optString("rk"), year = o.optInt("year"),
                    thumb = o.optString("thumb").ifEmpty { null }, rating = o.optDouble("rating", 0.0), leafCount = o.optInt("leaf"),
                    contentRating = o.optString("contentRating").ifEmpty { null },
                    imdb = o.optString("imdb").ifEmpty { null }, tmdb = o.optString("tmdb").ifEmpty { null }, tvdb = o.optString("tvdb").ifEmpty { null },
                    genres = o.optJSONArray("genres")?.let { g -> (0 until g.length()).map { g.getString(it) } }.orEmpty(),
                    sectionId = o.optString("lib"), light = true,
                ), o.optString("lib"), o.optJSONArray("langs")?.let { g -> (0 until g.length()).map { g.getString(it) } }.orEmpty(),
                    o.optLong("trakt").takeIf { it > 0 }, o.optString("studio").ifEmpty { null }, o.optLong("added"))
            }
        }
    }.getOrNull()

    /** Titles with Spanish audio (from the last catalog), by rating key. */
    /** Audio languages per title (from the last catalog). */
    @Volatile var langsByKey: Map<String, List<String>> = emptyMap()
    fun langsOf(rk: String?): List<String> = rk?.let { langsByKey[it] }.orEmpty()
    /** Newest titles with Spanish audio first (for the "En Español" row). */
    @Volatile var newest: List<Pair<PlexItem, List<String>>> = emptyList()

    data class Sub(val provider: String, val name: String, val lang: String, val id: String, val hearingImpaired: Boolean)

    /** Subtitles for a movie or episode in [lang] (blocking). */
    fun searchSubs(token: String, imdb: String?, tmdb: String?, title: String, year: Int, season: Int, episode: Int, lang: String): List<Sub> {
        val q = buildString {
            append("/subs/search?lang=").append(lang)
            imdb?.let { append("&imdb=").append(it) }; tmdb?.let { append("&tmdb=").append(it) }
            append("&title=").append(java.net.URLEncoder.encode(title, "UTF-8")).append("&year=").append(year)
            if (season > 0) append("&season=").append(season).append("&episode=").append(episode)
        }
        return get(q, token).use { r ->
            if (!r.isSuccessful) throw IllegalStateException("Subtitle search failed (${r.code}).")
            val a = JSONArray(r.body!!.string())
            (0 until a.length()).map { a.getJSONObject(it) }.map { Sub(it.getString("provider"), it.optString("name"), it.optString("lang"), it.getString("id"), it.optBoolean("hearingImpaired")) }
        }
    }

    /** Downloads a subtitle into the app's cache and returns the file (blocking). */
    fun downloadSub(ctx: Context, token: String, sub: Sub): java.io.File = get("/subs/file?id=" + sub.id, token).use { r ->
        if (!r.isSuccessful) throw IllegalStateException(runCatching { JSONObject(r.body!!.string()).optString("error") }.getOrDefault("Download failed (${r.code})."))
        val ext = when { r.header("Content-Type").orEmpty().contains("vtt") -> "vtt"; r.header("Content-Type").orEmpty().contains("ssa") -> "ass"; else -> "srt" }
        java.io.File(ctx.cacheDir, "subs").apply { mkdirs() }.resolve("${sub.id.hashCode()}.$ext").apply { writeBytes(r.body!!.bytes()) }
    }
}
