package com.example.tvhub

import android.content.Context
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val SLOT = 30 * 60_000L            // one column of the time line
private const val SPAN = 6 * SLOT                // three hours on screen
private const val BACK = 48 * SLOT               // a day back (replays)
private const val AHEAD = 144 * SLOT             // three days ahead
private val ROW = 36.dp                          // at least: the rows share the height there is
private val CHANNEL_COL = 168.dp

internal val GuideLive = Color(0xFF1F4F7D)       // on now
internal val GuideLater = Color(0xFF25272C)
internal val GuidePast = Color(0xFF111216)
private val Ring = Color(0xFF7FE3F5)
private val Dim = Color(0xFFA9ADB5)

private fun slotOf(t: Long) = t - Math.floorMod(t, SLOT)
private fun clockText(t: Long) = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(t))

/** One box of a guide row. [p] is null where the guide has nothing. */
internal class GuideSlot(val start: Long, val end: Long, val p: Programme?)

/** A channel's programmes between [from] and [to] as boxes that touch: holes become empty ones, overlaps are cut. */
internal fun guideSlots(programmes: List<Programme>, from: Long, to: Long): List<GuideSlot> {
    val out = ArrayList<GuideSlot>()
    var cur = from
    var first = true
    for (p in programmes) {
        if (p.end <= cur || p.end <= p.start) continue
        if (p.start >= to) break
        if (p.start > cur) out += GuideSlot(cur, p.start, null)
        out += GuideSlot(if (first) p.start else maxOf(p.start, cur), p.end, p)
        cur = p.end; first = false
    }
    if (cur < to) out += GuideSlot(cur, to, null)
    return out
}

/**
 * Where the remote is in the guide, and what part of it is on screen. One selection moved by hand, instead of a focus
 * target per programme: nothing to search through on a slow box, and it can't get stuck or lost.
 */
@Stable
internal class GuideGrid(val vm: LiveViewModel, opened: Long) {
    private val minTime = slotOf(opened) - BACK
    private val maxTime = slotOf(opened) + AHEAD
    var now by mutableLongStateOf(opened)
    var channels by mutableStateOf<List<Channel>>(emptyList()); private set
    var row by mutableIntStateOf(0); private set
    var top by mutableIntStateOf(0); private set
    var time by mutableLongStateOf(opened); private set
    var view by mutableLongStateOf(slotOf(opened)); private set
    var rows by mutableIntStateOf(9)
    /** Goes up when a reminder, recording or favorite changes, so the marks in the boxes are read again. */
    var marks by mutableIntStateOf(0)

    val channel: Channel? get() = channels.getOrNull(row)
    private fun at(ch: Channel, t: Long) = guideSlots(vm.programmesFor(ch), minTime, maxTime).firstOrNull { t < it.end }
    val slot: GuideSlot? get() = channel?.let { at(it, time) }

    /** The list changed (another category, a fresh playlist): stays on the same channel when it's still there. */
    fun show(list: List<Channel>, prefer: String?) {
        val key = channel?.key ?: prefer
        channels = list
        row = list.indexOfFirst { it.key == key }.takeIf { it >= 0 } ?: row.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        showRow()
    }
    /** Before another category opens: on the playing channel if it has it, else the first one. */
    fun first() { channels = emptyList(); row = 0; top = 0 }

    fun showRow() {
        if (row < top + 1) top = row - 1
        if (row > top + rows - 2) top = row - rows + 2
        top = top.coerceIn(0, (channels.size - rows).coerceAtLeast(0))
    }
    fun vertical(by: Int): Boolean {
        val to = (row + by).coerceIn(0, (channels.size - 1).coerceAtLeast(0))
        if (to == row) return false
        row = to; showRow(); return true
    }
    fun toNow() { time = now; view = slotOf(now) }
    /** A minute passed while the remote was on "now": it stays on now. */
    fun follow(n: Long) { val seen = now in view until view + SPAN; now = n; time = n; if (seen && n >= view + SPAN - SLOT) view = slotOf(n) }

