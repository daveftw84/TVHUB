package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Locale

private const val DP_PER_MIN = 5f
private const val SLOT_MIN = 30
private const val PAST_SLOTS = 12          // 6 hours back (catch-up)
private const val SLOTS = 28              // 6 hours back + 8 ahead
private val ROW_HEIGHT = 50.dp

@Composable
fun GuideScreen(vm: LiveViewModel, onCatchup: (Channel, Programme) -> Unit = { _, _ -> }, onPick: (Channel) -> Unit) {
    val plexCtx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { PlexGuide.refresh(plexCtx) }
    if (vm.allChannels.isEmpty() && Playlists.all.isEmpty()) { NoChannels(vm); return }
    if (rememberIsTv()) { GuideTv(vm, onCatchup, onPick); return }
    val channelCol = if (rememberIsWide()) 200.dp else 118.dp
    // "Now" moves on while the guide stays open (live marks, OK = watch vs replay); the grid's start stays put.
    val opened = remember { System.currentTimeMillis() }
    val now by androidx.compose.runtime.produceState(opened) { while (true) { kotlinx.coroutines.delay(60_000); value = System.currentTimeMillis() } }
    val slotMs = SLOT_MIN * 60_000L
    val windowStart = remember { opened - opened % slotMs - PAST_SLOTS * slotMs }
    val windowEnd = windowStart + SLOTS * slotMs
    val scroll = rememberScrollState()          // shared so the header and every row scroll together
    val density = androidx.compose.ui.platform.LocalDensity.current
    // Start at "now"; scroll left for earlier programmes (catch-up).
    androidx.compose.runtime.LaunchedEffect(Unit) {
        scroll.scrollTo(with(density) { msToDp(now - windowStart - 30 * 60_000L).coerceAtLeast(0.dp).roundToPx() })
    }
    val timeFmt = remember { SimpleDateFormat("h:mm a", Locale.getDefault()) }
    // What the info panel at the top shows: the focused programme (or channel without a guide).
    // Read only inside the info panel, so moving around the grid doesn't redraw the whole guide.
    val focusedState = remember { mutableStateOf<Pair<Channel, Programme?>?>(null) }
    var focused by focusedState

    Column(Modifier.fillMaxSize().padding(start = 8.dp, top = 8.dp, end = 8.dp)) {
        // Groups, same as Live TV (All, Favorites, Sports, your groups).
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 6.dp)) {
            items(vm.groups.size) { i ->
                val g = vm.groups[i]
                GuideChip(g, vm.groupName == g) { vm.selectGroup(i) }
            }
        }
        FocusedInfo(vm, focusedState, timeFmt)

        Row(Modifier.height(28.dp)) {
            // Today's date and the time.
            androidx.compose.foundation.layout.Column(Modifier.width(channelCol)) {
                Text(remember(now) { SimpleDateFormat("MMM d · h:mm a", Locale.getDefault()).format(now) }, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
            }
            Row(Modifier.horizontalScroll(scroll)) {
                repeat(SLOTS) { s ->
                    Box(Modifier.width((SLOT_MIN * DP_PER_MIN).dp)) {
                        Text(timeFmt.format(windowStart + s * slotMs), style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }

        val catchupMode = Opt.str(Opt.CATCHUP, "auto")
        LazyColumn(Modifier.fillMaxSize()) {
            items(vm.visibleChannels, key = { it.key }) { ch ->   // already without repeats (LiveViewModel)
                GuideOnDemand(vm, ch)
                val programmes = vm.programmesFor(ch)
                Row(Modifier.height(ROW_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.width(channelCol).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        vm.channelNumbers[ch.key]?.let { Text("$it", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false, modifier = Modifier.padding(end = 4.dp)) }
                        if (ch.logo != null) {
                            AsyncImage(model = ch.logo, contentDescription = null, contentScale = ContentScale.Fit,
                                modifier = Modifier.size(28.dp))
                            Spacer(Modifier.width(6.dp))
                        }
                        Text((if (ch.key in vm.favorites) "★ " else "") + vm.nameOf(ch), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall)
                    }

                    Row(Modifier.horizontalScroll(scroll).fillMaxHeight().drawWithContent {
                        drawContent()   // and where "now" is, through every row
                        drawRect(Color.White, androidx.compose.ui.geometry.Offset(msToDp(now - windowStart).toPx(), 0f), androidx.compose.ui.geometry.Size(1.5.dp.toPx(), size.height))
                    }) {
                        var cursor = windowStart
                        for (p in programmes) {
                            if (p.start >= windowEnd) break   // sorted by start: the rest is past the grid (a week of guide per row)
                            val s = maxOf(p.start, cursor)
                            val e = minOf(p.end, windowEnd)
                            if (e <= s) continue
                            if (s > cursor) Spacer(Modifier.width(msToDp(s - cursor)))
                            val past = p.end <= now
                            val archived = past && Catchup.providerHas(ch, p, catchupMode)
                            val isLive = p.start <= now && p.end > now
                            GuideCell((if (archived) "↺ " else "") + p.title, msToDp(e - s), live = isLive, past = past,
                                // On now but started before the left edge: its title stays in view.
                                hidden = if (isLive) { val x = msToDp(s - windowStart); { scroll.value - with(density) { x.roundToPx() } } } else null,
                                sport = Sports.isSportsProgramme(p), plex = (past || isLive) && PlexGuide.has(p),
                                onFocus = { focused = ch to p },
                                // Hold OK on what's on now: start it from the beginning (your Plex copy or the provider's archive).
                                onLongClick = if (isLive) ({ onCatchup(ch, p) }) else null) { if (past) onCatchup(ch, p) else onPick(ch) }
                            cursor = e
                        }
                        if (cursor < windowEnd) {
                            // No guide data: show the channel's name so the row is still useful.
                            val label = if (programmes.isEmpty()) ch.name else ""
                            GuideCell(label, msToDp(windowEnd - cursor), live = false, sport = false,
                                onFocus = { focused = ch to null }) { onPick(ch) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The focused programme, like a streaming app's info drawer: a widescreen backdrop, the title logo, IMDb rating, age
 * rating and genres (GuideMeta, looked up after you pause on it), then time, channel, episode and description.
 */
@Composable
private fun InfoPanel(vm: LiveViewModel, focused: Pair<Channel, Programme?>?, timeFmt: SimpleDateFormat) {
    val (ch, p) = focused ?: return
    val wide = rememberIsWide()
    // Waits for scrolling to settle (300 ms) before asking, so flicking through the grid doesn't look up every cell.
    val info by produceState<GuideMeta.Info?>(null, p?.title, p?.start) {
        value = null
        if (p == null || GuideMeta.skip(p)) return@produceState
        delay(300)
        value = runCatching { GuideMeta.lookup(p) }.getOrNull()
    }
    // The episode, when the guide only names the show.
    val ep by produceState<GuideMeta.Episode?>(null, info, p?.start) {
        value = null
        if (p != null && info?.show == true) value = runCatching { GuideMeta.episode(p, info) }.getOrNull()
    }
    val bg = MaterialTheme.colorScheme.surfaceVariant
    Box(Modifier.fillMaxWidth().height(if (wide) 150.dp else 110.dp).padding(bottom = 6.dp).clip(RoundedCornerShape(10.dp)).background(bg)) {
        val backdrop = info?.backdrop?.takeIf { wide }
        if (backdrop != null) {
            AsyncImage(model = backdrop, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxHeight().fillMaxWidth(0.6f).align(Alignment.CenterEnd))
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(0f to bg, 0.4f to bg, 0.7f to bg.copy(alpha = 0.55f), 1f to Color.Transparent)))
        }
        Row(Modifier.fillMaxSize().padding(8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (backdrop == null) {
                val art = info?.poster ?: p?.let { vm.artworkFor(it) } ?: ch.logo
                Box(Modifier.fillMaxHeight().aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)).background(Color(0x22000000))) {
                    if (art != null) AsyncImage(model = art, contentDescription = null,
                        contentScale = if (art == ch.logo) ContentScale.Fit else ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            Column(Modifier.weight(1f).fillMaxWidth(if (backdrop != null) 0.6f else 1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                val logo = info?.logo?.takeIf { wide }
                if (logo != null) {
                    AsyncImage(model = logo, contentDescription = p?.title, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart,
                        modifier = Modifier.height(40.dp).fillMaxWidth(0.5f))
                } else {
                    Text(p?.title ?: vm.nameOf(ch), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                // IMDb rating, age rating, year and genres.
                val i = info
                if (i != null && (i.rating != null || i.certification != null || i.genres.isNotEmpty())) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        i.rating?.let { RatingBadge(PlexRating("imdb", it)) }
                        i.certification?.let { c ->
                            Text(c, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp))
                        }
                        val extra = listOfNotNull(i.year.takeIf { it > 0 }?.toString(), i.genres.take(3).joinToString(", ").ifEmpty { null }).joinToString(" · ")
                        if (extra.isNotEmpty()) Text(extra, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val detail = listOfNotNull(
                    p?.let { "${timeFmt.format(it.start)} – ${timeFmt.format(it.end)}" },
                    ch.name.takeIf { p != null },
                    p?.takeIf { it.season > 0 }?.let { "S${it.season} E${it.episode}" },
                    p?.subTitle?.takeIf { it.isNotEmpty() } ?: ep?.title?.takeIf { it.isNotEmpty() },
                ).joinToString(" · ")
                if (detail.isNotEmpty()) {
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (p != null && p.start <= System.currentTimeMillis() && PlexGuide.has(p)) {
                    Text(Ui.tr(if (p.end <= System.currentTimeMillis()) "On your Plex: OK plays it with no ads" else "On your Plex: hold OK to watch from the start, no ads"),
                        style = MaterialTheme.typography.labelMedium, color = Color(0xFFE5A00D), maxLines = 1)
                }
                val desc = p?.desc?.ifEmpty { null } ?: ep?.overview?.ifEmpty { null } ?: info?.overview?.ifEmpty { null }
                Text(desc ?: if (p == null) "No guide information for this channel." else "",
                    style = MaterialTheme.typography.bodySmall, maxLines = if (wide) 3 else 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun GuideChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.focusRing(shape).clip(shape)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 6.dp),
    )
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun GuideCell(text: String, width: Dp, live: Boolean, sport: Boolean, onFocus: () -> Unit, plex: Boolean = false, past: Boolean = false, hidden: (() -> Int)? = null,
                      onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    val bg = when {
        live -> GuideLive
        sport -> Color(0xFF1E3A2A)
        past -> GuidePast
        else -> GuideLater
    }
    Box(
        Modifier
            .width(width)
            .fillMaxHeight()
            .padding(end = 2.dp, bottom = 2.dp)
            .onFocusChanged { if (it.hasFocus) onFocus() }
            .focusRing(shape)
            .clip(shape)
            .background(bg)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(8.dp)
    ) {
        Text(text, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(end = if (plex) 30.dp else 0.dp).then(if (hidden == null) Modifier else Modifier.layout { m, c ->
                val shift = hidden().coerceIn(0, (c.maxWidth - 60.dp.roundToPx()).coerceAtLeast(0))
                val t = m.measure(c.copy(minWidth = 0, maxWidth = c.maxWidth - shift))
                layout(t.width + shift, t.height) { t.place(shift, 0) }
            }))
        // On your Plex: catch-up plays your own copy.
        if (plex) Text("PLEX", fontSize = 9.sp, fontWeight = FontWeight.Black, color = Color.Black,
            modifier = Modifier.align(Alignment.TopEnd).clip(RoundedCornerShape(3.dp)).background(Color(0xFFE5A00D)).padding(horizontal = 3.dp))
    }
}

private fun msToDp(ms: Long): Dp = (ms / 60_000f * DP_PER_MIN).dp

@Composable
private fun FocusedInfo(vm: LiveViewModel, state: androidx.compose.runtime.State<Pair<Channel, Programme?>?>, timeFmt: SimpleDateFormat) =
    InfoPanel(vm, state.value, timeFmt)
