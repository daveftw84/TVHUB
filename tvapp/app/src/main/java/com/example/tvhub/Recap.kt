package com.example.tvhub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Previously on": a short, spoiler-free catch-up before the next episode of a show. Claude only sees the summaries of
 * the episodes you've already reached (up to the one before the episode you're about to play), so it can't give away
 * anything that comes later. Saved per episode, so asking again is free.
 */
object Recap {
    suspend fun make(vm: PlexViewModel, showKey: String, next: PlexItem): String = withContext(Dispatchers.IO) {
        val cacheKey = "recap:" + (next.ratingKey ?: "$showKey/${next.season}/${next.index}")
        MetaDb.peek(cacheKey)?.first?.let { return@withContext it }
        val before = vm.leavesOf(showKey)
            .filter { it.season > 0 && (it.season < next.season || (it.season == next.season && it.index < next.index)) }
            .sortedWith(compareBy({ it.season }, { it.index }))
            .filter { !it.summary.isNullOrBlank() }.takeLast(12)
        if (before.isEmpty()) return@withContext Ui.tr("There's nothing before this episode to catch up on.")
        val show = next.showTitle ?: ""
        val last = before.last()
        val text = before.joinToString("\n") { "S${it.season}E${it.index} ${it.title}: ${it.summary.orEmpty().take(500)}" }
        val params = com.anthropic.models.messages.MessageCreateParams.builder().forTask(AiModels.Task.RECAP).maxTokens(600L)
            .outputConfig(com.anthropic.models.messages.OutputConfig.builder().effort(AiModels.effort(AiModels.Task.RECAP)).build())
            .system("You write the \"Previously on\" catch-up a viewer reads before the next episode of a TV show. Use only the episode " +
                "summaries given: they cover everything up to the episode before the one they're about to watch. Write four short bullet " +
                "points (start each with \"• \") on where the story and the main characters stand now, most recent events first. Never " +
                "mention or hint at anything after the last summary, and don't add facts from your own knowledge of the show. Write in " +
                "the language of the summaries. Plain text only.\n\nSummarize ONLY events up through Season ${last.season}, Episode " +
                "${last.index}. STRICTLY FORBIDDEN: Do not mention, hint at, or foreshadow any plot points, deaths, or reveals from " +
                "Episode ${last.index + 1} or later.")
            .addUserMessage("$show, about to watch S${next.season}E${next.index}.\n\n$text").build()
        val out = Ai.text(params, route = FreeAi.Route.RECAP).trim()
        if (out.isNotEmpty()) MetaDb.put(cacheKey, out)
        out
    }
}
