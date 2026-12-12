package com.example.tvhub

import org.json.JSONArray
import org.json.JSONObject

/**
 * What the AI did, kept on this device so it's visible (Settings › AI › What AI did lately).
 * Every Claude request passes [forTask], which records it; features add a short result with [note].
 */
object AiLog {
    private const val KEY = "ai_activity"
    data class Entry(val at: Long, val feature: String, val text: String)

    private fun load(): MutableList<Entry> {
        val raw = Opt.prefs()?.getString(KEY, null) ?: return mutableListOf()
        return runCatching {
            val a = JSONArray(raw)
            (0 until a.length()).map { a.getJSONObject(it) }.map { Entry(it.optLong("at"), it.optString("f"), it.optString("t")) }.toMutableList()
        }.getOrDefault(mutableListOf())
    }

    private fun save(l: List<Entry>) {
        val a = JSONArray()
        l.takeLast(150).forEach { a.put(JSONObject().put("at", it.at).put("f", it.feature).put("t", it.text)) }
        Opt.prefs()?.edit()?.putString(KEY, a.toString())?.apply()
    }

    /** A request started for [t]. */
    @Synchronized fun asked(t: AiModels.Task) {
        val l = load(); l += Entry(System.currentTimeMillis(), t.label, ""); save(l)
    }

    /** What a request produced ("Built 6 rows: Cozy Christmas cartoons…"). Fills the latest empty entry of the feature. */
    @Synchronized fun note(t: AiModels.Task, text: String) {
        val l = load()
        val i = l.indexOfLast { it.feature == t.label && it.text.isEmpty() }
        if (i >= 0) l[i] = l[i].copy(text = text.take(200)) else l += Entry(System.currentTimeMillis(), t.label, text.take(200))
        save(l)
    }

    fun recent(): List<Entry> = load().asReversed()

    fun clear() { Opt.prefs()?.edit()?.remove(KEY)?.apply() }
}
