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

    fun split(name: String): Parts {
        val clean = name.replace(prefix, "").replace("⊗", "").replace("ⓧ", "").trim()
        val i = clean.indexOf(':')
        if (i in 1..30) {
            val slot = clean.substring(0, i).trim()
            val event = clean.substring(i + 1).trim()
            // Only when the left side is a short slot name ("NFL 14", "PPV 3", "ESPN+ 22").
            if (slot.length <= 24 && slot.any { it.isDigit() } && event.isNotEmpty()) return Parts(slot, event)
        }
        // "NFL 14 - Rams vs 49ers" / "NFL 14 | Rams vs 49ers"
        Regex("^(.{2,24}?\\d+)\\s+[-|–]\\s+(.+)$").find(clean)?.let { return Parts(it.groupValues[1].trim(), it.groupValues[2].trim()) }
        return Parts(clean, null)
    }

    /** The event text, or null when there's none (or it says offline). */
    fun event(name: String): String? = split(name).event?.takeIf { !offline.matches(it) }

    /** True when the channel says it has no event today. */
    fun isOffline(name: String): Boolean = split(name).event?.let { offline.matches(it) } == true
}
