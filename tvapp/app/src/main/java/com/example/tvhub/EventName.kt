package com.example.tvhub

/**
 * Event channels (NFL 14, PPV 3, ESPN+ 22...) are renamed by the provider every day to say what's on:
 * "USA | NFL 14⊗: Los Angeles Rams vs San Francisco 49ers 8:15 PM". This splits that into the slot
 * ("NFL 14") and the event ("Los Angeles Rams vs San Francisco 49ers 8:15 PM") so the event can be shown
 * in full, and used as "what's on" when the guide has nothing.
 */
object EventName {
    data class Parts(val slot: String, val event: String?)

    private val prefix = Regex("^\\s*[A-Z]{2,4}\\s*[|:]\\s*")           // "USA | ", "UK: "
    private val offline = Regex("(?i)^(offline|no event|no events|tba|tbd|coming soon|-+|\\.*)$")

    // Asked for every channel row and guide row on every redraw: remembered per name.
    private val splitMemo = java.util.concurrent.ConcurrentHashMap<String, Parts>()
    fun split(name: String): Parts = splitMemo[name] ?: splitRaw(name).also {
        if (splitMemo.size > 60_000) splitMemo.clear(); splitMemo[name] = it
    }

    private fun splitRaw(name: String): Parts {
        val clean = name.replace(prefix, "").replace("⊗", "").replace("ⓧ", "").trim()
        // The first colon that isn't inside a time ("PPV 01 | 11:15AM Soro v Liddard" has no slot colon).
        val i = clean.indices.firstOrNull { k -> clean[k] == ':' && !(k > 0 && clean[k - 1].isDigit() && k + 1 < clean.length && clean[k + 1].isDigit()) } ?: -1
        if (i in 1..30) {
            val slot = clean.substring(0, i).trim()
            val event = clean.substring(i + 1).trim()
            // Only when the left side is a short slot name ("NFL 14", "PPV 3", "ESPN+ 22").
            if (slot.length <= 24 && slot.any { it.isDigit() } && event.isNotEmpty()) return Parts(slot, event)
        }
        // "NFL 14 - Rams vs 49ers" / "NFL 14 | Rams vs 49ers"
        slotDashRx.find(clean)?.let { return Parts(it.groupValues[1].trim(), it.groupValues[2].trim()) }
        return Parts(clean, null)
    }

    // Stream tags providers add ("(1080p)", "[HD]", "60FPS", "4K", "UHD", "Home Feed"), stripped from the event text.
    private val qualityRx = Regex("(?i)[\\[(]?\\b(4K|UHD|FHD|HD|SD|1080[pi]?|720p|2160p|60\\s?FPS|50\\s?FPS|HEVC|H\\.?265|backup|home feed|away feed)\\b[\\])]?")
    // "No Event Scheduled", "Offline", "Off air"... inside a short name.
    private val fillerRx = Regex("(?i)\\b(event|events|ppv|channel|stream|live|today|scheduled)\\b|[^\\p{L}]")
    private val placeholder = Regex("(?i)\\b(no events?( scheduled| today)?|not scheduled|offline|off air|stand ?by|coming soon|tba|tbd)\\b")

    private val spacesRx = Regex("\\s{2,}")
    private val slotDashRx = Regex("^(.{2,24}?\\d+)\\s+[-|–]\\s+(.+)$")
    private fun tidy(e: String) = e.replace(qualityRx, " ").replace(spacesRx, " ").trim(' ', '-', '|', '·')

    // Times and dates at the front or back of a name ("11:15AM ", "12:00PM 12/2PM ", " (DEC 12)"), for showing the title.
    private val leadTimes = Regex("(?i)^((\\d{1,2}([:.]\\d{2})?\\s?[ap]\\.?m\\.?|\\d{1,2}/\\d{1,2}\\s?[ap]\\.?m\\.?|\\d{1,2}/\\d{1,2}|(ET|EST|EDT|PT|PST|PDT|CT|CST|MT|GMT|BST|UK)\\b)[\\s/|,·-]*)+")
    private val tailDate = Regex("(?i)\\s*[(\\[]\\s*(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.?\\s+\\d{1,2}\\s*[)\\]]\\s*$")

    /** The event's name for a card: [event] without the start time and date the provider put around it. */
    /** True when the name dates the event before today, or its start was more than 8 hours ago. */
    fun past(name: String, now: Long = System.currentTimeMillis()): Boolean {
        val t = event(name) ?: return false
        val start = EventEpg.startOf(t, now) ?: return false
        return start + 8 * 3_600_000L < now
    }

    fun title(name: String): String? = event(name)?.replace(leadTimes, "")?.replace(tailDate, "")?.trim(' ', '-', '|', '·')?.ifEmpty { null }

    /** The event text without stream tags, or null when there's none (or it's a placeholder like "No Event Scheduled"). */
    fun event(name: String): String? = split(name).event?.let(::tidy)?.takeIf { !isPlaceholder(it) }

    // A placeholder only when nothing real is left once the placeholder words go ("UFC 312 Prelims TBA" is a real event).
    private fun isPlaceholder(e: String) = offline.matches(e) || (placeholder.containsMatchIn(e) &&
        e.replace(placeholder, "").replace(fillerRx, "").length < 3)

    /** True when the channel says it has no event today. */
    fun isOffline(name: String): Boolean = split(name).event?.let { isPlaceholder(tidy(it)) } == true

    /** Stream tags in the name, cleaned up: "4K", "FHD", "60FPS", "Home", "Away", "Backup". */
    fun quality(name: String): List<String> = qualityRx.findAll(name).map { m ->
        val t = m.groupValues[1].uppercase().replace(" ", "")
        when {
            t.startsWith("1080") -> "FHD"; t == "2160P" || t == "UHD" -> "4K"; t == "720P" -> "HD"
            t.startsWith("HOME") -> "Home"; t.startsWith("AWAY") -> "Away"; t == "BACKUP" -> "Backup"; else -> t
        }
    }.distinct().toList()

    /** A channel from a playlist category named for events ("Events", "PPV Events", "Live Events"), or named like one ("PPV 04: …"). */
    fun isEventChannel(ch: Channel): Boolean = ch.group.contains("event", true) || ch.group.contains("ppv", true) ||
        eventNameRx.containsMatchIn(ch.name)

    private val eventNameRx = Regex("(?i)^\\s*(\\w{2,4}\\s*[|:]\\s*)?(ppv|event)s?\\s*\\d")
}
