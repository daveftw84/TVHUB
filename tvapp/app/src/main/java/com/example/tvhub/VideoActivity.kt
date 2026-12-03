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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/** Full-screen player for a single video link (add-on streams, web videos). */
class VideoActivity : ComponentActivity() {
    companion object {
        /** Plays [url]: in the chosen other player (Settings > Player Behavior > Video player) or in TV Hub. */
        fun play(ctx: Context, url: String, title: String) {
            if (ExternalPlayer.on) { ExternalPlayer.toastIf(ctx, ExternalPlayer.play(ctx, Uri.parse(url), title)); return }
            ctx.startActivity(Intent(ctx, VideoActivity::class.java).setData(Uri.parse(url)).putExtra("title", title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: run { finish(); return }
        Kids.logWatch("Video: " + (intent.getStringExtra("title") ?: uri.host ?: ""))
        setContent { Box(Modifier.fillMaxSize().background(Color.Black)) { SimplePlayer(uri) } }
    }
}
