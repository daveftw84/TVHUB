package com.example.tvhub

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** Full-screen player for a single video link (add-on streams, web videos). */
class VideoActivity : ComponentActivity() {
    /** A video waiting its turn (the following episodes of a provider series). */
    data class Queued(val url: String, val title: String, val trakt: TraktMedia?,
                      val episode: String = "", val image: String? = null, val plot: String? = null)

    companion object {
        /** The episodes after the one being opened; handed to the next VideoActivity, then cleared. */
        @Volatile private var pending: List<Queued> = emptyList()

        /**
         * Plays [url]: in the chosen other player (Settings > Player Behavior > Video player) or in TV Hub. A video found
         * on a web page is asked for as that page would ([page] as the Referer, the browser's [ua]).
         */
        fun play(ctx: Context, url: String, title: String, page: String? = null, ua: String? = null, trakt: TraktMedia? = null,
                 next: List<Queued> = emptyList()) {
            pending = next
            if (ExternalPlayer.on) { ExternalPlayer.toastIf(ctx, ExternalPlayer.play(ctx, Uri.parse(url), title)); return }
            ctx.startActivity(Intent(ctx, VideoActivity::class.java).setData(Uri.parse(url)).putExtra("title", title)
                .putExtra("page", page).putExtra("ua", ua).putExtra("trakt", trakt?.toJson()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: run { finish(); return }
        Kids.logWatch("Video: " + (intent.getStringExtra("title") ?: uri.host ?: ""))
        val page = intent.getStringExtra("page")
        val headers = if (page.isNullOrEmpty()) emptyMap() else mapOf("Referer" to page, "Origin" to (Uri.parse(page).let { "${it.scheme}://${it.host}" }))
        val ua = intent.getStringExtra("ua")
        // Trakt (when signed in), not for kids profiles.
        val trakt = TraktMedia.fromJson(intent.getStringExtra("trakt"))?.takeIf { !Profiles.kids }
        val queue = pending.map { q -> q.copy(trakt = q.trakt?.takeIf { !Profiles.kids }) }
        pending = emptyList()
        val first = Queued(uri.toString(), intent.getStringExtra("title") ?: "", trakt)
        setContent {
            var cur by remember { mutableStateOf(first) }
            var rest by remember { mutableStateOf(queue) }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                // A new player per episode, so Trakt and resume work for each one.
                key(cur.url) {
                    SimplePlayer(Uri.parse(cur.url), headers, ua, cur.trakt, upNext = rest.firstOrNull(),
                        onNext = { rest.firstOrNull()?.let { n -> Kids.logWatch("Video: " + n.title); cur = n; rest = rest.drop(1) } })
                }
                BedtimeGate()
            }
        }
    }

    override fun onStart() { super.onStart(); RingDoor.screenStarted() }
    override fun onStop() { super.onStop(); RingDoor.screenStopped(this) }

    // Home while a web or add-on video plays: it keeps going in a small window, like Live TV and Plex.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (AppPrefs(this).autoPip) Pip.enter(this)
    }
}
