package com.example.tvhub

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import org.json.JSONObject
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import java.net.HttpURLConnection
import java.net.URL

/**
 * Watch Together for Plex: one TV Hub hosts (the one that starts it), everyone else's TV Hub on the same
 * Wi-Fi plays the same title from Plex and follows the host's play, pause and seeking; anyone can pause.
 * (Plex's own Watch Together runs on Plex's servers and isn't open to other apps.)
 */
object Together {
    data class State(val ratingKey: String, val title: String, val posMs: Long, val playing: Boolean, val at: Long, val host: String)

    /** Hosting: what this device is playing for the group. */
    @Volatile var hosting: State? = null
        private set
    /** Joined: the host's address (http://ip:port). */
    var joined by mutableStateOf<String?>(null)
        private set
    var joinedTitle by mutableStateOf<String?>(null)
        private set
    /** A pause/play/seek someone in the group asked for (the host's player picks it up). */
    @Volatile var request: JSONObject? = null

    fun host(ratingKey: String, title: String) {
        joined = null
        hosting = State(ratingKey, title, 0, true, System.currentTimeMillis(), CastHub.deviceName)
    }
    fun stop() { hosting = null; joined = null; joinedTitle = null }

    fun update(p: Player) {
        val h = hosting ?: return
        hosting = h.copy(posMs = p.currentPosition, playing = p.isPlaying, at = System.currentTimeMillis())
    }

    fun stateJson(): JSONObject = hosting?.let {
        JSONObject().put("active", true).put("ratingKey", it.ratingKey).put("title", it.title).put("pos", it.posMs)
            .put("playing", it.playing).put("at", it.at).put("now", System.currentTimeMillis()).put("host", it.host)
    } ?: JSONObject().put("active", false)

    fun join(base: String, title: String) { hosting = null; joined = base; joinedTitle = title }

    /** The host's state, or null when it isn't hosting any more. Call off the main thread. */
    fun fetch(base: String): State? = try {
        val c = URL("$base/together").openConnection() as HttpURLConnection
        c.connectTimeout = 2_000; c.readTimeout = 2_000
        val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        if (!o.optBoolean("active")) null else {
            // Where the host is now, allowing for the time the answer took.
            val drift = if (o.optBoolean("playing")) (o.optLong("now") - o.optLong("at")).coerceIn(0, 5_000) else 0
            State(o.getString("ratingKey"), o.optString("title"), o.optLong("pos") + drift, o.optBoolean("playing"), System.currentTimeMillis(), o.optString("host"))
        }
    } catch (_: Exception) { null }

    /** Ask the host to play, pause or seek (for everyone). */
    fun control(base: String, action: String, posMs: Long) {
        try {
            val c = URL("$base/together/control").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 2_000; c.readTimeout = 2_000
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(JSONObject().put("action", action).put("pos", posMs).toString().toByteArray()) }
            c.responseCode
        } catch (_: Exception) {}
    }

    /** Keeps [p] in step: hosts publish; guests follow the host (seek if more than 2 s apart). */
    suspend fun keepInSync(p: Player) {
        var lastPlaying = p.isPlaying
        while (true) {
            if (hosting != null) {
                request?.let { r ->
                    request = null
                    when (r.optString("action")) {
                        "pause" -> p.pause(); "play" -> p.play()
                        "seek" -> p.seekTo(r.optLong("pos"))
                    }
                }
                update(p)
            }
            val base = joined
            if (base != null) {
                // A guest pausing or playing asks the host, so it happens for everyone.
                if (p.isPlaying != lastPlaying) control(base, if (p.isPlaying) "play" else "pause", p.currentPosition)
                val s = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { fetch(base) }
                if (s != null) {
                    if (kotlin.math.abs(p.currentPosition - s.posMs) > 2_000) p.seekTo(s.posMs)
                    if (s.playing && !p.isPlaying) p.play() else if (!s.playing && p.isPlaying) p.pause()
                }
            }
            lastPlaying = p.isPlaying
            kotlinx.coroutines.delay(1_000)
        }
    }
}

/** "Watch Together" on a title page: host it for the group, or join a session on another TV Hub. */
@androidx.compose.runtime.Composable
fun WatchTogetherDialog(vm: PlexViewModel, item: PlexItem, onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var sessions by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<List<Pair<CastSend.Tv, Together.State>>?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        sessions = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            CastSend.discover(ctx).mapNotNull { tv -> Together.fetch(tv.base)?.let { tv to it } }
        }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { androidx.compose.material3.Text("👥 Watch Together") },
        text = {
            androidx.compose.foundation.layout.Column {
                androidx.compose.material3.Text("Everyone on this Wi-Fi with TV Hub watches in sync: play, pause and skipping happen for all. " +
                    "Each device plays from Plex, so everyone needs access to this server.", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(10.dp))
                androidx.compose.material3.Button(onClick = {
                    Together.host(item.ratingKey.orEmpty(), item.displayTitle); onClose(); vm.play(item)
                }, modifier = androidx.compose.ui.Modifier.fillMaxWidth().focusRing(ButtonShape)) { androidx.compose.material3.Text("▶ Start \"${item.displayTitle}\" for the group") }
                androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(10.dp))
                androidx.compose.material3.Text("Sessions nearby", style = androidx.compose.material3.MaterialTheme.typography.titleSmall)
                when {
                    sessions == null -> androidx.compose.material3.Text("Looking…")
                    sessions!!.isEmpty() -> androidx.compose.material3.Text("None right now.", style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
                }
                sessions.orEmpty().forEach { (tv, st) ->
                    androidx.compose.material3.OutlinedButton(onClick = {
                        Together.join(tv.base, st.title); onClose()
                        scope.launch { if (!vm.playByKey(st.ratingKey, st.posMs)) android.widget.Toast.makeText(ctx, "This title isn't on your Plex server.", android.widget.Toast.LENGTH_LONG).show() }
                    }, modifier = androidx.compose.ui.Modifier.fillMaxWidth().focusRing(ButtonShape)) { androidx.compose.material3.Text("Join ${st.host}: ${st.title}") }
                }
                if (Together.hosting != null || Together.joined != null) androidx.compose.material3.TextButton(onClick = { Together.stop(); onClose() },
                    modifier = androidx.compose.ui.Modifier.focusRing(ButtonShape)) { androidx.compose.material3.Text("Leave Watch Together") }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onClose, modifier = androidx.compose.ui.Modifier.focusRing(ButtonShape)) { androidx.compose.material3.Text("Close") } },
    )
}
