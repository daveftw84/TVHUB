package com.example.tvhub

/**
 * Free public channels from iptv-org (the open list that sites like Famelack show): free-to-air streams that
 * broadcasters make public. Added to Live TV in the language mode's language, and used as a stand-in when a
 * channel from your playlist is missing or down (matched by name).
 */
object FreeChannels {
    const val GROUP_PREFIX = "Free · "
    private const val BASE = "https://iptv-org.github.io/iptv"
    private val names = mapOf("spa" to "Español", "hin" to "Hindi", "tam" to "Tamil", "tel" to "Telugu", "mal" to "Malayalam", "kan" to "Kannada",
        "ben" to "Bengali", "pan" to "Punjabi", "mar" to "Marathi", "guj" to "Gujarati", "kor" to "Korean", "zho" to "Chinese", "tha" to "Thai", "jpn" to "Japanese")

    /** Live TV reloads when the mode changes (set by Live TV). */
    var onChange: (() -> Unit)? = null
    fun changed() { onChange?.invoke() }

    /** The mode's free channels (blocking). Empty when off. */
    fun forMode(): List<Channel> {
        val m = LangMode.mode ?: return emptyList()
        if (!Opt.bool(LangMode.FREE, true)) return emptyList()
        // Indian mode: the chosen language first, then the others.
        val codes = if (m.id == "in") (listOf(mapOf("hi" to "hin", "ta" to "tam", "te" to "tel", "ml" to "mal", "kn" to "kan", "bn" to "ben", "pa" to "pan",
            "mr" to "mar", "gu" to "guj")[LangMode.lang] ?: "hin") + m.iptv).distinct() else m.iptv
        return codes.flatMap { code ->
            runCatching { M3uParser.parse(Net.text("$BASE/languages/$code.m3u", USER_AGENT, 30, "Free channels")) }.getOrDefault(emptyList())
                .filter { !it.url.contains(".mpd") }
                .map { it.copy(group = GROUP_PREFIX + (names[code] ?: code), uid = "free:" + it.url) }
        }.distinctBy { it.url }
    }

    private var index: List<Channel>? = null
    private val normRx = Regex("\\(.*?\\)|\\[.*?]|\\b(hd|fhd|uhd|4k|sd|us|uk|ca|in|es|mx|backup|east|west)\\b|^[a-z]{2,3}\\s*[:|-]|[^a-z0-9]")
    private fun norm(s: String) = s.lowercase().replace(normRx, "")

    /** Every public channel iptv-org lists (blocking, cached). */
    private fun index(): List<Channel> = index ?: runCatching { M3uParser.parse(Net.text("$BASE/index.m3u", USER_AGENT, 60, "Free channels")) }
        .getOrDefault(emptyList()).also { if (it.isNotEmpty()) index = it }

    /** A free stand-in for a channel that's down or missing (blocking): the same channel name, or null. */
    fun standIn(name: String): Channel? {
        val n = norm(name).ifEmpty { return null }
        return index().firstOrNull { norm(it.name) == n }?.let { it.copy(group = GROUP_PREFIX + "Backup", uid = "free:" + it.url) }
    }

    /** Free channels whose name contains [q] (blocking), for "find a channel I don't have". */
    fun search(q: String, max: Int = 20): List<Channel> {
        val n = norm(q).ifEmpty { return emptyList() }
        return index().filter { norm(it.name).contains(n) }.take(max).map { it.copy(group = GROUP_PREFIX + "Search", uid = "free:" + it.url) }
    }
}
