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
import org.json.JSONObject

/**
 * Your Trakt account: sign-in (enter a code at trakt.tv/activate), the saved sign-in, and scrobbling.
 * The app's Client ID and Client Secret come from Settings or are built in (assets/trakt_client_id.txt,
 * assets/trakt_client_secret.txt).
 */
object TraktAccount {
    var signedIn by mutableStateOf(false)
        private set
    var username by mutableStateOf<String?>(null)
        private set
    /** The code to enter while signing in. */
    var pending by mutableStateOf<TraktApi.DeviceCode?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var scrobbleOn by mutableStateOf(true)
        private set

    /** True while asking Trakt for a sign-in code. */
    var starting by mutableStateOf(false)
        private set
    /** True when sign-in can't start because the Client Secret is missing. */
    var needsSecret by mutableStateOf(false)
        private set

    // Sign-in keeps running when you leave Settings.
    private val appScope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)

    private var loaded = false
    private var signInJob: Job? = null

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tvhub", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = prefs(ctx)
        signedIn = p.getString("trakt_access", null) != null
        username = p.getString("trakt_user", null)
        scrobbleOn = p.getBoolean("trakt_scrobble", true)
        val app = ctx.applicationContext
        TraktApi.onUnauthorized = { rejected(app) }
    }

    @Volatile private var lastRejected = 0L

    /** Trakt said no to the saved sign-in: renew it once, and if that fails too, ask to sign in again. */
    // One renewal at a time: Trakt replaces the refresh token, so parallel renewals made the losers sign you out.
    @Synchronized
    private fun rejected(ctx: Context): String? {
        val now = System.currentTimeMillis()
        if (now - lastRejected < 60_000) return prefs(ctx).getString("trakt_access", null).takeIf { signedIn }
        lastRejected = now
        val p = prefs(ctx)
        val refresh = p.getString("trakt_refresh", null)
        val t = refresh?.let { runCatching { TraktApi.refresh(clientId(ctx), clientSecret(ctx), it) }.getOrNull() }
        if (t != null) { save(ctx, t); return t.access }
        p.edit().remove("trakt_access").remove("trakt_refresh").remove("trakt_expires").apply()
        signedIn = false
        message = "Your Trakt sign-in has expired. Sign in again in Settings › Trakt."
        return null
    }

    // Read once: the guide asks for the client ID while drawing each programme's artwork.
    private val assetMemo = java.util.concurrent.ConcurrentHashMap<String, String>()
    private fun asset(ctx: Context, name: String): String = assetMemo.getOrPut(name) {
        try {
            ctx.assets.open(name).bufferedReader().use { it.readText() }
                .lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }.orEmpty()
        } catch (_: Exception) {
            ""
        }
    }

    fun clientId(ctx: Context): String =
        prefs(ctx).getString("trakt_client_id", "").orEmpty().trim().ifEmpty { asset(ctx, "trakt_client_id.txt") }

    fun clientSecret(ctx: Context): String =
        prefs(ctx).getString("trakt_client_secret", "").orEmpty().trim().ifEmpty { asset(ctx, "trakt_client_secret.txt") }

    fun setScrobble(ctx: Context, on: Boolean) {
        scrobbleOn = on
        prefs(ctx).edit().putBoolean("trakt_scrobble", on).apply()
    }

    /** Starts sign-in: shows a code, then waits (polling Trakt) until it is entered at trakt.tv/activate. */
    /** Saves the Client Secret typed on the sign-in screen. */
    fun saveSecret(ctx: Context, secret: String) {
        prefs(ctx).edit().putString("trakt_client_secret", secret.trim()).apply()
        needsSecret = clientSecret(ctx).isEmpty()
    }

    @Suppress("UNUSED_PARAMETER")
    fun startSignIn(ctx: Context, scope: CoroutineScope? = null) {
        val app = ctx.applicationContext
        val id = clientId(app)
        val secret = clientSecret(app)
        message = null
        if (id.isEmpty()) {
            message = "Signing in needs a Trakt Client ID (Settings)."
            return
        }
        needsSecret = false
        signInJob?.cancel()
        starting = true
        // PKCE: no Client Secret needed. (A secret, if your Trakt app has one, is still sent.)
        val verifier = TraktApi.newVerifier()
        signInJob = appScope.launch {
            val code = try {
                withContext(Dispatchers.IO) { TraktApi.deviceCode(id, verifier) }
            } catch (e: Exception) {
                message = if (e is java.net.UnknownHostException) "Couldn't reach Trakt (no internet, or a VPN, Private DNS or ad blocker is blocking api.trakt.tv)."
                    else "Couldn't start Trakt sign-in: ${e.message}. Check the Client ID and your internet connection."
                return@launch
            } finally {
                starting = false
            }
            pending = code
            val deadline = System.currentTimeMillis() + code.expiresIn * 1000L
            while (System.currentTimeMillis() < deadline) {
                delay(code.interval * 1000L)
                try {
                    val t = withContext(Dispatchers.IO) { TraktApi.pollToken(id, "", code.deviceCode, verifier) }
                    save(app, t)
                    val name = try { withContext(Dispatchers.IO) { TraktApi.username(id, t.access) } } catch (_: Exception) { "" }
                    prefs(app).edit().putString("trakt_user", name).apply()
                    username = name.ifEmpty { null }
                    signedIn = true
                    pending = null
                    message = "Signed in to Trakt" + (if (name.isNotEmpty()) " as $name." else ".")
                    return@launch
                } catch (_: TraktPending) {
                    // still waiting for the code to be entered
                } catch (e: java.io.IOException) {
                    if (e !is java.net.UnknownHostException && e !is java.net.SocketException && e !is java.net.SocketTimeoutException &&
                        e !is javax.net.ssl.SSLException) { pending = null; message = e.message; return@launch }
                    // No connection for a moment (Android often cuts an app's internet while you're in the browser
                    // entering the code): keep waiting and try again, the code is still good.
                    message = "Waiting for the connection… (enter the code, then come back to TV Hub)"
                } catch (e: Exception) {
                    pending = null
                    message = e.message
                    return@launch
                }
            }
            pending = null
            message = "The code expired. Start again."
        }
    }

    fun cancelSignIn() {
        signInJob?.cancel()
        pending = null
    }

    fun signOut(ctx: Context) {
        prefs(ctx).edit().remove("trakt_access").remove("trakt_refresh").remove("trakt_expires").remove("trakt_user").apply()
        signedIn = false
        username = null
        message = "Signed out of Trakt."
    }

    private fun save(ctx: Context, t: TraktApi.Tokens) {
        prefs(ctx).edit().putString("trakt_access", t.access).putString("trakt_refresh", t.refresh)
            .putLong("trakt_expires", t.expiresAtMs).apply()
    }

    /** A working access token (renewed when close to expiry), or null when signed out. Call off the main thread. */
    fun token(ctx: Context): String? {
        val p = prefs(ctx)
        val access = p.getString("trakt_access", null) ?: return null
        val expires = p.getLong("trakt_expires", 0L)
        if (expires == 0L || System.currentTimeMillis() < expires - 24 * 3600 * 1000L) return access
        // Trakt gives a new refresh token each time; the old one stops working.
        val refresh = p.getString("trakt_refresh", null) ?: return access
        return try {
            val t = TraktApi.refresh(clientId(ctx), clientSecret(ctx), refresh)
            save(ctx, t)
            t.access
        } catch (_: Exception) {
            access
        }
    }

    // --- scrobbling ---

    private val lastState = HashMap<String, String>()

    /**
     * Called with the Plex player's progress reports. Sends Trakt start / pause / stop when the state
     * changes. [media] is the Trakt body ({"movie": {"ids": ...}} or {"episode": {"ids": ...}}).
     */
    fun scrobble(ctx: Context, key: String, state: String, progressPct: Double, media: JSONObject) {
        if (!scrobbleOn || Profiles.kids) return   // kids' watching never goes into a grown-up's Trakt
        val action = when (state) {
            "playing" -> "start"
            "paused" -> "pause"
            "stopped" -> "stop"
            else -> return
        }
        synchronized(lastState) {
            if (lastState[key] == action) return
            lastState[key] = action
            if (action == "stop") lastState.remove(key)
        }
        val token = token(ctx) ?: return
        try {
            TraktApi.scrobble(clientId(ctx), token, action, media, progressPct)
        } catch (_: Exception) {
        }
    }
}