    fun right() {
        val s = slot ?: return
        go(if (s.p == null) minOf(slotOf(time) + SLOT, s.end) else s.end)
    }
    fun left() {
        val ch = channel ?: return
        val s = slot ?: return
        if (s.p == null && slotOf(time - 1) >= s.start) { go(slotOf(time - 1)); return }
        val before = at(ch, s.start - 1)?.takeIf { it.start < s.start } ?: return
        go(if (before.p == null) maxOf(slotOf(s.start - 1), before.start) else before.start)
    }
    /** ⏪ ⏩: two hours at a time. */
    fun jump(by: Long) = go((time + by).coerceIn(minTime, maxTime - SLOT))

    private fun go(to: Long) {
        if (to >= maxTime) return
        val t = to.coerceAtLeast(minTime)
        // On what's airing now, the place is "now": Up and Down then stay on what's airing now too.
        val s = channel?.let { at(it, t) }
        time = if (s?.p != null && now >= s.start && now < s.end) now else t
        if (time < view) view = slotOf(time)
        if (time >= view + SPAN - SLOT) view = slotOf(time) - 2 * SLOT
    }
}

private enum class GuidePanel { CATEGORIES, OPTIONS }

/**
 * The guide on a TV: the channel you're watching keeps playing in the corner, details of the selected programme beside
 * it, and three hours of programmes below. Hold OK (or ≡) for options; the coloured buttons of TV remotes are shortcuts.
 */
@Composable
fun GuideTv(vm: LiveViewModel, onCatchup: (Channel, Programme) -> Unit, onPick: (Channel) -> Unit) {
    val ctx = LocalContext.current
    val g = remember(vm) { GuideGrid(vm, System.currentTimeMillis()) }
    LaunchedEffect(g) { while (true) { delay(60_000 - System.currentTimeMillis() % 60_000 + 50); val n = System.currentTimeMillis(); if (g.time == g.now) g.follow(n) else g.now = n } }
    val list = vm.visibleChannels
    LaunchedEffect(list) { g.show(list, vm.current?.key) }
    var panel by remember { mutableStateOf<GuidePanel?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(panel) { if (panel == null) focus.requestSoon() }

    fun favorite() { g.channel?.let { vm.toggleFavorite(it); g.marks++ } }
    fun choose() {
        val ch = g.channel ?: return
        val p = g.slot?.p
        when {
            p == null -> onPick(ch)
            p.end <= g.now -> onCatchup(ch, p)
            p.start > g.now -> panel = GuidePanel.OPTIONS      // not on yet: remind me, record
            else -> onPick(ch)
        }
    }
    var okDown by remember { mutableStateOf(false) }

    // Also behind the strip the app leaves free at the left edge.
    Box(Modifier.fillMaxSize().drawBehind {
        val left = 24.dp.toPx()
        drawRect(Brush.verticalGradient(listOf(Color(0xFF1B1D21), Color(0xFF0C0D0F))), Offset(-left, 0f), Size(size.width + left, size.height))
    }) {
        Column(Modifier.fillMaxSize().padding(start = 8.dp, top = 12.dp, end = 20.dp, bottom = 6.dp)
            .focusProperties { canFocus = panel == null }
            .focusRequester(focus)
            .onFocusChanged { if (!it.isFocused) okDown = false }
            .onPreviewKeyEvent { e ->
                val k = e.nativeKeyEvent
                val down = k.action == KeyEvent.ACTION_DOWN
                when (k.keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (down && k.repeatCount == 0) okDown = true
                        else if (down && okDown) { okDown = false; panel = GuidePanel.OPTIONS }   // held
                        else if (!down && okDown) { okDown = false; choose() }
                        true
                    }
                    // Up from the first channel goes to the menu bar, but not by holding the button.
                    KeyEvent.KEYCODE_DPAD_UP -> if (!down) false else g.vertical(-1) || k.repeatCount > 0
                    KeyEvent.KEYCODE_DPAD_DOWN -> { if (down) g.vertical(1); true }
                    KeyEvent.KEYCODE_DPAD_LEFT -> { if (down) g.left(); true }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { if (down) g.right(); true }
                    KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> { if (down) g.vertical(-(g.rows - 1)); true }
                    KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> { if (down) g.vertical(g.rows - 1); true }
                    KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> { if (down) g.jump(-4 * SLOT); true }
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> { if (down) g.jump(4 * SLOT); true }
                    KeyEvent.KEYCODE_PROG_RED -> { if (down) g.toNow(); true }
                    KeyEvent.KEYCODE_PROG_YELLOW -> { if (!down) panel = GuidePanel.CATEGORIES; true }
                    KeyEvent.KEYCODE_PROG_GREEN, KeyEvent.KEYCODE_MENU -> { if (!down && g.channel != null) panel = GuidePanel.OPTIONS; true }
                    KeyEvent.KEYCODE_PROG_BLUE -> { if (down && k.repeatCount == 0) favorite(); true }
                    else -> false
                }
            }
            .focusable()
            .semantics { contentDescription = listOfNotNull(g.channel?.let { vm.nameOf(it) }, g.slot?.p?.title).joinToString(", ") }) {
            Header(g)
            Spacer(Modifier.height(8.dp))
            Grid(g, Modifier.weight(1f))
            Shortcuts(g)
        }

        when (panel) {
            GuidePanel.CATEGORIES -> SidePanel(Ui.tr("Categories"), null, vm.groups.indexOf(vm.groupName).coerceAtLeast(0), false,
                vm.groups.mapIndexed { i, name -> name to { if (name != vm.groupName) { g.first(); vm.selectGroup(i) }; panel = null } }) { panel = null }
            GuidePanel.OPTIONS -> {
                val ch = g.channel; val s = g.slot
                if (ch == null) LaunchedEffect(Unit) { panel = null }
                else SidePanel(s?.p?.title ?: vm.nameOf(ch), vm.nameOf(ch), 0, true, options(ctx, g, ch, s?.p, onCatchup, onPick, ::favorite) { panel = it }) { panel = null }
            }
            null -> {}
        }
    }
}

