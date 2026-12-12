package com.example.tvhub

import androidx.compose.runtime.Composable
import com.anthropic.core.JsonValue
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig

/**
 * Which Claude model and effort each AI feature uses. The defaults are the cheapest choice that does the job well:
 * Haiku for short, repetitive sorting and translating; Sonnet where someone waits for a good answer or the web/screen
 * is involved (web search and pictures); Opus only for the kids safety check, where a mistake matters most.
 * Each can be changed in Settings > App Behavior > AI models (no app update needed).
 */
object AiModels {
    const val HAIKU = "claude-haiku-5-5"
    const val SONNET = "claude-sonnet-5-5"
    const val OPUS = "claude-opus-5-5"

    enum class Task(val label: String, val model: String, val effort: String, val why: String) {
        ASSISTANT("Assistant", SONNET, "low", "Quick, capable replies and app actions"),
        GAME_HELP("Game help", SONNET, "low", "Reads the screenshot and searches walkthroughs"),
        EVENTS("Event live updates", SONNET, "low", "Searches the web for the latest score"),
        KIDS_CHECK("Kids safety check", OPUS, "medium", "Most careful judgment for what children see"),
        KIDS_ASK("Kids questions", SONNET, "low", "Gentle, accurate answers for children"),
        KIDS_VOICE("Kids say a show", HAIKU, "low", "Turns \"the blue dog one\" into a show they're allowed"),
        STORY("Story Time", SONNET, "low", "Writes and draws the picture books"),
        PICKS("AI picks", HAIKU, "medium", "Ranks your own titles into rows from your habits"),
        TRENDS("What's trending online", SONNET, "low", "Searches the web and social media twice a day"),
        AUTO_CHANNELS("Auto channels", HAIKU, "low", "Names channel ideas from your library"),
        THEMES("Live TV themes", HAIKU, "low", "Finds today's themes in the guide"),
        SPORTS("Sports channel matching", HAIKU, "medium", "Picks which channels carry a game"),
        PLAYLIST("Playlist categories", HAIKU, "low", "Sorts groups the rules couldn't place"),
        SUBTITLES("Subtitle translation", HAIKU, "low", "Only when no subtitle exists in your language"),
        RECAP("Previously on recaps", HAIKU, "low", "Sums up only the episodes you've reached"),
        MENUS("Menu translation", HAIKU, "low", "Only for menu text not translated in the app yet");

        val key: String get() = "ai_model_" + name.lowercase()
        val effortKey: String get() = "ai_effort_" + name.lowercase()
    }

    fun model(t: Task): String = when (Opt.str(t.key, "auto")) {
        "haiku" -> HAIKU; "sonnet" -> SONNET; "opus" -> OPUS; else -> t.model
    }
    fun effort(t: Task): OutputConfig.Effort = when (Opt.str(t.effortKey, "auto").let { if (it == "auto") t.effort else it }) {
        "medium" -> OutputConfig.Effort.MEDIUM; "high" -> OutputConfig.Effort.HIGH; else -> OutputConfig.Effort.LOW
    }
    /** Web search (and its newest tool version) isn't offered on Haiku: features that search need Sonnet or Opus. */
    fun searches(t: Task) = t == Task.ASSISTANT || t == Task.GAME_HELP || t == Task.EVENTS || t == Task.TRENDS
    fun label(m: String) = when (m) { HAIKU -> "Haiku 5.5"; SONNET -> "Sonnet 5.5"; OPUS -> "Opus 5.5"; else -> m }
}

/**
 * Sets the model for [t] and, where the model has one, the server-side fallback (a declined request is retried on
 * another model instead of failing). Haiku has no server-side fallback, so it's left out there.
 */
fun MessageCreateParams.Builder.forTask(t: AiModels.Task): MessageCreateParams.Builder = apply {
    runCatching { AiLog.asked(t) }
    val m = AiModels.model(t).let { if (AiModels.searches(t) && it == AiModels.HAIKU) AiModels.SONNET else it }
    model(m)
    if (m != AiModels.HAIKU) {
        putAdditionalHeader("anthropic-beta", "server-side-fallback-2026-07-01")
        putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
    }
}

/** Settings > App Behavior > AI models: the model and effort for each feature. */
@Composable
fun AiModelSettings() {
    SettingsHeader("AI models")
    SettingsCard {
        AiModels.Task.values().forEachIndexed { n, t ->
            if (n > 0) SettingsDivider()
            val opts = buildList {
                add("auto" to "Default (${AiModels.label(t.model)}, ${t.effort} effort)")
                if (!AiModels.searches(t)) add("haiku" to "Haiku 5.5 (cheapest, fastest)")
                add("sonnet" to "Sonnet 5.5 (balanced)")
                add("opus" to "Opus 5.5 (most careful, priciest)")
            }
            ChoiceRow(t.label, t.key, "auto", opts, note = t.why)
        }
        SettingsDivider()
        ChoiceRow("Effort for all features", "ai_effort_all", "auto", listOf("auto" to "Default for each feature", "low" to "Low (fastest, cheapest)",
            "medium" to "Medium", "high" to "High (slower, more thorough)"),
            note = "Effort is how long Claude thinks before answering. Thinking is billed like the answer, so lower is cheaper.") { v ->
            AiModels.Task.values().forEach { Opt.set(it.effortKey, v) }
        }
    }
}
