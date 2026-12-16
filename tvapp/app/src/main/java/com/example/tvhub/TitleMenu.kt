package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * The menu for any poster: long press on a phone, hold OK (or press Menu) on a remote.
 * One host in the app draws it; cards only say which title it's for.
 */
object TitleMenu {
    var open by mutableStateOf<HubTitle?>(null)
    /** Set by the host: whether a title is hidden (cards with it don't draw). */
    var hiddenCheck: (HubTitle) -> Boolean = { false }
    fun isHidden(t: HubTitle) = hiddenCheck(t)
    /** "Hide watched" on the menus: titles you've finished (Plex or Trakt) don't draw. */
    var hideWatched by mutableStateOf(false)
    var watchedCheck: (HubTitle) -> Boolean = { false }
    /** Whether a card shouldn't draw. [keep] is for rows about what you're watching (Continue, New Episodes, calendar, search). */
    fun isGone(t: HubTitle, keep: Boolean = false) = hiddenCheck(t) ||
        (hideWatched && !keep && !t.resume && t.item?.type != "episode" && watchedCheck(t))
}

/** The remote's Menu (☰) key opens the title menu too. */
fun Modifier.titleMenuKey(t: HubTitle): Modifier = onPreviewKeyEvent { e ->
    if (e.key == Key.Menu && e.type == KeyEventType.KeyUp) { TitleMenu.open = t; true } else false
}

