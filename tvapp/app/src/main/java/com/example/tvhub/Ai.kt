package com.example.tvhub

import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.RateLimitException
import com.anthropic.models.messages.MessageCreateParams
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * One way in for text AI jobs (rows, Ask, recaps, playlists, translations, sorting). Claude when you have an Anthropic
 * key (or a paired PC); otherwise, or when Claude is busy, a free provider through [FreeAi]. Jobs that search the web or
 * read pictures stay on Claude (they call it directly).
 */
object Ai {
    /** Claude is set up (your key, or TV Hub for Windows). */
    val claude: Boolean get() = AiPicks.apiKey.isNotEmpty()
    /** Some AI is available: Claude, your own key for another provider, or the free keys built into the app. */
    val any: Boolean get() = claude || FreeAi.available
    /** Who answers text jobs, for Settings. */
    val who: String get() = if (claude) "Claude" else FreeAi.chainNames().firstOrNull() ?: Ui.tr("none")

    /**
     * The reply's text. [cache] keeps answers on the device for [ttlMs] (a failed call falls back to the saved answer).
     * Blocking; call off the main thread.
     */
    fun text(params: MessageCreateParams, cache: String? = null, ttlMs: Long = 0, route: FreeAi.Route = FreeAi.Route.QUICK): String =
        if (cache != null && ttlMs > 0) MetaDb.cached("ai:$cache", ttlMs) { fresh(params, route) } else fresh(params, route)

    private fun fresh(params: MessageCreateParams, route: FreeAi.Route): String {
        if (claude) {
            try {
                return AiPicks.client().messages().create(params).content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString("")
            } catch (e: RateLimitException) {
                if (!FreeAi.available) throw e
            } catch (e: AnthropicServiceException) {
                if (!FreeAi.available || e.statusCode() < 500) throw e
            }
        }
        return FreeAi.complete(params, route)
    }
}

/**
 * Free and bring-your-own-key AI through the OpenAI-style chat API (/chat/completions), tried in order:
 * 1. your own key (Settings › AI: Google Gemini, Groq, OpenRouter, OpenAI, or any compatible address such as Ollama),
 * 2. the free Gemini key built into the app, 3. the free Groq key, 4. the free OpenRouter key.
 * Built-in keys come from the repository's Actions secrets (GEMINI_API_KEY, GROQ_API_KEY, OPENROUTER_API_KEY), never
 * the code. A rate limit, server error or network failure moves on to the next one.
 */
object FreeAi {
    data class Provider(val id: String, val label: String, val url: String, val model: String)

    val PROVIDERS = listOf(
        Provider("gemini", "Google Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", "gemini-2.5-flash-lite"),
        Provider("groq", "Groq", "https://api.groq.com/openai/v1/chat/completions", "llama-3.3-70b-versatile"),
        Provider("openrouter", "OpenRouter", "https://openrouter.ai/api/v1/chat/completions", "openrouter/free"),
        Provider("openai", "OpenAI", "https://api.openai.com/v1/chat/completions", "gpt-4o-mini"),
        Provider("custom", "Custom address (Ollama, LM Studio…)", "", ""),
    )
    const val PROVIDER = "ai_provider"; const val KEY = "ai_provider_key"; const val MODEL = "ai_provider_model"; const val URL = "ai_provider_url"

    private data class Hop(val name: String, val url: String, val key: String, val model: String)

    /**
     * Which free model does which job. Your own key (any provider, or Claude) always goes first.
     * SEARCH: Ask and the AI list builder, fast JSON (Groq first). ROWS: AI rows, a bigger model (Gemini Flash).
     * RECAP: careful summaries (Gemini Flash, then Gemma). TRANSLATE: quick and cheap (Groq 8B first).
     * QUICK: sorting and matching jobs.
     */
    enum class Route(val order: List<Pair<String, String>>) {
        SEARCH(listOf("groq" to "llama-3.3-70b-versatile", "gemini" to "gemini-2.5-flash-lite", "openrouter" to "openrouter/free")),
        ROWS(listOf("gemini" to "gemini-2.5-flash", "openrouter" to "openrouter/free", "groq" to "llama-3.3-70b-versatile")),
        RECAP(listOf("gemini" to "gemini-2.5-flash", "openrouter" to "google/gemma-3-27b-it:free", "groq" to "llama-3.3-70b-versatile")),
        TRANSLATE(listOf("groq" to "llama-3.1-8b-instant", "gemini" to "gemini-2.5-flash-lite", "openrouter" to "openrouter/free")),
        QUICK(listOf("groq" to "llama-3.3-70b-versatile", "gemini" to "gemini-2.5-flash-lite", "openrouter" to "openrouter/free")),
    }

