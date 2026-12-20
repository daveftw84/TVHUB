package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.common.text.CueGroup
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * AI subtitle translation while you watch: Plex subtitles and live TV captions turned into your language.
 * On the device with Google's ML Kit (free, works offline once the language is downloaded); on devices
 * without Google services (Fire TV) through a LibreTranslate server (your TV Hub server bundle has one).
 */
object LiveTranslate {
    /** Target language code, or "off". */
    val target: String get() = LangMode.translateTarget(Opt.str("translate_to", "off"))
    val on: Boolean get() = target != "off"

    val languages = listOf("off" to "Off", "es" to "Spanish", "en" to "English", "fr" to "French", "pt" to "Portuguese", "de" to "German",
        "it" to "Italian", "ar" to "Arabic", "hi" to "Hindi", "zh" to "Chinese", "ja" to "Japanese", "ko" to "Korean", "ru" to "Russian",
        "tl" to "Filipino", "vi" to "Vietnamese", "pl" to "Polish", "tr" to "Turkish")

    private val cache = object : LinkedHashMap<String, String>(512, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>?) = size > 2000
    }
    private var mlkitBroken = false
    private val translators = HashMap<String, com.google.mlkit.nl.translate.Translator>()

    /** The LibreTranslate server: Settings, else your game server's address on port 5000. */
    private fun server(): String? {
        if (PcHub.paired) return PcHub.base
        val typed = Opt.str("translate_server", "").trim()
        if (typed.isNotEmpty()) return (if (typed.startsWith("http")) typed else "http://$typed").trimEnd('/')
        val game = Opt.str("game_server", "").trim().ifEmpty { return null }
        val host = game.substringAfter("://").substringBefore("/").substringBefore(":")
        return "http://$host:5000"
    }

    /** Translates one line (blocking; call off the main thread). Returns the original if it can't. */
    fun translate(text: String, to: String = target): String {
        val clean = text.trim()
        if (clean.isEmpty() || to == "off") return text
        val k = "$to|$clean"
        synchronized(cache) { cache[k] }?.let { return it }
        if (ClaudeTranslate.forLines) ClaudeTranslate.line(clean, to)?.let { synchronized(cache) { cache[k] = it }; return it }
        val out = (if (!mlkitBroken) runCatching { mlkit(clean, to) }.onFailure { if (it !is java.util.concurrent.TimeoutException) mlkitBroken = true }.getOrNull() else null)
            ?: runCatching { libre(clean, to) }.getOrNull() ?: return text
        synchronized(cache) { cache[k] = out }
        return out
    }

    // One identifier for every line (a new client per subtitle line was never closed).
    private val langId by lazy { LanguageIdentification.getClient() }
    private fun mlkit(text: String, to: String): String? {
        val src = Tasks.await(langId.identifyLanguage(text), 3, TimeUnit.SECONDS)
        if (src == "und" || src == to) return text
        val from = TranslateLanguage.fromLanguageTag(src) ?: return null
        val dest = TranslateLanguage.fromLanguageTag(to) ?: return null
        val t = synchronized(translators) {
            translators.getOrPut("$from>$dest") { Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(dest).build()) }
        }
        Tasks.await(t.downloadModelIfNeeded(), 120, TimeUnit.SECONDS)   // once per language pair (~30 MB)
        return Tasks.await(t.translate(text), 5, TimeUnit.SECONDS)
    }

    private fun libre(text: String, to: String): String? {
        val base = server() ?: return null
        val body = JSONObject().put("q", text).put("source", "auto").put("target", to).put("format", "text")
        val req = okhttp3.Request.Builder().url("$base/translate").header("X-TVHub-Token", PcHub.token)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        Net.client(10).newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            return JSONObject(r.body?.string().orEmpty()).optString("translatedText").ifEmpty { null }
        }
    }
}

/**
 * The translated subtitles drawn over the video (the player's own subtitles are hidden while this is on).
 * Put it inside the Box that holds the video.
 */
@Composable
fun BoxScope.TranslatedCaptions(player: Player) {
    if (!LiveTranslate.on) return
    var source by remember { mutableStateOf("") }
    var shown by remember { mutableStateOf("") }
    DisposableEffect(player) {
        val l = object : Player.Listener {
            override fun onCues(cueGroup: CueGroup) { source = cueGroup.cues.mapNotNull { it.text?.toString() }.joinToString("\n") }
        }
        player.addListener(l)
        onDispose { player.removeListener(l) }
    }
    LaunchedEffect(source) {
        if (source.isBlank()) { shown = ""; return@LaunchedEffect }
        shown = withContext(Dispatchers.IO) { LiveTranslate.translate(source) }
    }
    if (shown.isNotBlank()) {
        Text(shown, color = Color.White, fontSize = 22.sp, textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.BottomCenter).padding(start = 40.dp, end = 40.dp, bottom = 56.dp)
                .clip(RoundedCornerShape(6.dp)).background(Color(0xBB000000)).padding(horizontal = 12.dp, vertical = 6.dp))
    }
}
