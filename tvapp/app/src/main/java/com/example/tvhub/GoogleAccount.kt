package com.example.tvhub

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

/**
 * Sign in with Google for the YouTube tab, the TV way: a code you enter at google.com/device on your
 * phone (read-only access). Used to bring in your YouTube subscriptions, playlists and liked videos;
 * playback stays as before (no ads, SponsorBlock).
 *
 * Google needs an OAuth client of type "TVs and Limited Input devices" (free, console.cloud.google.com,
 * YouTube Data API v3 turned on). Its Client ID and secret go in Settings > Services > YouTube, or ship
 * in assets/google_client_id.txt and assets/google_client_secret.txt.
 */
object GoogleAccount {
    data class Code(val deviceCode: String, val userCode: String, val url: String, val interval: Int, val expiresIn: Int)

    var signedIn by mutableStateOf(false)
        private set
    var name by mutableStateOf<String?>(null)
        private set
    var avatar by mutableStateOf<String?>(null)
        private set
    var pending by mutableStateOf<Code?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    private val scope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null
    private var loaded = false
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tvhub", Context.MODE_PRIVATE)
    private fun asset(ctx: Context, n: String) = try { ctx.assets.open(n).bufferedReader().use { it.readText() }.trim() } catch (_: Exception) { "" }

