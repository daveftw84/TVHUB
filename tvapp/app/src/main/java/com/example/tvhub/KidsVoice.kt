package com.example.tvhub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * "Say a show" for kids who can't read yet: what they said ("the blue dog one", "Mario movie") becomes one of the
 * shows, movies or kids channels they're already allowed to see. Never anything outside that list.
 */
object KidsVoice {
    sealed class Hit { data class Plex(val item: PlexItem) : Hit(); data class Live(val ch: Channel) : Hit() }

    private val filler = Regex("\\b(i|want|wanna|to|watch|play|put|on|the|a|an|one|show|movie|film|cartoon|please|with|can|we|me|my|that|this|of)\\b")
    private fun fold(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]"), " ").replace(Regex("\\s+"), " ").trim()

    suspend fun find(said: String, plex: List<PlexItem>, chans: List<Channel>): Hit? = withContext(Dispatchers.Default) {
        val words = fold(said).replace(filler, " ").replace(Regex("\\s+"), " ").trim()
        if (words.length < 2) return@withContext null
        // The title itself ("bluey", "paw patrol"): no AI needed.
        plex.filter { fold(it.displayTitle).let { t -> t.length >= 3 && (words.contains(t) || t.contains(words)) } }
            .minByOrNull { kotlin.math.abs(fold(it.displayTitle).length - words.length) }?.let { return@withContext Hit.Plex(it) }
        chans.firstOrNull { fold(it.name).let { t -> t.length >= 3 && (words.contains(t) || t.contains(words)) } }?.let { return@withContext Hit.Live(it) }
        // A description ("the blue dog", "the pig and her brother"): Claude picks from the allowed list only.
        if (!KidsAi.available) return@withContext null
        val list = plex.take(400).map { it.displayTitle + if (it.type == "movie") " (movie)" else " (show)" } + chans.take(60).map { it.name + " (TV channel)" }
        if (list.isEmpty()) return@withContext null
        val i = withContext(Dispatchers.IO) { runCatching { ask(said, list) }.getOrNull() } ?: return@withContext null
        when {
            i in plex.indices && i < 400 -> Hit.Plex(plex[i])
            i >= minOf(plex.size, 400) && i - minOf(plex.size, 400) in chans.indices -> Hit.Live(chans[i - minOf(plex.size, 400)])
            else -> null
        }
    }

    private val schema = com.anthropic.models.messages.JsonOutputFormat.Schema.builder()
        .putAdditionalProperty("type", com.anthropic.core.JsonValue.from("object"))
        .putAdditionalProperty("properties", com.anthropic.core.JsonValue.from(mapOf("i" to mapOf("type" to "integer"))))
        .putAdditionalProperty("required", com.anthropic.core.JsonValue.from(listOf("i")))
        .putAdditionalProperty("additionalProperties", com.anthropic.core.JsonValue.from(false))
        .build()

    private fun ask(said: String, list: List<String>): Int {
        val params = com.anthropic.models.messages.MessageCreateParams.builder().forTask(AiModels.Task.KIDS_VOICE).maxTokens(200L)
            .outputConfig(com.anthropic.models.messages.OutputConfig.builder().effort(AiModels.effort(AiModels.Task.KIDS_VOICE))
                .format(com.anthropic.models.messages.JsonOutputFormat.builder().schema(schema).build()).build())
            .system("A young child said out loud what they want to watch. Pick the one numbered title they most likely mean. Children " +
                "describe characters and colours instead of names (\"the blue dog\" is Bluey, \"the pig\" is Peppa Pig, \"the dogs that " +
                "rescue\" is PAW Patrol), and speech recognition can mishear words. Choose only from the list. If nothing fits, answer -1.")
            .addUserMessage("The child said: \"$said\"\n\n" + list.mapIndexed { n, t -> "$n. $t" }.joinToString("\n")).build()
        val text = AiPicks.client().messages().create(params).content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString("")
        return JSONObject(text).optInt("i", -1)
    }
}