/** What you can do with [p] on [ch]. [go] opens another panel, or closes this one. */
private fun options(ctx: Context, g: GuideGrid, ch: Channel, p: Programme?, onCatchup: (Channel, Programme) -> Unit, onPick: (Channel) -> Unit,
                    favorite: () -> Unit, go: (GuidePanel?) -> Unit): List<Pair<String, () -> Unit>> {
    val vm = g.vm; val now = g.now
    val out = ArrayList<Pair<String, () -> Unit>>()
    fun add(label: String, f: () -> Unit) { out += label to f }
    fun say(t: String) = Toast.makeText(ctx, Ui.tr(t), Toast.LENGTH_LONG).show()
    val own = MyChannels.defOf(ch) != null || SportMix.kindOf(ch) != null      // made by TV Hub: no stream to record
    when {
        p == null -> add("▶  Watch now") { go(null); onPick(ch) }
        p.end <= now -> add("↺  Watch from the start (catch-up)") { go(null); onCatchup(ch, p) }
        p.start <= now -> {
            add("▶  Watch now") { go(null); onPick(ch) }
            if (PlexGuide.has(p) || Catchup.providerHas(ch, p, Opt.str(Opt.CATCHUP, "auto"))) add("↺  Watch from the start (catch-up)") { go(null); onCatchup(ch, p) }
            if (!Profiles.kids && !own) {
                if (ch.url in Recorder.active) add("■  Stop recording") { go(null); Recorder.stop(ctx, ch.url); g.marks++ }
                else add("⏺  Record until it ends") { go(null); Recorder.start(ctx, ch.url, vm.nameOf(ch), p.end + Opt.int(Opt.REC_END, 2) * 60_000L); g.marks++ }
            }
        }
        else -> {
            val id = "air-" + ch.key + "-" + p.start
            if (Reminders.isSet(ctx, id)) add("⏰  Remove reminder") { Reminders.cancel(ctx, id); g.marks++; go(null) }
            else add("⏰  Remind me when it starts") { Reminders.set(ctx, id, p.title, "Starting now on " + vm.nameOf(ch), p.start); g.marks++; go(null); say("Reminder set") }
            if (!Profiles.kids && !own) {
                if (ScheduledRecordings.isScheduled(p.start, p.title)) add("⏺  Cancel the recording") { ScheduledRecordings.cancel(ctx, ch.url, p.title, p.start); g.marks++; go(null) }
                else add("⏺  Record it") { say(ScheduledRecordings.schedule(ctx, ch.url, p.title, p.start, p.end, p.season, p.episode)); g.marks++; go(null) }
            }
            add("📺  Go to the channel") { go(null); onPick(ch) }
        }
    }
    add(if (ch.key in vm.favorites) "★  Unfavorite" else "☆  Favorite") { favorite(); go(null) }
    add("🕒  Jump to now") { g.toNow(); go(null) }
    add("☰  Categories") { go(GuidePanel.CATEGORIES) }
    return out
}

