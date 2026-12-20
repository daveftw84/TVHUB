package com.example.tvhub

import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * The voice translator on the device, no server needed: each subtitle line (or live caption) is translated
 * (Claude or the on-device translator, per Settings > Translation engine) and read aloud in your language by
 * the TV's text-to-speech voice, with the original sound lowered while it speaks. Used for "AI dub" when no
 * dubbing server is set up, or always when "AI voice made by" is "This device". Works on Plex and Live TV.
 */
object VoiceDub {
    val engines = listOf("auto" to "Automatic", "device" to "This device", "server" to "TV Hub server / PC (free voices)", "elevenlabs" to "ElevenLabs on the PC (original voices)")
    const val ENGINE = "dub_engine"
    val on: Boolean get() = AiDub.lang != "off" && Opt.str(ENGINE, "auto") !in setOf("server", "elevenlabs") && !AiDub.on
}

@Composable
fun BoxScope.VoiceDubber(player: Player) {
    if (!VoiceDub.on) return
    val ctx = LocalContext.current
    val lang = AiDub.lang
    val main = remember { Handler(Looper.getMainLooper()) }
    var ready by remember { mutableStateOf(false) }
    val pending = remember { java.util.concurrent.atomic.AtomicInteger(0) }
    val lines = remember { Channel<String>(Channel.CONFLATED) }
    val tts = remember {
        var t: TextToSpeech? = null
        t = TextToSpeech(ctx.applicationContext) { st ->
            if (st == TextToSpeech.SUCCESS) main.post {
                val ok = t?.setLanguage(Locale.forLanguageTag(lang)) ?: TextToSpeech.LANG_NOT_SUPPORTED
                if (ok == TextToSpeech.LANG_MISSING_DATA || ok == TextToSpeech.LANG_NOT_SUPPORTED) {
                    android.widget.Toast.makeText(ctx, Ui.tr("This TV has no ${Locale.forLanguageTag(lang).getDisplayLanguage(Locale.ENGLISH)} voice. Install one in Android Settings > Text-to-speech."), android.widget.Toast.LENGTH_LONG).show()
                } else ready = true
            }
        }
        t
    }
    DisposableEffect(Unit) {
        // Subtitles feed the voice: prefer ones in your language (no translation needed), else any.
        val before = player.trackSelectionParameters
        player.trackSelectionParameters = before.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setPreferredTextLanguage(lang).setSelectUndeterminedTextLanguage(true).build()
        // Back to the volume it had (muted stays muted), and nothing changes after the dub is turned off.
        val base = player.volume
        var gone = false
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) { main.post { if (!gone) player.volume = base * 0.25f } }
            override fun onDone(id: String?) { pending.decrementAndGet(); main.post { if (!gone && pending.get() <= 0) player.volume = base } }
            @Deprecated("") override fun onError(id: String?) { pending.decrementAndGet(); main.post { if (!gone && pending.get() <= 0) player.volume = base } }
        })
        val l = object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) {
                val text = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString(" ").replace(Regex("<[^>]+>|\\[[^]]*]|♪"), " ").trim()
                if (text.isNotEmpty()) lines.trySend(text)
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (!isPlaying) { tts.stop(); pending.set(0); player.volume = base } }
        }
        player.addListener(l)
        onDispose { gone = true; player.removeListener(l); tts.stop(); tts.shutdown(); player.volume = base; lines.close() }
    }
    LaunchedEffect(ready) {
        if (!ready) return@LaunchedEffect
        var last = ""
        for (raw in lines) {
            if (raw == last) continue
            last = raw
            val said = withContext(Dispatchers.IO) { LiveTranslate.translate(raw, lang) }
            if (!player.isPlaying) continue
            // Running behind (long lines): drop what's queued rather than drift away from the picture.
            tts.setSpeechRate(if (said.length > 90) 1.2f else 1.05f)
            val behind = pending.get() >= 2
            if (behind) pending.set(0)
            pending.incrementAndGet()
            tts.speak(said, if (behind) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "l" + System.nanoTime())
        }
    }
}
