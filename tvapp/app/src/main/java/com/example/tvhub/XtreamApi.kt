package com.example.tvhub

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Xtream Codes ("XC") API login: server address, username and password, like TiviMate's
 * "Xtream Codes" option. Channels and categories come from player_api.php; the guide from xmltv.php.
 */
object XtreamApi {
    data class Account(val server: String, val user: String, val pass: String)
    data class Info(val status: String, val expires: Long?, val maxConnections: Int, val formats: List<String>,
                    val activeConnections: Int = 0, val created: Long? = null, val timezone: String? = null, val trial: Boolean = false,
                    val serverBase: String? = null)


    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** For the username and password inside stream links (/live/user/pass/id.ts): kept as typed, like other IPTV apps,
     *  only escaping what would break the link. (Form-encoding them turned "@" into "%40" and broke some logins.) */
    fun seg(s: String) = s.replace("%", "%25").replace(" ", "%20").replace("#", "%23").replace("?", "%3F").replace("/", "%2F")

    /** "example.com:8080" or "http://example.com:8080/" becomes "http://example.com:8080". */
    /** The panel's http and https ports (server_info), for the https → http fallback. */
    @Volatile var httpPort = "80"
    @Volatile var httpsPort = "443"

    /** The same stream over http: http:// and the panel's http port instead of its https port. */
    fun httpVersion(url: String): String {
        val rest = url.removePrefix("https://")
        val host = rest.substringBefore('/')
        val path = rest.removePrefix(host)
        val h = if (host.endsWith(":$httpsPort")) host.removeSuffix(":$httpsPort") + ":$httpPort" else host
        return "http://$h$path"
    }

    fun normalize(server: String): String {
        var s = server.trim().trimEnd('/')
        // Fix a mistyped scheme ("https //host", "https:/host", "http//host"), keeping http or https as typed.
        Regex("^(https?)(?:\\s*:\\s*/*|\\s*/+|\\s+)\\s*", RegexOption.IGNORE_CASE).find(s)?.let { m ->
            if (s.length > m.value.length) s = m.groupValues[1].lowercase() + "://" + s.substring(m.value.length)
        }
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
        return s.removeSuffix("/player_api.php").removeSuffix("/get.php")
    }

    fun api(a: Account, action: String?): String {
        var url = "${normalize(a.server)}/player_api.php?username=${enc(a.user)}&password=${enc(a.pass)}"
        if (action != null) url += "&action=$action"
        return Net.text(url, USER_AGENT, 90, "The provider")
    }

    /** Checks the login. Throws with a readable message when it's wrong or expired. */
    fun login(a: Account): Info {
        val o = try {
            JSONObject(api(a, null))
        } catch (e: org.json.JSONException) {
            throw IOException("That doesn't look like an Xtream Codes server. Check the address.")
        }
        val u = o.optJSONObject("user_info") ?: throw IOException("The provider didn't accept the login.")
        if (u.optInt("auth", 0) != 1) throw IOException("Wrong username or password.")
        val status = u.optString("status")
        if (status.isNotEmpty() && !status.equals("Active", ignoreCase = true)) throw IOException("The account is $status.")
        val formats = u.optJSONArray("allowed_output_formats")?.let { f -> (0 until f.length()).map { f.optString(it) } } ?: emptyList()
        return Info(
            status = status,
            expires = u.optString("exp_date").toLongOrNull()?.let { it * 1000 },
            maxConnections = u.optString("max_connections").toIntOrNull() ?: 0,
            formats = formats,
            activeConnections = u.optString("active_cons").toIntOrNull() ?: 0,
            created = u.optString("created_at").toLongOrNull()?.let { it * 1000 },
            timezone = o.optJSONObject("server_info")?.optString("timezone")?.ifEmpty { null },
            trial = u.optString("is_trial") == "1",
            serverBase = o.optJSONObject("server_info")?.let { si ->
                si.optString("port").trim().takeIf { it.isNotEmpty() }?.let { httpPort = it }
                si.optString("https_port").trim().takeIf { it.isNotEmpty() }?.let { httpsPort = it }
                val host = si.optString("url").trim().removePrefix("http://").removePrefix("https://").trimEnd('/')
                if (host.isEmpty()) null else {
                    val https = si.optString("server_protocol") == "https"
                    val port = (if (https) si.optString("https_port") else si.optString("port")).trim()
                    (if (https) "https://" else "http://") + host + (if (port.isNotEmpty() && host.substringAfterLast(']').count { it == ':' } == 0) ":$port" else "")
                }
            },
        )
    }

