package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * The Sports Center's shared pieces: spoiler-free scores, the "Live & Marquee" order (your teams, then close games),
 * close-game detection from ESPN's clock, and what a feed is (4K, 60 FPS, a country, the home or away broadcast).
 */
object SportsCenter {
    /** Hide scores everywhere (Sports, Home, alerts): for games you're recording or watching later. */
    const val SPOILER_FREE = "sports_spoiler_free"
    /** Close-game alerts: a game in its last minutes and within a score. */
    const val CLOSE_ALERTS = "alerts_close_games"

    val spoilerFree: Boolean get() = Opt.bool(SPOILER_FREE, false)

    /** Your favourite teams (Settings > Sports) in this game. */
    fun isFavorite(m: Espn.Match, favs: List<String>): Boolean =
        favs.any { f -> f.isNotBlank() && (m.title.contains(f, true) || m.away?.name?.contains(f, true) == true || m.home?.name?.contains(f, true) == true) }

    private fun regulation(path: String): Int = when {
        path.startsWith("basketball/") && "college" in path -> 2
        path.startsWith("basketball/") || path.startsWith("football/") -> 4
        path.startsWith("hockey/") -> 3
        path.startsWith("soccer/") -> 2
        path.startsWith("baseball/") -> 9
        else -> 0
    }

    /**
     * Why this live game is worth jumping to, or null: overtime, or the last two minutes within one score
     * (basketball 5, football 8, hockey 1), the last minutes of a one-goal soccer game, a one-run game from the 9th.
     */
    fun clutch(m: Espn.Match): String? {
        if (!m.live) return null
        val a = m.away?.score?.toIntOrNull() ?: return null
        val h = m.home?.score?.toIntOrNull() ?: return null
        val diff = kotlin.math.abs(a - h)
        val sport = m.path.substringBefore('/')
        val reg = regulation(m.path)
        if (reg == 0 || m.period <= 0) return null
        val lastTwo = m.clock in 0.0..120.0
        val ot = m.period > reg && sport != "baseball" && sport != "soccer"
        val late = when (sport) {
            "basketball" -> m.period >= reg && lastTwo && diff <= 5
            "football" -> m.period >= reg && lastTwo && diff <= 8
            "hockey" -> m.period >= reg && lastTwo && diff <= 1
            "soccer" -> m.period >= 2 && m.clock >= 85 * 60 && diff <= 1
            "baseball" -> m.period >= 9 && diff <= 1
            else -> false
        }
        if (!ot && !late) return null
        if (spoilerFree) return if (ot) "Overtime" else "Close game near the end"
        val lead = if (a > h) m.away?.short?.ifEmpty { null } ?: m.away?.name else m.home?.short?.ifEmpty { null } ?: m.home?.name
        return (if (ot) "Overtime · " else "") + (if (diff == 0) "Tied" else "$lead by $diff") + " · " + m.status
    }

    /** Live games for the top row: your teams first, then close games, then the rest by start. */
    fun marquee(games: List<Espn.Match>, favs: List<String>): List<Espn.Match> =
        games.filter { it.live }.distinctBy { it.id }
            .sortedWith(compareBy({ if (isFavorite(it, favs)) 0 else 1 }, { if (clutch(it) != null) 0 else 1 }, { it.start }))

    // --- Feeds ---

    private val regions = mapOf("US" to "US", "USA" to "US", "UK" to "UK", "GB" to "UK", "CA" to "CA", "ES" to "ES", "MX" to "MX",
        "FR" to "FR", "DE" to "DE", "IT" to "IT", "PT" to "PT", "BR" to "BR", "AR" to "AR", "AU" to "AU", "IE" to "IE", "NL" to "NL",
        "LAT" to "LATAM", "LATAM" to "LATAM", "IN" to "IN")

    /** What a feed is, from its channel name: quality, frame rate, country, home or away broadcast, language, backup. */
    fun feedTags(name: String): List<String> {
        val n = name.uppercase()
        val out = ArrayList<String>()
        when {
            Regex("\\b(4K|UHD|2160P?)\\b").containsMatchIn(n) -> out += "4K"
            Regex("\\b(FHD|1080P?)\\b").containsMatchIn(n) -> out += "FHD"
            Regex("\\b(HD|720P?)\\b").containsMatchIn(n) -> out += "HD"
            Regex("\\bSD\\b").containsMatchIn(n) -> out += "SD"
        }
        if (Regex("\\b(60|50)\\s?FPS\\b").containsMatchIn(n)) out += "60 FPS"
        if (Regex("\\b(HEVC|H\\.?265)\\b").containsMatchIn(n)) out += "HEVC"
        Regex("^\\W*([A-Z]{2,5})\\s*[:|\\-]").find(n)?.groupValues?.get(1)?.let { regions[it] }?.let { out += it }
        if (Regex("\\bHOME\\b").containsMatchIn(n)) out += "Home feed"
        if (Regex("\\bAWAY\\b").containsMatchIn(n)) out += "Away feed"
        if (Regex("ESPAÑOL|ESPANOL|SPANISH|\\bESP\\b").containsMatchIn(n)) out += "Español"
        if (Regex("\\b(BACKUP|ALT|RAW)\\b").containsMatchIn(n)) out += "Backup"
        return out.distinct()
    }

    /** Best feed first: 4K, then FHD, HD, the rest; backups last. Same rank keeps the given order. */
    fun rankFeeds(chs: List<Channel>): List<Channel> = chs.withIndex().sortedWith(compareBy({ (_, c) ->
        val t = feedTags(c.name)
        (if ("Backup" in t) 10 else 0) + when { "4K" in t -> 0; "FHD" in t -> 1; "HD" in t -> 2; "SD" in t -> 4; else -> 3 }
    }, { it.index })).map { it.value }
}

/** Little labels on a feed: 4K, 60 FPS, UK, Home feed... */
@Composable
fun FeedTags(name: String) {
    val tags = SportsCenter.feedTags(name)
    if (tags.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        tags.forEach { t ->
            Text(t, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(if (t == "4K") Color(0xFF6A1B9A) else Color(0x55FFFFFF))
                    .padding(horizontal = 5.dp, vertical = 1.dp))
        }
    }
}

/** "Live & Marquee": the big matchup cards across the top of Sports. */
@Composable
fun MarqueeRow(games: List<Espn.Match>, card: @Composable (Espn.Match) -> Unit) {
    if (games.isEmpty()) return
    Column(Modifier.padding(top = 4.dp, bottom = 6.dp)) {
        Text("Live & Marquee", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 20.dp, bottom = 8.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(games, key = { it.id }) { m -> Box(Modifier.width(420.dp)) { card(m) } }
        }
    }
}