/** A list over the right of the guide. [held]: opened by holding OK, so that press mustn't pick the first line when let go. */
@Composable
private fun BoxScope.SidePanel(title: String, sub: String?, start: Int, held: Boolean, lines: List<Pair<String, () -> Unit>>, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val state = rememberLazyListState((start - 4).coerceAtLeast(0))
    val first = remember(title) { FocusRequester() }
    var waiting by remember(title) { mutableStateOf(held) }
    var at by remember(title) { mutableIntStateOf(start) }
    LaunchedEffect(title) { state.scrollToItem((start - 4).coerceAtLeast(0)); first.requestSoon() }
    Box(Modifier.matchParentSize().drawBehind { val left = 24.dp.toPx(); drawRect(Color(0x99000000), Offset(-left, 0f), Size(size.width + left, size.height)) })
    Column(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(360.dp).background(Color(0xFF15181D)).padding(horizontal = 16.dp, vertical = 22.dp)
        .onPreviewKeyEvent { e ->
            val k = e.nativeKeyEvent; val down = k.action == KeyEvent.ACTION_DOWN
            when (k.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (down && k.repeatCount == 0) waiting = false      // a new press
                    val skip = waiting || (down && k.repeatCount > 0)
                    if (!down) waiting = false
                    skip
                }
                // The remote stays in the list until it's closed.
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> true
                KeyEvent.KEYCODE_DPAD_UP -> at <= 0
                KeyEvent.KEYCODE_DPAD_DOWN -> at >= lines.size - 1
                KeyEvent.KEYCODE_MENU -> { if (!down) onClose(); true }
                else -> false
            }
        }) {
        Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (sub != null && sub != title) Text(sub, color = Dim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(12.dp))
        LazyColumn(state = state) {
            itemsIndexed(lines) { i, (label, go) ->
                var f by remember { mutableStateOf(false) }
                Text(label, color = if (f) Color.Black else Color.White, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontWeight = if (f || (!held && i == start)) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).then(if (i == start) Modifier.focusRequester(first) else Modifier)
                        .onFocusChanged { f = it.isFocused; if (it.isFocused) at = i }
                        .clip(RoundedCornerShape(8.dp)).background(if (f) Color.White else Color.Transparent)
                        .clickable(interactionSource = null, indication = null) { go() }.padding(horizontal = 14.dp, vertical = 11.dp))
            }
        }
    }
}

/** The channel that's playing, and the selected programme. */
@Composable
private fun Header(g: GuideGrid) {
    val vm = g.vm
    Row(Modifier.fillMaxWidth().height(124.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        // The same player as the full-screen picture: no second connection to the provider.
        Box(Modifier.fillMaxHeight().aspectRatio(16f / 9f).background(Color.Black).border(1.dp, Color(0xFF3A3D43))) {
            val playing = vm.current
            if (playing != null && !SportMix.active) PlainLiveVideo(vm, Modifier.fillMaxSize().padding(1.dp))
            else Text("Nothing playing", color = Dim, fontSize = 13.sp, modifier = Modifier.align(Alignment.Center))
            vm.playError?.let { Text(it, color = Color.White, fontSize = 11.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.Center).padding(horizontal = 10.dp)) }
            Text(clockText(g.now), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 1.dp))
            if (playing != null) Text("${vm.channelNumbers[playing.key] ?: ""} ${vm.nameOf(playing)}".trim(), color = Color.White, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 2.dp))
        }
        g.channel?.let { Details(g, it, g.slot?.p) }
    }
}

