package com.example.tvhub

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import com.anthropic.core.JsonValue
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * TV Hub in Spanish. Every on-screen text goes through [tr]: the app's own English text (listed at build time in
 * assets/ui_strings.json) is shown in Spanish; titles, channel names and anything else from your sources are left
 * as they are. Menus and settings ship translated (assets/ui_es.json); the rest is translated once (with your
 * Claude key: all of it in one go, best quality; otherwise on the device / your server's LibreTranslate as each
 * text appears) and saved, so it's instant from then on.
 */
object Ui {
    const val KEY = "ui_language"   // auto (Spanish mode or the device's language), en, es

    /** Bumped when translations arrive or the language changes, so screens redraw. */
    var version by mutableIntStateOf(0)
        private set

    val spanish: Boolean get() = when (runCatching { Opt.str(KEY, "auto") }.getOrDefault("auto")) {
        "es" -> true
        "en" -> false
        else -> LangMode.spanish || java.util.Locale.getDefault().language == "es"
    }

    private lateinit var app: Context
    private var known: Set<String> = emptySet()                       // the app's English texts
    private val dict = HashMap<String, String>()                      // English -> Spanish
    private var templates: List<Triple<String, Regex, String>> = emptyList()   // template, matcher, literal prefix
    private val memo = object : LinkedHashMap<String, String>(1024, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, String>?) = size > 6000
    }
    private val missing = LinkedHashSet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var fillJob: Job? = null
    private fun learnedFile() = File(app.filesDir, "ui_es_learned.json")

    fun load(ctx: Context) {
        app = ctx.applicationContext
        scope.launch { loadNow() }
    }

    /** For alarms, services and other places that may run before the app's screen: loads the texts now (blocking). */
    fun ensure(ctx: Context) {
        if (::app.isInitialized && known.isNotEmpty()) return
        app = ctx.applicationContext
        runCatching { loadNow() }
    }

    @Synchronized private fun loadNow() {
        run {
            val list = runCatching { JSONArray(app.assets.open("ui_strings.json").bufferedReader().use { it.readText() }) }.getOrNull()
            val all = list?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            fun merge(o: JSONObject) = o.keys().forEach { k -> dict[k] = o.getString(k) }
            synchronized(dict) {
                runCatching { merge(JSONObject(app.assets.open("ui_es.json").bufferedReader().use { it.readText() })) }
                runCatching { merge(JSONObject(learnedFile().readText())) }
            }
            known = all.toHashSet() + dict.keys
            templates = (all + dict.keys).filter { "{0}" in it }.distinct().map { t ->
                val parts = t.split(Regex("\\{\\d+\\}"))
                Triple(t, Regex(parts.joinToString("(.+?)") { Regex.escape(it) }, RegexOption.DOT_MATCHES_ALL), parts.first())
            }.sortedByDescending { it.first.length }
            synchronized(memo) { memo.clear() }
            version++
            if (spanish) translateAll()
        }
    }

    /** Called when the language setting or Spanish mode changes. */
    fun changed() {
        synchronized(memo) { memo.clear() }
        version++
        if (spanish && ::app.isInitialized) translateAll()
    }

    /** [s] in the interface language, with {0}, {1}… filled from [args]. */
    fun tr(s: String, vararg args: Any?): String =
        args.foldIndexed(tr(s)) { i, acc, v -> acc.replace("{$i}", v.toString()) }

    /** [s] in the interface language. */
    fun tr(s: String): String {
        if (s.isEmpty() || !spanish || known.isEmpty()) return s
        synchronized(memo) { memo[s]?.let { return it } }
        val out = lookup(s)
        synchronized(memo) { memo[s] = out }
        return out
    }

    private fun lookup(s: String): String {
        val trimmed = s.trim()
        synchronized(dict) { dict[trimmed]?.let { return s.replace(trimmed, it) } }
        if (trimmed in known) { want(trimmed); return s }
        // A text made from a template ("Playing {0} from {1} min").
        for ((t, re, prefix) in templates) {
            if (prefix.isNotEmpty() && !trimmed.startsWith(prefix)) continue
            val m = re.matchEntire(trimmed) ?: continue
            val es = synchronized(dict) { dict[t] } ?: run { want(t); return s }
            var r = es
            m.groupValues.drop(1).forEachIndexed { i, v -> r = r.replace("{$i}", v) }
            return s.replace(trimmed, r)
        }
        return s
    }

    private fun want(t: String) {
        synchronized(missing) { if (!missing.add(t)) return }
        if (fillJob?.isActive != true) fillJob = scope.launch { delay(1500); fill() }
    }

    /** Menus ship translated (built in at build time), so AI is only used here if a parent turns it on for text added since. */
    private val aiOn: Boolean get() = AiPicks.apiKey.isNotEmpty() && Opt.bool("ui_ai", false)

    /** With AI on: translate every text of the app now (one time), so the whole interface is Spanish at once. */
    private fun translateAll() {
        if (!aiOn) return
        val todo = synchronized(dict) { known.filter { it !in dict } }
        if (todo.isEmpty()) return
        synchronized(missing) { missing.addAll(todo) }
        if (fillJob?.isActive != true) fillJob = scope.launch { fill() }
    }

    private suspend fun fill() {
        while (true) {
            val batch = synchronized(missing) { missing.take(120).also { missing.removeAll(it.toSet()) } }
            if (batch.isEmpty()) break
            val got = runCatching { if (aiOn) withClaude(batch) else onDevice(batch) }.getOrDefault(emptyMap())
            // Keep only translations that kept every {n} placeholder.
            val good = got.filter { (en, es) -> Regex("\\{\\d+\\}").findAll(en).map { it.value }.toSet() == Regex("\\{\\d+\\}").findAll(es).map { it.value }.toSet() && es.isNotBlank() }
            if (good.isNotEmpty()) {
                synchronized(dict) { dict.putAll(good) }
                save(good)
                synchronized(memo) { memo.clear() }
                version++
            }
        }
    }

    private fun save(more: Map<String, String>) = runCatching {
        val f = learnedFile()
        val o = runCatching { JSONObject(f.readText()) }.getOrDefault(JSONObject())
        more.forEach { (k, v) -> o.put(k, v) }
        f.writeText(o.toString())
    }

    private val schema = JsonOutputFormat.Schema.builder()
        .putAdditionalProperty("type", JsonValue.from("object"))
        .putAdditionalProperty("properties", JsonValue.from(mapOf("es" to mapOf("type" to "array", "items" to mapOf("type" to "string")))))
        .putAdditionalProperty("required", JsonValue.from(listOf("es")))
        .putAdditionalProperty("additionalProperties", JsonValue.from(false))
        .build()

    private fun withClaude(batch: List<String>): Map<String, String> {
        val params = MessageCreateParams.builder().cacheControl(AiPicks.CACHE)
            .forTask(AiModels.Task.MENUS)
            .maxTokens(16000L)
            .outputConfig(OutputConfig.builder().effort(AiModels.effort(AiModels.Task.MENUS)).format(JsonOutputFormat.builder().schema(schema).build()).build())
            .system("You translate the interface of TV Hub, a TV app (live TV, Plex, Trakt, YouTube, games), from English to natural Latin American Spanish, " +
                "the way Netflix and Android TV word their Spanish menus. Return the translations in the same order, one per input. Keep {0}, {1}... " +
                "placeholders, emoji, symbols (▶ ⋯ ‹ ›), line breaks and product names (TV Hub, Plex, Trakt, YouTube, Netflix, Xtream Codes, Fire TV, Shield, " +
                "IMDb, TVDB, Claude) exactly. Keep it short enough for buttons when the English is short. Use 'tú'.")
            .addUserMessage(JSONArray(batch).toString())
            .build()
        val msg = AiPicks.client().messages().create(params)
        val text = msg.content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString("")
        val a = JSONObject(text).getJSONArray("es")
        if (a.length() != batch.size) return emptyMap()
        return batch.indices.associate { batch[it] to a.getString(it) }
    }

    /** No Claude key: ML Kit on the device (or the server's LibreTranslate on Fire TV), placeholders protected. */
    private fun onDevice(batch: List<String>): Map<String, String> = batch.associateWith { en ->
        val protected = en.replace(Regex("\\{(\\d+)\\}")) { "[${it.groupValues[1]}]" }
        LiveTranslate.translate(protected, "es").replace(Regex("\\[\\s*(\\d+)\\s*\\]")) { "{${it.groupValues[1]}}" }
    }.filter { (en, es) -> es != en }
}