    private fun chain(route: Route = Route.QUICK): List<Hop> {
        val out = ArrayList<Hop>()
        val mine = PROVIDERS.firstOrNull { it.id == Opt.str(PROVIDER, "") }
        val myKey = Opt.str(KEY, "").trim()
        if (mine != null) {
            val url = if (mine.id == "custom") Opt.str(URL, "").trim().trimEnd('/').let { if (it.isEmpty() || it.endsWith("/chat/completions")) it else "$it/chat/completions" } else mine.url
            val model = Opt.str(MODEL, "").trim().ifEmpty { mine.model }
            // A local server (Ollama) needs no key.
            if (url.isNotEmpty() && model.isNotEmpty() && (myKey.isNotEmpty() || mine.id == "custom")) out += Hop(Ui.tr("Your {0}", mine.label), url, myKey, model)
        }
        val keys = mapOf("gemini" to BuiltInKeys.gemini, "groq" to BuiltInKeys.groq, "openrouter" to BuiltInKeys.openrouter)
        for ((id, model) in route.order) {
            val key = keys[id].orEmpty(); if (key.isEmpty()) continue
            val p = PROVIDERS.first { it.id == id }
            out += Hop(p.label + " " + model + " (" + Ui.tr("free, built in") + ")", p.url, key, model)
        }
        return out
    }

    val available: Boolean get() = chain().isNotEmpty()
    fun chainNames(): List<String> = chain().map { it.name }

    /** The same request Claude would get, sent to the first provider that answers. Blocking. */
    fun complete(params: MessageCreateParams, route: Route = Route.QUICK): String {
        val body = JSONObject(com.anthropic.core.jsonMapper().writeValueAsString(params._body()))
        val system = when (val s = body.opt("system")) {
            is String -> s
            is JSONArray -> (0 until s.length()).joinToString("\n") { s.optJSONObject(it)?.optString("text").orEmpty() }
            else -> ""
        }
        val schema = body.optJSONObject("output_config")?.optJSONObject("format")?.optJSONObject("schema")
        val sys = system + (if (schema != null) "\n\nReply with only a JSON object (no prose, no code fences) that matches this JSON schema:\n$schema" else "")
        val msgs = JSONArray()
        if (sys.isNotBlank()) msgs.put(JSONObject().put("role", "system").put("content", sys))
        body.optJSONArray("messages")?.let { a ->
            for (i in 0 until a.length()) {
                val m = a.optJSONObject(i) ?: continue
                val text = when (val c = m.opt("content")) {
                    is String -> c
                    is JSONArray -> (0 until c.length()).mapNotNull { c.optJSONObject(it)?.takeIf { b -> b.optString("type") == "text" }?.optString("text") }.joinToString("\n")
                    else -> ""
                }
                if (text.isNotBlank()) msgs.put(JSONObject().put("role", m.optString("role", "user")).put("content", text))
            }
        }
        val maxTokens = body.optLong("max_tokens", 4000L).coerceAtMost(8000L)
        val hops = chain(route)
        if (hops.isEmpty()) throw IllegalStateException("Add an AI key in Settings › AI first.")
        var last: Exception? = null
        for (h in hops) {
            for (json in if (schema != null) listOf(true, false) else listOf(false)) {
                val req = JSONObject().put("model", h.model).put("messages", msgs).put("max_tokens", maxTokens)
                if (json) req.put("response_format", JSONObject().put("type", "json_object"))
                val b = Request.Builder().url(h.url).post(req.toString().toRequestBody("application/json".toMediaType())).header("User-Agent", "TVHub")
                if (h.key.isNotEmpty()) b.header("Authorization", "Bearer ${h.key}")
                val (code, text) = try {
                    Net.client(90).newCall(b.build()).execute().use { r -> r.code to r.body?.string().orEmpty() }
                } catch (e: Exception) { last = e; break }
                if (code in 200..299) {
                    val out = runCatching { JSONObject(text).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content") }.getOrNull().orEmpty()
                    lastUsed = h.name
                    return clean(out)
                }
                last = IllegalStateException("${h.name}: HTTP $code")
                // JSON mode not supported here: once more without it. Anything else: the next provider.
                if (!(code == 400 && json)) break
            }
        }
        throw IllegalStateException("No AI provider answered (${last?.message}).")
    }

    /** The provider that answered last (Settings shows it). */
    @Volatile var lastUsed: String? = null

    /** Strips ```json fences some models add. */
    private fun clean(s: String): String {
        val t = s.trim()
        if (!t.startsWith("```")) return t
        return t.removePrefix("```json").removePrefix("```JSON").removePrefix("```").removeSuffix("```").trim()
    }
}