@Composable
private fun RowScope.Details(g: GuideGrid, ch: Channel, p: Programme?) {
    val vm = g.vm
    // Looked up after the remote rests on a programme, not for every box it passes.
    val info by produceState<GuideMeta.Info?>(null, p?.title, p?.start) {
        value = null
        if (p == null || GuideMeta.skip(p)) return@produceState
        delay(300)
        value = runCatching { GuideMeta.lookup(p) }.getOrNull()
    }
    val ep by produceState<GuideMeta.Episode?>(null, info, p?.start) {
        value = null
        if (p != null && info?.show == true) value = runCatching { GuideMeta.episode(p, info) }.getOrNull()
    }
    val art = info?.backdrop ?: info?.poster ?: p?.let { vm.artworkFor(it) }
    Box(Modifier.fillMaxHeight().aspectRatio(1.35f).background(Color(0xFF202227)).border(1.dp, Color(0xFF3A3D43))) {
        if (art != null) AsyncImage(model = art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        else if (ch.logo != null) AsyncImage(model = ch.logo, contentDescription = null, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 34.dp))
        Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0xA6000000)).padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (ch.key in vm.favorites) Text("★", color = Color(0xFFFFD54F), fontSize = 13.sp)
            vm.channelNumbers[ch.key]?.let { Text("$it", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
            Text(vm.nameOf(ch), color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p?.title ?: vm.nameOf(ch), color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
            if (p != null) Text("${clockText(p.start)} – ${clockText(p.end)}", color = Color.White, fontSize = 14.sp, maxLines = 1, modifier = Modifier.padding(start = 12.dp))
        }
        val episode = listOfNotNull(p?.takeIf { it.season > 0 }?.let { "S${it.season} E${it.episode}" },
            p?.subTitle?.takeIf { it.isNotEmpty() } ?: ep?.title?.takeIf { it.isNotEmpty() }).joinToString(" · ")
        if (episode.isNotEmpty()) Text(episode, color = Color(0xFFD5D8DD), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val i = info
        if (i != null && (i.rating != null || i.certification != null || i.genres.isNotEmpty())) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                i.rating?.let { RatingBadge(PlexRating("imdb", it)) }
                i.certification?.let { Text(it, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.border(1.dp, Dim, RoundedCornerShape(3.dp)).padding(horizontal = 5.dp, vertical = 1.dp)) }
                Text(listOfNotNull(i.year.takeIf { it > 0 }?.toString(), i.genres.take(3).joinToString(", ").ifEmpty { null }).joinToString(" · "),
                    color = Dim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (p != null && p.start <= g.now && PlexGuide.has(p))
            Text(if (p.end <= g.now) "On your Plex: OK plays it with no ads" else "On your Plex: hold OK to watch from the start, no ads", color = Color(0xFFE5A00D), fontSize = 12.sp, maxLines = 1)
        val desc = p?.desc?.ifEmpty { null } ?: ep?.overview?.ifEmpty { null } ?: info?.overview?.ifEmpty { null }
        Text(desc ?: if (p == null) "No guide information for this channel." else "", color = Color(0xFFC3C7CE), fontSize = 13.sp, lineHeight = 17.sp, overflow = TextOverflow.Ellipsis,
            maxLines = 3)
    }
}

@Composable
private fun Grid(g: GuideGrid, modifier: Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val perMs = (maxWidth - CHANNEL_COL).value / SPAN       // dp per millisecond
        val fit = ((maxHeight - 26.dp) / ROW).toInt().coerceAtLeast(3)
        val rowHeight = (maxHeight - 26.dp) / fit
        LaunchedEffect(fit) { g.rows = fit; g.showRow() }
        Column(Modifier.fillMaxSize()) {
            // The date and the time line.
            Row(Modifier.fillMaxWidth().height(26.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.width(CHANNEL_COL).padding(end = 10.dp)) {
                    Text("‹", color = Dim, fontSize = 15.sp)
                    Text(SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date(g.view)), color = Color(0xFFD5D8DD), fontSize = 13.sp, maxLines = 1,
                        textAlign = TextAlign.End, modifier = Modifier.weight(1f))
                }
                repeat((SPAN / SLOT).toInt()) { i ->
                    Row(Modifier.weight(1f).fillMaxHeight().drawBehind { drawRect(Color(0xFF6A6E76), size = Size(1.5.dp.toPx(), size.height)) }.padding(start = 9.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(clockText(g.view + i * SLOT), color = Color.White, fontSize = 13.sp, maxLines = 1, softWrap = false, modifier = Modifier.weight(1f))
                        if (i == (SPAN / SLOT).toInt() - 1) Text("›", color = Dim, fontSize = 15.sp)
                    }
                }
            }
            val shown = g.channels.subList(g.top.coerceAtMost(g.channels.size), (g.top + fit).coerceAtMost(g.channels.size))
            if (shown.isEmpty()) Text((if (g.vm.allChannels.isEmpty()) g.vm.error else null) ?: "No channels here yet.", color = Dim, fontSize = 16.sp, modifier = Modifier.padding(24.dp))
            Column(Modifier.fillMaxWidth().drawWithContent {
                drawContent()
                // Where "now" is, through every row.
                if (shown.isNotEmpty() && g.now in g.view until g.view + SPAN) {
                    val x = (CHANNEL_COL.value + (g.now - g.view) * perMs).dp.toPx()
                    val w = 26.dp.toPx().coerceAtMost(x - CHANNEL_COL.toPx())
                    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color(0x40FFFFFF)), startX = x - w, endX = x), Offset(x - w, 0f), Size(w, size.height))
                    drawRect(Color(0xE6FFFFFF), Offset(x - 0.75.dp.toPx(), 0f), Size(1.5.dp.toPx(), size.height))
                }
            }) {
                shown.forEachIndexed { i, ch -> key(ch.key) { GuideRow(g, ch, g.top + i, perMs, rowHeight) } }
            }
        }
    }
}

