package com.example.tvhub

import com.anthropic.core.JsonValue
import com.anthropic.models.messages.JsonOutputFormat
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Translation with Claude, straight from the device with the user's own Anthropic key (no server):
 * whole subtitle files (when no subtitle exists in the wanted language) and, when picked, live caption lines.
 */
object ClaudeTranslate {
    const val ENGINE = "translate_engine"   // auto (Claude for subtitle files when a key is set, on-device for live lines), device, claude
    val engines = listOf("auto" to "Automatic", "device" to "On the device (ML Kit / LibreTranslate)", "claude" to "Claude (your AI key)")
    val available: Boolean get() = AiPicks.apiKey.isNotEmpty()
    val forFiles: Boolean get() = available && Opt.str(ENGINE, "auto") != "device"
    val forLines: Boolean get() = available && Opt.str(ENGINE, "auto") == "claude"

    private val schema = JsonOutputFormat.Schema.builder()
        .putAdditionalProperty("type", JsonValue.from("object"))
        .putAdditionalProperty("properties", JsonValue.from(mapOf("t" to mapOf("type" to "array", "items" to mapOf("type" to "string")))))
        .putAdditionalProperty("required", JsonValue.from(listOf("t")))
        .putAdditionalProperty("additionalProperties", JsonValue.from(false))
        .build()

    private fun name(code: String) = java.util.Locale.forLanguageTag(code).getDisplayLanguage(java.util.Locale.ENGLISH).ifEmpty { code }

    /** Translates [lines] to [to] in one request (blocking). Null when it fails or the count doesn't match. */
    fun batch(lines: List<String>, to: String, context: String = "subtitles of a movie or TV show"): List<String>? {
        if (lines.isEmpty()) return emptyList()
        val params = MessageCreateParams.builder().cacheControl(AiPicks.CACHE)
            .model(AiPicks.MODEL)
            .maxTokens(16000L)
            .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).format(JsonOutputFormat.builder().schema(schema).build()).build())
            .putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
            .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
            .system("You translate $context into natural, spoken ${name(to)}, the way professional subtitles read. Return exactly one translation per " +
                "input line, in the same order, in the array t. Keep line breaks inside a line, names, and tags like <i></i> or {\\an8}. Keep lines short. " +
                "If a line is already in ${name(to)} or is only sounds/music symbols, return it unchanged.")
            .addUserMessage(JSONArray(lines).toString())
            .build()
        val msg = runCatching { AiPicks.client().messages().create(params) }.getOrNull() ?: return null
        val text = msg.content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString("")
        val a = runCatching { JSONObject(text).getJSONArray("t") }.getOrNull() ?: return null
        if (a.length() != lines.size) return null
        return (0 until a.length()).map { a.getString(it) }
    }

    /** One live caption line (blocking). */
    fun line(text: String, to: String): String? = batch(listOf(text), to, "live TV captions")?.firstOrNull()

    /**
     * A translated copy of an SRT or VTT subtitle file (blocking; ~1 request per 120 lines, a feature film is ~10).
     * Returns null when it fails.
     */
    fun file(src: File, to: String): File? {
        val text = runCatching { src.readText() }.getOrNull() ?: return null
        val blocks = text.replace("\r\n", "\n").split(Regex("\n{2,}"))
        // Each block: header lines (number, times) then text lines.
        val parts = blocks.map { b ->
            val lines = b.split('\n')
            val t = lines.indexOfFirst { "-->" in it }
            if (t < 0) Triple(b, "", false) else Triple(lines.take(t + 1).joinToString("\n"), lines.drop(t + 1).joinToString("\n"), true)
        }
        val texts = parts.filter { it.third && it.second.isNotBlank() }.map { it.second }
        val out = ArrayList<String>(texts.size)
        for (chunk in texts.chunked(120)) out += batch(chunk, to) ?: return null
        var i = 0
        val joined = parts.joinToString("\n\n") { (head, body, cue) -> if (cue && body.isNotBlank()) head + "\n" + out[i++] else if (cue) head else head }
        return File(src.parentFile, src.nameWithoutExtension + ".$to." + src.extension).apply { writeText(joined + "\n") }
    }
}
