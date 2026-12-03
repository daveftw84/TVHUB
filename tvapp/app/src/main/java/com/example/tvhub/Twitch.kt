package com.example.tvhub

import android.content.Context
import android.content.Intent
import android.net.Uri
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject

/**
 * Twitch through its official Helix API, with the user's own app Client ID and Secret (Settings > Services > Twitch).
 * Browsing only; streams open in the Twitch app (or twitch.tv in the browser).
 */
object Twitch {
    const val ID = "twitch_client_id"
    const val SECRET = "twitch_client_secret"
    data class Live(val login: String, val name: String, val title: String, val game: String, val viewers: Int, val thumb: String, val lang: String)
    data class Game(val id: String, val name: String, val art: String)

    @Volatile private var token: String? = null
    @Volatile private var expires = 0L
    val configured: Boolean get() = Opt.str(ID, "").isNotBlank() && Opt.str(SECRET, "").isNotBlank()
    fun reset() { token = null }

    private fun token(): String {
        token?.let { if (System.currentTimeMillis() < expires) return it }
        val body = FormBody.Builder().add("client_id", Opt.str(ID, "")).add("client_secret", Opt.str(SECRET, "")).add("grant_type", "client_credentials").build()
        Net.client(20).newCall(Request.Builder().url("https://id.twitch.tv/oauth2/token").post(body).build()).execute().use { r ->
            val o = JSONObject(r.body?.string().orEmpty())
            if (!r.isSuccessful) throw Exception(o.optString("message", "HTTP ${r.code}"))
            token = o.getString("access_token"); expires = System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000 - 60_000
            return token!!
        }
    }

    private fun helix(path: String): JSONObject {
        if (!configured) throw Exception("Add your Twitch Client ID and Secret in Settings > Services.")
        val req = Request.Builder().url("https://api.twitch.tv/helix/$path").header("Client-Id", Opt.str(ID, "")).header("Authorization", "Bearer " + token()).build()
        Net.client(20).newCall(req).execute().use { r ->
            if (r.code == 401) { token = null }
            if (!r.isSuccessful) throw Exception("Twitch: HTTP ${r.code}")
            return JSONObject(r.body?.string().orEmpty())
        }
    }

    private fun lives(o: JSONObject) = o.optJSONArray("data")?.let { a -> (0 until a.length()).map { a.getJSONObject(it) }.map { s ->
        Live(s.optString("user_login"), s.optString("user_name"), s.optString("title"), s.optString("game_name"), s.optInt("viewer_count"),
            s.optString("thumbnail_url").replace("{width}", "440").replace("{height}", "248"), s.optString("language"))
    } }.orEmpty()

    /** Top live streams, overall or in a category; in the language mode's language when one is on (blocking). */
    fun top(gameId: String?, n: Int = 30): List<Live> {
        val lang = when (LangMode.mode?.id) { null -> null; "in" -> "hi"; else -> LangMode.lang?.take(2) }
        val q = listOfNotNull("first=$n", gameId?.let { "game_id=$it" }, lang?.let { "language=$it" }).joinToString("&")
        return lives(helix("streams?$q"))
    }

    fun topGames(n: Int = 20): List<Game> = helix("games/top?first=$n").optJSONArray("data")?.let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { Game(it.optString("id"), it.optString("name"), it.optString("box_art_url").replace("{width}", "188").replace("{height}", "250")) }
    }.orEmpty()

    /** Live channels matching [q] (a name or a game), most watched first (blocking). */
    fun search(q: String): List<Live> {
        val enc = java.net.URLEncoder.encode(q, "UTF-8")
        val game = helix("search/categories?query=$enc&first=1").optJSONArray("data")?.optJSONObject(0)
        val byGame = game?.let { top(it.optString("id"), 20) }.orEmpty()
        val chans = helix("search/channels?query=$enc&live_only=true&first=20").optJSONArray("data")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { Live(it.optString("broadcaster_login"), it.optString("display_name"), it.optString("title"),
                it.optString("game_name"), 0, it.optString("thumbnail_url"), it.optString("broadcaster_language")) }
        }.orEmpty()
        return (chans + byGame).distinctBy { it.login }
    }

    /** Opens a channel in the Twitch app, else on twitch.tv. */
    fun open(ctx: Context, login: String) {
        Kids.logWatch("Twitch: $login")
        val tries = listOf(Intent(Intent.ACTION_VIEW, Uri.parse("twitch://stream/$login")), Intent(Intent.ACTION_VIEW, Uri.parse("https://www.twitch.tv/$login")))
        for (i in tries) try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
    }
}