@Composable
private fun GuideRow(g: GuideGrid, ch: Channel, index: Int, perMs: Float, height: Dp) {
    val vm = g.vm; val ctx = LocalContext.current
    GuideOnDemand(vm, ch)
    // Only the row the remote is on follows it: the others aren't drawn again when it moves.
    val picked by remember(g, index) { derivedStateOf { if (g.row == index) g.time else null } }
    val programmes = vm.programmesFor(ch)
    val view = g.view
    val slots = remember(programmes, view) { guideSlots(programmes, view, view + SPAN) }
    Row(Modifier.fillMaxWidth().height(height).drawBehind { drawRect(Color(0xFF34363B), Offset(0f, size.height - 1f), Size(size.width, 1f)) },
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.width(CHANNEL_COL).fillMaxHeight().background(if (picked != null) Color(0x22FFFFFF) else Color.Transparent).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (ch.key in vm.favorites) "★" else "", color = Color(0xFFFFD54F), fontSize = 11.sp, modifier = Modifier.width(15.dp))
            Text("${vm.channelNumbers[ch.key] ?: ""}", color = Color.White, fontSize = 13.sp, maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = 30.dp).padding(end = 6.dp))
            if (ch.logo != null) AsyncImage(model = ch.logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.padding(end = 6.dp).size(34.dp, 24.dp))
            Text(vm.nameOf(ch), color = if (ch.key == vm.current?.key) Ring else Color(0xFFD5D8DD), fontSize = 11.sp, lineHeight = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.weight(1f).fillMaxHeight()) {
            for (s in slots) {
                val from = maxOf(s.start, view); val to = minOf(s.end, view + SPAN)
                if (to <= from) continue
                val sel = picked?.let { it >= s.start && it < s.end } == true
                key(s.start) {
                    Slot(ctx, g, ch, s, if (programmes.isEmpty()) "No information" else "", before = s.start < view && s.p != null, sel = sel,
                        x = ((from - view) * perMs).dp, w = ((to - from) * perMs).dp)
                }
            }
        }
    }
}

