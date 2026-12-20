package com.example.tvhub

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Plex's live notifications while TV Hub is open (the same connection the official apps keep:
 * /:/websockets/notifications). The server says when a title was added, changed or removed, when something is
 * played, paused or stopped on any device, and when a library scan ends, so the saved library list and Continue
 * Watching stay current without reading the whole library again. Reconnects on its own when the connection drops.
 */
class PlexLive(private val scope: CoroutineScope, private val onEvent: (Event) -> Unit) {
    sealed class Event {
        /** A movie (1), show (2), season (3) or episode (4) finished being added or updated. */
        data class Changed(val section: String?, val ratingKey: String, val type: Int) : Event()
        data class Removed(val ratingKey: String) : Event()
        /** Something was played, paused or stopped (here or on another device): Continue Watching moves. */
        object Playback : Event()
        /** A library scan or refresh finished. */
        data class ScanDone(val section: String?) : Event()
    }

    private var socket: WebSocket? = null
    private var server: PlexServer? = null
    private var retry: Job? = null
    private var failures = 0
    private val client by lazy { Net.client().newBuilder().readTimeout(0, TimeUnit.SECONDS).pingInterval(30, TimeUnit.SECONDS).build() }

    fun start(s: PlexServer, clientId: String) {
        if (server == s && socket != null) return
        stop()
        server = s
        open(s, clientId)
    }

    fun stop() {
        server = null
        retry?.cancel()
        socket?.close(1000, null)
        socket = null
    }

    private fun open(s: PlexServer, clientId: String) {
        val req = runCatching {
            Request.Builder().url(s.url.trimEnd('/') + "/:/websockets/notifications?X-Plex-Token=" + s.token)
                .header("X-Plex-Client-Identifier", clientId).header("X-Plex-Token", s.token).build()
        }.getOrNull() ?: return
        socket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { failures = 0 }
            override fun onMessage(webSocket: WebSocket, text: String) { runCatching { parse(text) } }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = again(webSocket, s, clientId)
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = again(webSocket, s, clientId)
            // The server closing (a restart): finish the close so onClosed runs and we reconnect.
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null) }
        })
    }

    /** Dropped (server restarted, Wi-Fi blipped): try again, waiting longer each time (up to 5 minutes). */
    private fun again(ws: WebSocket, s: PlexServer, clientId: String) {
        if (ws !== socket || server != s) return
        socket = null
        failures++
        retry?.cancel()
        retry = scope.launch {
            delay((5_000L shl (failures - 1).coerceAtMost(6)).coerceAtMost(300_000L))
            if (server == s && socket == null) open(s, clientId)
        }
    }

    private fun parse(text: String) {
        val c = JSONObject(text).optJSONObject("NotificationContainer") ?: return
        when (c.optString("type")) {
            "timeline" -> c.optJSONArray("TimelineEntry")?.let { a ->
                for (i in 0 until a.length()) {
                    val e = a.optJSONObject(i) ?: continue
                    if (e.optString("identifier") != "com.plexapp.plugins.library") continue
                    val rk = e.optString("itemID")
                    if (rk.isEmpty()) continue
                    val section = e.optString("sectionID").takeIf { it.isNotEmpty() && it != "-1" }
                    when (e.optInt("state", -1)) {
                        9 -> onEvent(Event.Removed(rk))                          // deleted
                        5 -> onEvent(Event.Changed(section, rk, e.optInt("type"))) // done (added / refreshed)
                    }
                }
            }
            "playing" -> c.optJSONArray("PlaySessionStateNotification")?.let { a ->
                val states = (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("state") }
                if (states.any { it == "stopped" || it == "paused" }) onEvent(Event.Playback)
            }
            "activity" -> c.optJSONArray("ActivityNotification")?.let { a ->
                for (i in 0 until a.length()) {
                    val n = a.optJSONObject(i) ?: continue
                    val act = n.optJSONObject("Activity") ?: continue
                    val type = act.optString("type")
                    if (n.optString("event") == "ended" && (type.startsWith("library.update") || type.startsWith("library.refresh")))
                        onEvent(Event.ScanDone(act.optJSONObject("Context")?.optString("librarySectionID")?.ifEmpty { null }))
                }
            }
        }
    }
}
