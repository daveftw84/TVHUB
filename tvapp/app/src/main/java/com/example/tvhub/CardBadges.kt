package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Small labels on poster cards: TOP 10 (today's trending on your server), Recently Added, New Episodes, New Season.
 * Filled from what TV Hub already loads (recently added per library, trending), so no extra requests.
 */
object CardBadges {
    var top10 by mutableStateOf<Set<String>>(emptySet())
    var recent by mutableStateOf<Set<String>>(emptySet())
    var newEpisodes by mutableStateOf<Set<String>>(emptySet())
    var newSeason by mutableStateOf<Set<String>>(emptySet())

    /** From the newest items of each library: movies are "Recently Added", shows with new episodes or a new season say so. */
    fun fromRecent(items: List<PlexItem>) {
        val r = HashSet<String>(); val eps = HashSet<String>(); val season = HashSet<String>()
        items.forEach { m ->
            when (m.type) {
                "movie", "show" -> m.ratingKey?.let { r += it }
                "episode" -> m.showKey?.let { k -> if (m.index == 1 && m.season > 1) season += k else eps += k }
                "season" -> m.showKey?.let { k -> if (m.index > 1) season += k else eps += k }
            }
        }
        recent = r; newEpisodes = eps - season; newSeason = season
    }

    fun of(t: HubTitle): String? {
        val k = t.item?.ratingKey ?: return null
        return when (k) {
            in newSeason -> Ui.tr("New Season")
            in newEpisodes -> Ui.tr("New Episodes")
            in recent -> Ui.tr("Recently Added")
            else -> null
        }
    }

    fun isTop(t: HubTitle) = t.item?.ratingKey?.let { it in top10 } == true
}

/** A badge with scores ("IMDb 7.4 · RT 91%"): it takes the poster's whole top edge, so ✓ and TOP 10 go to the bottom corner. */
fun isScoreBadge(s: String?): Boolean = s != null && (s.startsWith("IMDb") || s.startsWith("RT "))
/** The same, short enough for a poster: "★ 7.4 · RT 91%". */
fun shortScore(s: String): String = s.replace("IMDb ", "★ ")

/** The red TOP 10 corner tag. */
@Composable
fun BoxScope.TopTenTag(bottom: Boolean = false) {
    Text("TOP\n10", color = Color.White, fontSize = 8.sp, lineHeight = 8.sp, fontWeight = FontWeight.Black,
        modifier = Modifier.align(if (bottom) Alignment.BottomEnd else Alignment.TopEnd).padding(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFFE50914)).padding(horizontal = 3.dp, vertical = 2.dp))
}

/** A label along the bottom of a card ("Recently Added"). */
@Composable
fun BoxScope.CardLabel(text: String, muted: Boolean = false) {
    val score = isScoreBadge(text)
    Text(if (score) shortScore(text) else text, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Black, maxLines = 1,
        // Score badges go top left: many Plex posters carry their own rating strip along the bottom (Kometa overlays).
        modifier = (if (score) Modifier.align(Alignment.TopStart).padding(5.dp)
            else Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp)).clip(RoundedCornerShape(3.dp)).background(if (score) Color(0xCC000000) else if (muted) Color(0xCC333338) else Color(0xFFE50914))
            .padding(horizontal = 6.dp, vertical = 2.dp))
}
