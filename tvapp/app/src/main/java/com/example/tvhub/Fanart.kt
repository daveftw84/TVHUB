package com.example.tvhub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fanart.tv artwork (title logos and backgrounds) with the user's own personal API key (Settings > Services).
 * With a key, Fanart.tv comes first for logos and backgrounds (Plex, then Cinemeta, fill in); the logo in the app's language
 * (or the language mode's) is preferred.
 */
object Fanart {
    const val KEY = "fanart_key"
    data class Art(val logo: String?, val background: String?)
    private val cache = HashMap<String, Art?>()
    /** Your own key from Settings, else the one built into the app. */
    private val key: String get() = Opt.str(KEY, "").trim().ifEmpty { BuiltInKeys.fanart }
    val configured: Boolean get() = key.isNotBlank()

    private fun best(o: JSONObject, vararg keys: String): String? {
        val want = listOf(if (Ui.spanish) "es" else LangMode.lang ?: "en", "en", "00", "")
        for (k in keys) {
            val a = o.optJSONArray(k) ?: continue
            val list = (0 until a.length()).map { a.getJSONObject(it) }
            list.sortedWith(compareBy({ want.indexOf(it.optString("lang")).let { i -> if (i < 0) 9 else i } }, { -(it.optString("likes").toIntOrNull() ?: 0) }))
                .firstOrNull()?.optString("url")?.let { return it }
        }
        return null
    }

    /** Art for a movie (TMDB or IMDb number) or show (TVDB number); null without a key or when Fanart.tv has none. */
    suspend fun art(isShow: Boolean, imdb: String?, tmdb: String?, tvdb: String?): Art? {
        val k = key.ifEmpty { return null }
        val id = (if (isShow) tvdb else tmdb ?: imdb) ?: return null
        val ck = (if (isShow) "tv/" else "movies/") + id
        synchronized(cache) { if (ck in cache) return cache[ck] }
        val art = withContext(Dispatchers.IO) {
            runCatching {
                val o = JSONObject(Net.cachedText("https://webservice.fanart.tv/v3/$ck?api_key=$k", 7 * 86_400_000L, "Fanart.tv"))
                if (isShow) Art(best(o, "hdtvlogo", "clearlogo"), best(o, "showbackground"))
                else Art(best(o, "hdmovielogo", "movielogo"), best(o, "moviebackground"))
            }.getOrNull()
        }
        synchronized(cache) { cache[ck] = art }
        return art
    }

    suspend fun forItem(item: PlexItem): Art? = art(item.type == "show" || item.type == "episode", item.imdb, item.tmdb, item.tvdb)

    /** A key for Fanart.tv or TMDB is set (title pages then look them up). */
    val anyConfigured: Boolean get() = configured || Tmdb.configured

    /** Logo and background: Fanart.tv first, TMDB filling in (each with your own key); null when neither has any. */
    suspend fun best(isShow: Boolean, imdb: String?, tmdb: String?, tvdb: String?): Art? {
        val f = if (configured) art(isShow, imdb, tmdb, tvdb) else null
        val t = if (Tmdb.configured && (f?.logo == null || f.background == null)) Tmdb.art(isShow, imdb, tmdb) else null
        val logo = f?.logo ?: t?.logo
        val bg = f?.background ?: t?.backdrop
        return if (logo == null && bg == null) null else Art(logo, bg)
    }

    suspend fun bestForItem(item: PlexItem): Art? {
        val ep = item.type == "episode" || item.type == "season"   // their numbers are the episode's, not the show's
        return best(ep || item.type == "show", item.imdb.takeUnless { ep }, item.tmdb.takeUnless { ep }, item.tvdb)
    }
}