@Composable
fun TitleMenuHost(vm: PlexViewModel, onOpen: (PlexItem) -> Unit) {
    val t = TitleMenu.open ?: return
    val ctx = LocalContext.current
    var page by remember(t) { mutableStateOf("main") }
    val close = { TitleMenu.open = null }
    val item = t.item
    // Episodes act on their show; titles without numbers get them from your Plex copy or TMDB.
    val id by androidx.compose.runtime.produceState(vm.idOf(t)?.takeIf { it.tmdb != null || it.imdb != null || it.tvdb != null }, t) { value = vm.resolveId(t) }
    val signedIn = TraktAccount.signedIn
    HubSheet(onDismissRequest = close, scroll = true) {
        Text(t.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp))
        if (t.subtitle.isNotBlank()) Text(t.subtitle, color = Color(0xFFAAAAAA), style = MaterialTheme.typography.bodySmall, maxLines = 1,
            modifier = Modifier.padding(horizontal = 20.dp))
        Column(Modifier.padding(vertical = 8.dp)) {
            when (page) {
                "rate" -> {
                    MenuLine("←", "Back") { page = "main" }
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        (1..10).forEach { n ->
                            Text("$n", fontWeight = FontWeight.Bold, modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
                                .background(Color(0xFF2A2A2A)).clickable { vm.rate(t, n); close() }.padding(horizontal = 14.dp, vertical = 10.dp))
                        }
                    }
                }
                "list" -> id?.let { AddToTraktListDialog(vm, it) { close() } }
                else -> {
                    // Watching
                    if (item != null) {
                        val playable = item.type == "movie" || item.type == "episode"
                        if (playable) MenuLine("▶", if (item.viewOffset > 0) "Resume" else "Play") { close(); vm.play(item) }
                        MenuLine("ℹ", "Details") { close(); onOpen(item) }
                        if (playable) MenuLine("👥", "Start a watch party") { close(); Party.watchTogether(ctx) { vm.play(item) } }
                        if (playable && !Profiles.kids) MenuLine("⬇", "Download") {
                            close()
                            vm.streamUrl(item)?.let { u -> Downloads.start(ctx, item, u, vm.poster(item)); vm.tell(Ui.tr("Downloading {0}…", t.title)) }
                        }
                    }
                    // Lists
                    val tid = id?.takeIf { it.tmdb != null || it.imdb != null || it.tvdb != null }
                    if (tid != null && signedIn) {
                        val mine = t.copy(traktId = tid)
                        MenuLine(if (vm.inMyList(mine)) "✓" else "＋", if (vm.inMyList(mine)) "Remove from My List" else "Add to My List") { vm.toggleMyList(mine); close() }
                        MenuLine("☰", "Add to a playlist, or make a new one") { page = "list" }
                    }
                    if (item != null && (item.type == "movie" || item.type == "show")) MenuLine("🔖", "Plex Watchlist: add or remove") { vm.togglePlexWatchlist(item); close() }
                    MenuLine("📌", if (vm.isPinned(t)) "Unpin from Home" else "Pin to Home") { vm.togglePin(t); close() }
                    MenuLine("✨", "Make a smart playlist like this") { vm.makeSmartPlaylist(t); close() }
                    // Channels
                    if (item != null) {
                        MenuLine("📺", "Make a TV channel of this") { vm.makeChannel(t); close() }
                        MenuLine("📡", "Make a smart TV channel (this + more like it)") { vm.makeSmartChannel(t); close() }
                    }
                    // Taste
                    MenuLine("🔍", "More like this") { vm.moreLike(t); close() }
                    if (id != null && !Profiles.kids) MenuLine("❤", "Add to your picks (recommendations)") { vm.addToPicks(t); close() }
                    if (item != null || (id != null && signedIn)) {
                        val watched = item != null && (item.viewCount > 0 || (item.leafCount > 0 && item.viewedLeafCount >= item.leafCount))
                        MenuLine(if (watched) "◌" else "✔", if (watched) "Mark as unwatched" else "Mark as watched") { vm.markWatched(t, !watched); close() }
                        MenuLine("★", "Rate") { page = "rate" }
                    }
                    MenuLine("🙈", "Hide this title") { vm.hide(t); close() }
                    // Shows: hidden on Trakt from Up Next and the calendar, and never auto-added again.
                    id?.takeIf { it.isShow && signedIn && !Profiles.kids }?.let { sid -> MenuLine("⊘", "Drop show (hide from Up Next and New Episodes)") { vm.traktDrop(sid); vm.hide(t); close() } }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.MenuLine(icon: String, label: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().focusRing(RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick)
        .padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(icon, modifier = Modifier.padding(end = 14.dp))
        Text(Ui.tr(label), style = MaterialTheme.typography.bodyLarge)
    }
}

/** Long press (or hold OK) on a live show: watch, record, or a reminder. */
object LiveMenu {
    var open by mutableStateOf<Pair<Channel, Programme>?>(null)
}

@Composable
fun LiveMenuHost(live: LiveViewModel) {
    val (ch, p) = LiveMenu.open ?: return
    val ctx = LocalContext.current
    val close = { LiveMenu.open = null }
    val now = System.currentTimeMillis()
    HubSheet(onDismissRequest = close) {
        Text(p.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 20.dp))
        Text(live.nameOf(ch), color = Color(0xFFAAAAAA), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 20.dp))
        Column(Modifier.padding(vertical = 8.dp)) {
            if (p.start <= now && p.end > now) {
                MenuLine("▶", "Watch now") { close(); LiveNav.watch?.invoke(ch) }
                if (!Profiles.kids) MenuLine("⏺", "Record until it ends") {
                    close(); Recorder.start(ctx, ch.url, live.nameOf(ch), p.end + Opt.int(Opt.REC_END, 2) * 60_000L)
                }
                MenuLine("👥", "Start a watch party") { close(); Party.watchTogether(ctx) { LiveNav.watch?.invoke(ch) } }
            } else if (p.end <= now) {
                MenuLine("↺", "Watch from the start (catch-up)") { close(); LiveNav.catchup?.invoke(ch, p) }
            } else {
                MenuLine("⏰", "Remind me when it starts") {
                    Reminders.set(ctx, "air-" + ch.key + "-" + p.start, p.title, "Starting now on " + live.nameOf(ch), p.start); close()
                }
            }
            MenuLine("📺", "Go to the channel") { close(); LiveNav.watch?.invoke(ch) }
        }
    }
}
