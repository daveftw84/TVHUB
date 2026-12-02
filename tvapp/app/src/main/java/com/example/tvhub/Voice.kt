package com.example.tvhub

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject

/** "Play …" said on a watch (or sent by a phone): the TV finds it and plays it. */
object Voice {
    var pending by mutableStateOf<String?>(null)
    fun done() { pending = null }
}

/**
 * On the phone: receives the watch's voice requests and remote buttons, and passes them to the TV
 * running TV Hub on the same Wi-Fi (the one used last, else the first found).
 */
class WatchRelayService : WearableListenerService() {
    override fun onMessageReceived(e: MessageEvent) {
        val text = String(e.data)
        val prefs = getSharedPreferences("tvhub", Context.MODE_PRIVATE)
        val base = prefs.getString("watch_tv", null)?.takeIf { reachable(it) }
            ?: CastSend.discover(this).firstOrNull()?.base?.also { prefs.edit().putString("watch_tv", it).apply() }
            ?: return
        when (e.path) {
            "/tvhub/voice" -> post("$base/voice", JSONObject().put("q", text))
            "/tvhub/key" -> {
                val key = when (text) {
                    "channel_up" -> "chup"; "channel_down" -> "chdown"; "play_pause" -> "play"
                    "volume_up" -> "volup"; "volume_down" -> "voldown"; "back" -> "back"
                    "home" -> { post("$base/voice", JSONObject().put("q", "home")); return }
                    else -> return
                }
                post("$base/remote", JSONObject().put("key", key))
            }
        }
    }

    private fun reachable(base: String) = try {
        (java.net.URL("$base/tvhub").openConnection() as java.net.HttpURLConnection).run { connectTimeout = 1500; readTimeout = 1500; responseCode == 200 }
    } catch (_: Exception) { false }

    private fun post(url: String, body: JSONObject) {
        try {
            val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 3000; c.readTimeout = 3000
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            c.responseCode
        } catch (_: Exception) {}
    }
}
