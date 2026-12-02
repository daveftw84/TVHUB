package com.example.tvhub

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Every TV Hub setting (assets/settings_catalog.json, made from the settings screens at build time) and the
 * app guide (assets/assistant_guide.md): what the assistant knows by heart, and how it changes a setting safely.
 */
object SettingsCatalog {
    private var rows: List<JSONObject>? = null

    fun rows(ctx: Context): List<JSONObject> = rows ?: runCatching {
        val a = JSONArray(ctx.assets.open("settings_catalog.json").bufferedReader().use { it.readText() })
        (0 until a.length()).map { a.getJSONObject(it) }
    }.getOrDefault(emptyList()).also { rows = it }

    /** The guide plus one line per setting: section > title [key] kind, default, choices, help. */
    fun knowledge(ctx: Context): String {
        val guide = runCatching { ctx.assets.open("assistant_guide.md").bufferedReader().use { it.readText() } }.getOrDefault("")
        val list = rows(ctx).joinToString("\n") { r ->
            val choices = r.optJSONObject("choices")?.let { c -> c.keys().asSequence().joinToString(", ") { k -> "$k=${c.getString(k)}" } }
            "- Settings > ${r.optString("section")} > ${r.optString("title")} [key ${r.getString("key")}, ${r.optString("kind")}, default ${r.optString("default")}]" +
                (choices?.let { " choices: $it" } ?: "") + (r.optString("subtitle").takeIf { it.isNotEmpty() }?.let { " — $it" } ?: "") +
                (r.optString("note").takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: "")
        }
        return "$guide\n\n# Every setting\n$list"
    }

    /** Changes [key] to [value] after checking it against the catalog. Returns what changed (or the current value for "?"). */
    fun change(ctx: Context, key: String, value: String): String {
        val r = rows(ctx).firstOrNull { it.getString("key") == key || it.optString("int_key") == key }
            ?: throw IllegalArgumentException("No setting with key $key.")
        val k = r.getString("key")
        val title = r.optString("title")
        val kind = r.optString("kind")
        val p = Opt.prefs() ?: throw IllegalStateException("Settings aren't ready.")
        val current = p.all[k]?.toString() ?: r.optString("default")
        if (value == "?") return "$title is $current."
        when (kind) {
            "switch" -> {
                val b = when (value.lowercase()) { "true", "on", "yes", "1" -> true; "false", "off", "no", "0" -> false; else -> throw IllegalArgumentException("$title is on/off.") }
                Opt.set(k, b)
            }
            "choice", "minutes" -> {
                val choices = r.optJSONObject("choices")
                if (choices != null && !choices.has(value)) throw IllegalArgumentException("$title choices: " + choices.keys().asSequence().joinToString())
                Opt.set(k, value)
                // Number settings are also kept as numbers under the name without "_s".
                if (k.endsWith("_s")) {
                    val base = r.optString("int_key").ifEmpty { k.removeSuffix("_s") }
                    if (r.optString("default").contains('.')) value.toFloatOrNull()?.let { Opt.set(base, it) } else value.toIntOrNull()?.let { Opt.set(base, it) }
                }
            }
            else -> Opt.set(k, value.trim())
        }
        // Settings that also live in memory.
        when (k) {
            "kids_focus" -> Kids.chooseFocus(value)
            "kids_age" -> Kids.chooseAge(value)
            Ui.KEY, SpanishMode.KEY -> Ui.changed()
        }
        val shown = r.optJSONObject("choices")?.optString(value)?.takeIf { it.isNotEmpty() } ?: value
        return "$title: $current → $shown." + if (r.optString("section") in setOf("Media Player", "Player Behavior", "Network") || "restart" in r.optString("note") + r.optString("subtitle"))
            " Takes effect after restart_player." else ""
    }
}