    fun clientId(ctx: Context) = prefs(ctx).getString("google_client_id", "").orEmpty().trim().ifEmpty { asset(ctx, "google_client_id.txt") }
    fun clientSecret(ctx: Context) = prefs(ctx).getString("google_client_secret", "").orEmpty().trim().ifEmpty { asset(ctx, "google_client_secret.txt") }
    fun saveClient(ctx: Context, id: String, secret: String) =
        prefs(ctx).edit().putString("google_client_id", id.trim()).putString("google_client_secret", secret.trim()).apply()
    val configuredFor: (Context) -> Boolean = { clientId(it).isNotEmpty() }

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = prefs(ctx)
        signedIn = p.getString("google_refresh", null) != null
        name = p.getString("google_name", null)
        avatar = p.getString("google_avatar", null)
    }

    private fun post(url: String, form: Map<String, String>): JSONObject {
        val body = FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()
        Net.client().newCall(Request.Builder().url(url).post(body).build()).execute().use { r ->
            val text = r.body?.string().orEmpty()
            val o = try { JSONObject(text) } catch (_: Exception) { JSONObject() }
            if (!r.isSuccessful && o.optString("error").isEmpty()) throw IOException("Google returned HTTP ${r.code}")
            return o
        }
    }

    fun startSignIn(ctx: Context) {
        val app = ctx.applicationContext
        val id = clientId(app)
        message = null
        if (id.isEmpty()) { message = "Add a Google Client ID first (Settings > Services > YouTube)."; return }
        job?.cancel()
        job = scope.launch {
            val code = try {
                withContext(Dispatchers.IO) {
                    val o = post("https://oauth2.googleapis.com/device/code", mapOf("client_id" to id, "scope" to "https://www.googleapis.com/auth/youtube.readonly"))
                    if (o.has("error")) throw IOException(o.optString("error_description", o.optString("error")))
                    Code(o.getString("device_code"), o.getString("user_code"), o.optString("verification_url", "https://www.google.com/device"),
                        o.optInt("interval", 5), o.optInt("expires_in", 1800))
                }
            } catch (e: Exception) { message = "Couldn't start Google sign-in: ${e.message}"; return@launch }
            pending = code
            val until = System.currentTimeMillis() + code.expiresIn * 1000L
            var wait = code.interval
            while (System.currentTimeMillis() < until) {
                delay(wait * 1000L)
                val o = try {
                    withContext(Dispatchers.IO) {
                        post("https://oauth2.googleapis.com/token", mapOf("client_id" to id, "client_secret" to clientSecret(app),
                            "device_code" to code.deviceCode, "grant_type" to "urn:ietf:params:oauth:grant-type:device_code"))
                    }
                } catch (_: Exception) { continue }
                when (o.optString("error")) {
                    "authorization_pending" -> continue
                    "slow_down" -> { wait += 2; continue }
                    "" -> {
                        save(app, o)
                        val (n, a) = try { withContext(Dispatchers.IO) { me(app) } } catch (_: Exception) { null to null }
                        prefs(app).edit().putString("google_name", n).putString("google_avatar", a).apply()
                        name = n; avatar = a; signedIn = true; pending = null
                        message = "Signed in to YouTube" + (n?.let { " as $it" } ?: "") + "."
                        return@launch
                    }
                    else -> { pending = null; message = o.optString("error_description", o.optString("error")); return@launch }
                }
            }
            pending = null
            message = "The code expired. Start again."
        }
    }

    fun cancel() { job?.cancel(); pending = null }

    fun signOut(ctx: Context) {
        prefs(ctx).edit().remove("google_access").remove("google_refresh").remove("google_expires").remove("google_name").remove("google_avatar").apply()
        signedIn = false; name = null; avatar = null
    }

    private fun save(ctx: Context, o: JSONObject) {
        val e = prefs(ctx).edit().putString("google_access", o.getString("access_token"))
            .putLong("google_expires", System.currentTimeMillis() + o.optLong("expires_in", 3600) * 1000 - 60_000)
        o.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { e.putString("google_refresh", it) }
        e.apply()
    }

    /** A valid access token (refreshed when needed), or null when signed out. Call off the main thread. */
    fun token(ctx: Context): String? {
        val p = prefs(ctx)
        val refresh = p.getString("google_refresh", null) ?: return null
        if (System.currentTimeMillis() < p.getLong("google_expires", 0)) p.getString("google_access", null)?.let { return it }
        val o = post("https://oauth2.googleapis.com/token", mapOf("client_id" to clientId(ctx), "client_secret" to clientSecret(ctx),
            "refresh_token" to refresh, "grant_type" to "refresh_token"))
        if (o.has("error")) return null
        save(ctx, o)
        return o.getString("access_token")
    }

    private fun api(ctx: Context, path: String): JSONObject {
        val t = token(ctx) ?: throw IOException("Sign in to YouTube first.")
        Net.client().newCall(Request.Builder().url("https://www.googleapis.com/youtube/v3/$path").header("Authorization", "Bearer $t").build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("YouTube returned HTTP ${r.code}")
            return JSONObject(r.body?.string().orEmpty())
        }
    }

    private fun me(ctx: Context): Pair<String?, String?> {
        val s = api(ctx, "channels?part=snippet&mine=true").optJSONArray("items")?.optJSONObject(0)?.optJSONObject("snippet")
        return s?.optString("title") to s?.optJSONObject("thumbnails")?.optJSONObject("default")?.optString("url")
    }

    private fun thumb(sn: JSONObject?) = sn?.optJSONObject("thumbnails")?.let { t ->
        (t.optJSONObject("high") ?: t.optJSONObject("medium") ?: t.optJSONObject("default"))?.optString("url")
    }

    /** Every channel you're subscribed to on YouTube. */
    fun subscriptions(ctx: Context): List<TubeChannel> {
        val out = ArrayList<TubeChannel>()
        var page: String? = null
        do {
            val o = api(ctx, "subscriptions?part=snippet&mine=true&maxResults=50&order=alphabetical" + (page?.let { "&pageToken=$it" } ?: ""))
            val items = o.optJSONArray("items")
            for (i in 0 until (items?.length() ?: 0)) {
                val sn = items!!.optJSONObject(i)?.optJSONObject("snippet") ?: continue
                val cid = sn.optJSONObject("resourceId")?.optString("channelId") ?: continue
                out += TubeChannel("https://www.youtube.com/channel/$cid", sn.optString("title"), thumb(sn))
            }
            page = o.optString("nextPageToken").ifEmpty { null }
        } while (page != null && out.size < 2000)
        return out
    }

    private fun videos(o: JSONObject, idOf: (JSONObject) -> String?): List<TubeVideo> {
        val items = o.optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.mapNotNull { el ->
            val sn = el.optJSONObject("snippet") ?: return@mapNotNull null
            val vid = idOf(el) ?: return@mapNotNull null
            if (sn.optString("title") in setOf("Private video", "Deleted video")) return@mapNotNull null
            TubeVideo("https://www.youtube.com/watch?v=$vid", sn.optString("title"), sn.optString("videoOwnerChannelTitle", sn.optString("channelTitle")),
                (sn.optString("videoOwnerChannelId").ifEmpty { sn.optString("channelId") }).takeIf { it.isNotEmpty() }?.let { "https://www.youtube.com/channel/$it" },
                thumb(sn), 0, 0, null, false, false)
        }
    }

    /** Videos you liked on YouTube. */
    fun liked(ctx: Context): List<TubeVideo> = videos(api(ctx, "videos?part=snippet&myRating=like&maxResults=50")) { it.optString("id").ifEmpty { null } }

    /** Your playlists: id and title. */
    fun playlists(ctx: Context): List<Pair<String, String>> {
        val items = api(ctx, "playlists?part=snippet&mine=true&maxResults=50").optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.map { it.optString("id") to (it.optJSONObject("snippet")?.optString("title") ?: "") }
    }

    fun playlistVideos(ctx: Context, id: String): List<TubeVideo> =
        videos(api(ctx, "playlistItems?part=snippet&maxResults=50&playlistId=$id")) { it.optJSONObject("snippet")?.optJSONObject("resourceId")?.optString("videoId") }
}