@Composable
private fun Slot(ctx: Context, g: GuideGrid, ch: Channel, s: GuideSlot, empty: String, before: Boolean, sel: Boolean, x: Dp, w: Dp) {
    val p = s.p; val now = g.now
    val live = p != null && s.start <= now && s.end > now
    val past = p != null && s.end <= now
    val bg = when { live -> GuideLive; past || p == null -> GuidePast; else -> GuideLater }
    val sport = remember(p) { p != null && Sports.isSportsProgramme(p) }
    val marks = g.marks
    // ↺ can be watched again, ⏰ reminder set, ● recording.
    val sign = remember(p, past, live, marks) {
        when {
            p == null -> ""
            past -> if (Catchup.providerHas(ch, p, Opt.str(Opt.CATCHUP, "auto"))) "↺" else ""
            live -> if (ch.url in Recorder.active) "●" else ""
            ScheduledRecordings.isScheduled(p.start, p.title) -> "●"
            Reminders.isSet(ctx, "air-" + ch.key + "-" + p.start) -> "⏰"
            else -> ""
        }
    }
    val plex = p != null && (past || live) && PlexGuide.has(p)
    Row(Modifier.offset(x = x).width(w).fillMaxHeight().padding(end = 1.5.dp, bottom = 1.dp)
        .background(if (sel) Color(0xFF2E6C9E) else bg)
        .then(if (sel) Modifier.border(2.5.dp, Ring, RoundedCornerShape(2.dp)) else Modifier)
        .drawBehind { if (sport) drawRect(Color(0xFF4CAF50), size = Size(3.dp.toPx(), size.height)) }
        .padding(start = if (w < 30.dp) 3.dp else 8.dp, end = if (w < 30.dp) 1.dp else 5.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val title = p?.title ?: empty
        if (w >= 18.dp) Text((if (before) "‹ " else "") + title, color = if (past || p == null) Color(0xFF8D9199) else Color.White, fontSize = 12.5.sp, lineHeight = 14.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (w >= 60.dp) {
            if (sign.isNotEmpty()) Text(sign, color = if (sign == "●") Color(0xFFFF5252) else Color(0xFFE8EAED), fontSize = 11.sp, modifier = Modifier.padding(start = 4.dp))
            if (plex && w >= 90.dp) Text("PLEX", fontSize = 8.sp, fontWeight = FontWeight.Black, color = Color.Black,
                modifier = Modifier.padding(start = 4.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xFFE5A00D)).padding(horizontal = 3.dp))
        }
    }
}

/** The bottom line: the category, and what the coloured buttons do. Remotes without them: hold OK. */
@Composable
private fun Shortcuts(g: GuideGrid) {
    Row(Modifier.fillMaxWidth().height(28.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${g.vm.groupName}  ·  ${g.channels.size}", color = Color(0xFFD5D8DD), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 260.dp))
        Text("Hold OK for options and categories", color = Dim, fontSize = 12.sp, maxLines = 1, modifier = Modifier.weight(1f).padding(start = 20.dp))
        listOf("Now" to Color(0xFFE53935), "Categories" to Color(0xFFFDD835), "Options" to Color(0xFF43A047), "Favorite" to Color(0xFF1E88E5)).forEach { (label, c) ->
            Text(label, color = Color.White, fontSize = 12.sp, maxLines = 1,
                modifier = Modifier.padding(start = 22.dp).drawBehind { drawRect(c, Offset(0f, size.height + 1.dp.toPx()), Size(size.width, 2.5.dp.toPx())) })
        }
    }
}
