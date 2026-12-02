package com.example.tvhub

import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Party mode: the assistant is the DJ. It picks the songs, TV Hub plays them back to back with full-screen
 * visuals and lyrics, and the DJ's voice introduces the party and the next song (spoken by the device's
 * text-to-speech, over the music).
 */
object PartyMode {
    var active by mutableStateOf(false)
        private set
    var vibe by mutableStateOf("")
        private set
    private var tts: TextToSpeech? = null

    private fun say(ctx: Context, text: String) {
        if (text.isBlank()) return
        val t = tts
        if (t != null) { t.speak(text, TextToSpeech.QUEUE_ADD, null, "dj" + System.nanoTime()); return }
        tts = TextToSpeech(ctx.applicationContext) { ok ->
            if (ok == TextToSpeech.SUCCESS) { tts?.language = Locale.getDefault(); tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "dj") }
        }
    }

    /** Finds each "Artist - Title" on YouTube Music, then starts the party. Blocking search; call off the main thread. */
    fun findSongs(requests: List<String>): List<Song> =
        requests.take(40).mapNotNull { q -> runCatching { Music.searchAll(q).songs.firstOrNull() }.getOrNull() }.distinctBy { it.url }

    fun start(ctx: Context, songs: List<Song>, intro: String, theVibe: String) {
        if (songs.isEmpty()) return
        vibe = theVibe
        active = true
        MusicPlayer.playAll(ctx, songs)
        say(ctx, intro)
    }

    fun stop() {
        active = false
        MusicPlayer.stop()
        tts?.stop()
    }

    /** "Up next" between songs, like a radio DJ. */
    fun announce(ctx: Context, song: Song) = say(ctx, listOf("Up next", "Here's", "Keep it going with", "Now playing").random() + ": ${song.title} by ${song.artist}")
}

/** The party screen: visuals, the song and its lyrics (karaoke size), with the DJ announcing each song. */
@Composable
fun PartyScreen(onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val song = MusicPlayer.current ?: run { LaunchedEffect(Unit) { delay(3000); if (MusicPlayer.current == null) onClose() }; return }
    var pos by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) { while (true) { pos = runCatching { MusicPlayer.player.currentPosition }.getOrDefault(0L); delay(200) } }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(song.url) { if (!first) PartyMode.announce(ctx, song); first = false }
    Box(Modifier.fillMaxSize()) { MusicStage(song, pos, karaoke = false) { PartyMode.stop(); onClose() } }
}