/** Every Text in TV Hub: the material Text, with the app's own words in the interface language. */
@Composable
fun Text(
    text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, fontSize: TextUnit = TextUnit.Unspecified,
    fontStyle: FontStyle? = null, fontWeight: FontWeight? = null, fontFamily: FontFamily? = null, letterSpacing: TextUnit = TextUnit.Unspecified,
    textDecoration: TextDecoration? = null, textAlign: TextAlign? = null, lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip, softWrap: Boolean = true, maxLines: Int = Int.MAX_VALUE, minLines: Int = 1,
    onTextLayout: ((TextLayoutResult) -> Unit)? = null, style: TextStyle = androidx.compose.material3.LocalTextStyle.current,
) {
    Ui.version   // redraw when translations arrive
    androidx.compose.material3.Text(Ui.tr(text), modifier, color, fontSize, fontStyle, fontWeight, fontFamily, letterSpacing, textDecoration, textAlign,
        lineHeight, overflow, softWrap, maxLines, minLines, onTextLayout, style)
}

@Composable
fun Text(
    text: AnnotatedString, modifier: Modifier = Modifier, color: Color = Color.Unspecified, fontSize: TextUnit = TextUnit.Unspecified,
    fontStyle: FontStyle? = null, fontWeight: FontWeight? = null, fontFamily: FontFamily? = null, letterSpacing: TextUnit = TextUnit.Unspecified,
    textDecoration: TextDecoration? = null, textAlign: TextAlign? = null, lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip, softWrap: Boolean = true, maxLines: Int = Int.MAX_VALUE, minLines: Int = 1,
    inlineContent: Map<String, androidx.compose.foundation.text.InlineTextContent> = emptyMap(),
    onTextLayout: (TextLayoutResult) -> Unit = {}, style: TextStyle = androidx.compose.material3.LocalTextStyle.current,
) = androidx.compose.material3.Text(text, modifier, color, fontSize, fontStyle, fontWeight, fontFamily, letterSpacing, textDecoration, textAlign,
    lineHeight, overflow, softWrap, maxLines, minLines, inlineContent, onTextLayout, style)