    /** All live channels, grouped by the provider's categories, in the provider's order. */
    fun liveChannels(a: Account, forceHls: Boolean = false): List<Channel> {
        val info = login(a)
        val base = normalize(a.server)
        // The raw stream (.ts), or HLS (.m3u8) when asked for (Settings > Force HLS) or it's the only one offered.
        val ext = if (forceHls && ("m3u8" in info.formats || info.formats.isEmpty())) "m3u8"
            else if (info.formats.isEmpty() || "ts" in info.formats) "ts" else "m3u8"
        Catchup.xcTimezone = info.timezone
        // Streams come from the server the panel reports at login (server_info: url, port, protocol).
        val host = info.serverBase ?: base
        val cats = JSONArray(api(a, "get_live_categories")).let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it) }
                .associate { it.optString("category_id") to it.optString("category_name") }
        }
        // The provider's own order: its category list, then its channel numbers.
        val catOrder = cats.keys.withIndex().associate { it.value to it.index }
        val arr = JSONArray(api(a, "get_live_streams"))
        val streams = (0 until arr.length()).map { arr.getJSONObject(it) }
        // Newer panels (XUI) list every category a channel is in ("category_ids"); show it in each, like TiviMate.
        fun catIds(o: JSONObject): List<String> {
            val many = o.optJSONArray("category_ids")?.let { ids -> (0 until ids.length()).map { ids.optString(it) } }
                ?.filter { it.isNotEmpty() && it != "null" }.orEmpty()
            val one = o.optString("category_id").takeIf { it.isNotEmpty() && it != "null" }
            return (listOfNotNull(one) + many).distinct().ifEmpty { listOf("") }
        }
        return streams.withIndex()
            .flatMap { (i, o) -> catIds(o).map { Triple(i, o, it) } }
            .sortedWith(compareBy<Triple<Int, JSONObject, String>>({ catOrder[it.third] ?: Int.MAX_VALUE },
                { it.second.optString("num").toIntOrNull() ?: Int.MAX_VALUE }, { it.first }))
            .mapNotNull { (_, o, catId) ->
            val id = o.optString("stream_id").ifEmpty { return@mapNotNull null }
            val group = cats[catId]?.trim()?.ifEmpty { null } ?: "Other"
            Channel(
                name = o.optString("name").trim(),
                url = "$host/live/${seg(a.user)}/${seg(a.pass)}/$id.$ext",
                group = group,
                logo = o.optString("stream_icon").ifEmpty { null },
                tvgId = o.optString("epg_channel_id").trim().ifEmpty { null },
                archiveDays = if (o.optString("tv_archive") == "1") o.optString("tv_archive_duration").toIntOrNull() ?: 1 else 0,
                // Xtream Codes catch-up: /timeshift/user/pass/minutes/start/stream.ts
                catchupSource = "$host/timeshift/${seg(a.user)}/${seg(a.pass)}/{duration}/{xcstart}/$id.ts",
                uid = "xc:$id",
            )
        }
    }

    /**
     * Current names of the channels in some categories only (by category name): "xc:<stream id>" -> name.
     * Light enough to run every few minutes, so event channels ("NFL 04: Chiefs vs Bills") always show today's game.
     */
    fun namesIn(a: Account, groups: Set<String>): Map<String, String> {
        val cats = JSONArray(api(a, "get_live_categories")).let { arr -> (0 until arr.length()).map { arr.getJSONObject(it) } }
            .filter { it.optString("category_name").trim() in groups }.map { it.optString("category_id") }
        val out = HashMap<String, String>()
        for (id in cats) {
            val arr = JSONArray(api(a, "get_live_streams&category_id=" + enc(id)))
            for (i in 0 until arr.length()) { val o = arr.getJSONObject(i); val sid = o.optString("stream_id"); if (sid.isNotEmpty()) out["xc:$sid"] = o.optString("name").trim() }
        }
        return out
    }

    /**
     * One channel's next few programmes straight from the panel (get_short_epg), asked for only when that channel is on
     * screen and the full guide has nothing for it. Titles and descriptions usually come base64-encoded.
     */
    fun shortEpg(a: Account, streamId: String, limit: Int = 12): List<Programme> {
        val o = try { JSONObject(api(a, "get_short_epg&stream_id=" + enc(streamId) + "&limit=$limit")) } catch (_: Exception) { return emptyList() }
        val arr = o.optJSONArray("epg_listings") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val e = arr.optJSONObject(i) ?: return@mapNotNull null
            val start = e.optString("start_timestamp").toLongOrNull() ?: return@mapNotNull null
            val end = e.optString("stop_timestamp").ifEmpty { e.optString("end_timestamp") }.toLongOrNull() ?: return@mapNotNull null
            Programme(channelId = "xc:$streamId", title = unb64(e.optString("title")), desc = unb64(e.optString("description")),
                start = start * 1000, end = end * 1000)
        }.filter { it.title.isNotEmpty() && it.end > it.start }.sortedBy { it.start }
    }

    private val b64 = Regex("^[A-Za-z0-9+/]+={0,2}$")
    /** Base64 text decoded, or the text as it is when it isn't base64 (some panels send it plain). */
    private fun unb64(s: String): String {
        val t = s.trim()
        if (t.length < 4 || t.length % 4 != 0 || !b64.matches(t)) return t
        val d = try { String(android.util.Base64.decode(t, android.util.Base64.DEFAULT), Charsets.UTF_8) } catch (_: Exception) { return t }
        return if (d.any { it == '\uFFFD' || (it < ' ' && it != '\n' && it != '\t' && it != '\r') }) t else d.trim()
    }

    /** The provider's guide for its channels. */
    fun guideUrl(a: Account) = "${normalize(a.server)}/xmltv.php?username=${enc(a.user)}&password=${enc(a.pass)}"
}
