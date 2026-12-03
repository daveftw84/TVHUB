package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Bubble tips: the first time a screen opens, a small bubble explains what its features do and how to use them,
 * one at a time (Next / Got it). "Hide tips" turns them off; Settings › App › Tips turns them back on or replays them.
 */
object Tips {
    private const val ON = "tips_on"
    private const val SEEN = "tips_seen"
    var version by mutableIntStateOf(0)
    var enabled: Boolean
        get() = runCatching { Opt.bool(ON, true) }.getOrDefault(true)
        set(v) { Opt.set(ON, v); version++ }
    fun seen(screen: String) = runCatching { Opt.set(SEEN).contains(screen) }.getOrDefault(true)
    fun markSeen(screen: String) { runCatching { Opt.set(SEEN, Opt.set(SEEN) + screen) }; version++ }
    fun replay() { runCatching { Opt.set(SEEN, emptySet<String>()) }; enabled = true }

    /** Screen -> its tips (title, how to use it). Kept short: one idea per bubble. */
    val all: Map<String, List<Pair<String, String>>> = mapOf(
        "Home" to listOf(
            "🌐 Language" to "Tap the language button at the top to switch to Español (or Hindi, Korean...) in one tap. Channels, audio and subtitles in your language come first.",
            "🔍 Search" to "One search for movies, shows, live channels, guide programmes and games.",
            "⚙ Home rows" to "The ⚙ next to search picks which rows Home shows and their order.",
            "☰ Menu" to "Press Back any time to jump to the menu on the left.",
        ),
        "Live TV" to listOf(
            "☰ Groups" to "Press Left (or tap the group name) for your playlist groups, Favorites, Sports and My Channels.",
            "👆 Long press" to "Long press a channel for favorites, hide, rename, record, picture-in-picture, MultiView and Watch party.",
            "⊞ MultiView" to "Watch up to 9 screens at once: add a channel to a corner, double-tap to swap, swipe up to resize, down to close.",
            "📋 Playlists" to "Settings › Live TV › Playlist manager imports more M3U / Xtream playlists, merges duplicates into one channel with backup links and sorts streams into categories.",
        ),
        "Guide" to listOf(
            "📅 Guide" to "Move through the grid to see what's on. Pick a past programme to watch it again (catch-up or Plex), a future one to set a reminder or record.",
            "🏟 Events" to "Event channels get a guide entry made from their name: the match, start time and artwork.",
        ),
        "Library" to listOf(
            "🎬 Library" to "Your Plex, Trakt lists and online lists. Open a title for Play, Watchlist, Collection, Watch party and Make a TV channel.",
            "📺 Make a channel" to "Any show, collection, genre or list can become a 24/7 live channel that shows up in Live TV under My Channels.",
            "🎉 Watch party" to "The party button on a title watches it in sync with up to 3 friends (they join from a link).",
        ),
        "YouTube" to listOf(
            "▶ YouTube" to "Sign in to see your subscriptions. Long press a channel or playlist to turn it into a live TV channel.",
        ),
        "Music" to listOf("🎵 Music" to "Plex music, radio and your playlists. Music keeps playing while you browse."),
        "Sports" to listOf(
            "🏆 Sports" to "Live scores, today's games and where to watch them: your playlist's channels and event channels are matched automatically.",
            "🔔 Reminders" to "Tap a game to set a reminder; the app tells you when it starts and which channel has it.",
            "⊞ Sport mixes" to "NFL Mix, Soccer Mix... play up to 4 games at once. Pick a frame for its sound or change which game it shows.",
        ),
        "Games" to listOf(
            "🎮 Games" to "Your RomM library and emulators. Native ports are PC-style versions of classics (recomp/decomp) installed from GitHub.",
            "📲 Share play" to "In a game, menu › Share this game: friends play from a link or QR on their phone, no app needed.",
            "📱 Second screen" to "DS games: open the link on a phone or tablet and it becomes the touch bottom screen while the TV shows the top.",
        ),
        "Recordings" to listOf("⏺ Recordings" to "Recordings you scheduled from the Guide or a channel's long press menu."),
        "Files" to listOf("📁 Files" to "Browse this device, USB drives and PC folders. Play videos, open APKs and copy files."),
        "Web" to listOf("🌐 Web" to "A browser that works with the remote: Up/Down scroll, OK clicks, long press OK for the address bar."),
        "Settings" to listOf("⚙ Settings" to "Settings are grouped by section. Use the search at the top to jump straight to any setting."),
    )
}

/** Shows the screen's tips once, one bubble at a time, in the bottom right corner. */
@Composable
fun TipBubble(screen: String, modifier: Modifier = Modifier) {
    @Suppress("UNUSED_VARIABLE") val v = Tips.version
    val tips = Tips.all[screen] ?: return
    if (!Tips.enabled || Tips.seen(screen) || Profiles.kids) return
    var i by remember(screen) { mutableIntStateOf(0) }
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.BottomEnd) {
        Column(Modifier.widthIn(max = 380.dp).clip(RoundedCornerShape(18.dp)).background(Color(0xF02A2D45)).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val (title, text) = tips[i.coerceIn(tips.indices)]
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("💡 $title", style = MaterialTheme.typography.titleMedium, color = Color.White, modifier = Modifier.weight(1f))
                Text("${i + 1}/${tips.size}", style = MaterialTheme.typography.labelSmall, color = Color(0xFFB0B8D8))
            }
            Text(text, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFE6E8F2))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.align(Alignment.End)) {
                TextButton(onClick = { Tips.enabled = false }, modifier = Modifier.focusRing(ButtonShape)) { Text("Hide tips", color = Color(0xFFB0B8D8)) }
                if (i < tips.lastIndex) TextButton(onClick = { i++ }, modifier = Modifier.focusRing(ButtonShape)) { Text("Next") }
                TextButton(onClick = { Tips.markSeen(screen) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Got it") }
            }
        }
    }
}

/** Settings › App: turn tips on/off or see them all again. */
@Composable
fun TipsSettings() {
    @Suppress("UNUSED_VARIABLE") val v = Tips.version
    SettingsHeader("Tips")
    Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Show tip bubbles")
            Text("A short bubble explains each screen's features the first time you open it.", style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = Tips.enabled, onCheckedChange = { Tips.enabled = it }, modifier = Modifier.focusRing(ButtonShape))
    }
    TextButton(onClick = { Tips.replay() }, modifier = Modifier.padding(horizontal = 8.dp).focusRing(ButtonShape)) { Text("💡 Show all tips again") }
}
