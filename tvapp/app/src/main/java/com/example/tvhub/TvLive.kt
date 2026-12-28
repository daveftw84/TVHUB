package com.example.tvhub

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Accent = Color(0xFF3D9BFF)
private fun clock(ms: Long) = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(ms))

/**
 * Live TV on a TV, like a cable box (and TiviMate): the channel fills the screen.
 * Up/Down or Channel +/- change channel, number keys jump to a channel, OK shows the info banner,
 * Left opens the channel list over the picture, Right goes back to the last channel.
 */
@Composable
fun TvFullLive(vm: LiveViewModel) {
    val chans0 = vm.channels
    val all = remember(chans0) { chans0.distinctBy { it.key } }
    var banner by remember { mutableStateOf(true) }
    // Nothing playing yet (TV opens on the list, not on the last stream): show the channel list.
    var list by remember { mutableStateOf(vm.current == null) }
    LaunchedEffect(vm.current == null) { if (vm.current == null) list = true }
    var refocus by remember { mutableStateOf(0) }   // puts the remote back on the channel playing
    var digits by remember { mutableStateOf("") }
    val rootFocus = remember { FocusRequester() }
    val ctx = androidx.compose.ui.platform.LocalContext.current

    // The banner shows on every channel change, then hides.
    LaunchedEffect(vm.current?.key) { banner = true }
    LaunchedEffect(banner, vm.current?.key) { if (banner) { delay(5_000); banner = false } }
    // Number entry: jump after a short pause.
    LaunchedEffect(digits) {
        if (digits.isEmpty()) return@LaunchedEffect
        delay(if (digits.length >= 4) 300 else 1_800)
        digits.toIntOrNull()?.let { n -> all.getOrNull(n - 1)?.let { vm.play(it) } }
        digits = ""
    }
    // OK shows the player controls (play/pause, channel list, guide, audio, subtitles…); they hide after 8 s untouched.
    var controls by remember { mutableStateOf(false) }
    var poke by remember { mutableStateOf(0) }
    LaunchedEffect(controls, poke) { if (controls) { delay(8_000); controls = false } }
    // "Search Live TV" (from Sports, Home or the controls) opens over the picture.
    val search = vm.searchRequest != null
    DisposableEffect(Unit) { onDispose { vm.searchRequest = null } }
    LaunchedEffect(search) { if (search) { controls = false; banner = false } }
    LaunchedEffect(list, controls, search) { if (!list && !controls && !search) try { rootFocus.requestFocus() } catch (_: Exception) {} }
    // Live TV picked from the menu: the channel list, also when a channel is still playing from before.
    LaunchedEffect(TvMenuRequest.openList) {
        if (TvMenuRequest.openList) { vm.searchRequest = null; list = true; controls = false; banner = false; refocus++; TvMenuRequest.openList = false }
    }

    // Back: controls → closed; picture → the channel list (still playing) so you can pick another stream;
    // channel list → the side menu. Opening Live TV again lands back on the list, not the same stream.
    if (search) BackHandler { vm.searchRequest = null }
    else if (list) BackHandler { vm.listMode = true; TvMenuRequest.ask++ }
    else if (controls) BackHandler { controls = false }
    else BackHandler { list = true; banner = false }

    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .onFocusChanged { if (it.hasFocus && vm.listMode) vm.listMode = false }   // back in the picture: full screen again
            // With the list open the picture can't hold focus, so the remote always lands on a row you can see.
            .focusProperties { canFocus = !list && !controls && !search }
            .focusRequester(rootFocus).focusable()
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val code = e.nativeKeyEvent.keyCode
                // The remote's own play/pause works with the list or the controls open too.
                when (code) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY -> {
                        if (e.nativeKeyEvent.repeatCount == 0) setLivePlaying(vm, when (code) {
                            KeyEvent.KEYCODE_MEDIA_PLAY -> true; KeyEvent.KEYCODE_MEDIA_PAUSE -> false; else -> !vm.player.playWhenReady })
                        if (!list) banner = true
                        poke++
                        return@onPreviewKeyEvent true
                    }
                    // ⏪ ⏩: 30 seconds a press (holding the key: a few a second). Replays: ⏩ jumps 15 minutes (a game's halftime).
                    KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD,
                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_FORWARD -> {
                        val back = code == KeyEvent.KEYCODE_MEDIA_REWIND || code == KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD || code == KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD
                        if (e.nativeKeyEvent.repeatCount % 6 == 0 && vm.current != null) {
                            if (!back && vm.catchupOf != null) vm.skipAhead(15) else moveLive(vm, ctx, if (back) -30_000 else 30_000)
                        }
                        if (!list) banner = true
                        poke++
                        return@onPreviewKeyEvent true
                    }
                }
                if (list || controls || search) return@onPreviewKeyEvent false
                // Holding ▲▼ used to start a new stream 20 times a second (a frozen box): one change per press.
                if (e.nativeKeyEvent.repeatCount > 0 && code in setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                        KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN)) return@onPreviewKeyEvent true
                when (code) {
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { vm.next(); true }
                    KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { vm.previous(); true }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MENU -> { list = true; banner = false; true }
                    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_LAST_CHANNEL -> { vm.playLast(); true }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        if (vm.playError != null) vm.retry() else { controls = true; banner = true }   // the channel is down: OK tries again
                        true
                    }
                    KeyEvent.KEYCODE_INFO -> { banner = !banner; true }
                    in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> { digits = (digits + (code - KeyEvent.KEYCODE_0)).take(4); true }
                    in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> { digits = (digits + (code - KeyEvent.KEYCODE_NUMPAD_0)).take(4); true }
                    else -> false
                }
            },
    ) {
        LiveVideo(vm, Modifier.fillMaxSize(), remote = true)
        NerdStats(vm.player, Modifier.align(Alignment.TopStart))

        PausedPill(vm, Modifier.align(Alignment.TopStart).padding(28.dp))

        // Typed channel number, top right like a cable box.
        if (digits.isNotEmpty()) {
            val target = digits.toIntOrNull()?.let { all.getOrNull(it - 1) }
            Column(Modifier.align(Alignment.TopEnd).padding(28.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xDD000000)).padding(horizontal = 20.dp, vertical = 10.dp),
                horizontalAlignment = Alignment.End) {
                Text(digits.padEnd(3, '–'), color = Color.White, fontSize = 44.sp, fontWeight = FontWeight.Black, letterSpacing = 4.sp)
                Text(target?.let { vm.nameOf(it) } ?: "No channel", color = Color(0xFFBBBBBB), style = MaterialTheme.typography.bodyMedium)
            }
        }

        AnimatedVisibility((banner || controls) && !list && !search, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.align(Alignment.BottomCenter)) {
            vm.current?.let { ch ->
                InfoBanner(vm, ch, vm.channelNumbers[ch.key] ?: 0, controls = if (!controls) null else { {
                    LiveControls(vm, ch, onPoke = { poke++ },
                        onList = { controls = false; list = true; banner = false },
                        onClose = { controls = false })
                } })
            }
        }

        AnimatedVisibility(list && !search, enter = slideInHorizontally { -it } + fadeIn(), exit = slideOutHorizontally { -it } + fadeOut(),
            modifier = Modifier.align(Alignment.CenterStart)) {
            ChannelOverlay(vm, all, refocus, onPick = { vm.play(it); list = false })
        }

        vm.searchRequest?.let { q ->
            Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().width(640.dp).background(Color(0xF20A0F1A)).padding(24.dp)) {
                LiveSearchPanel(vm, q, remote = true) { vm.searchRequest = null; list = false }
            }
        }
    }
}

/** A stopped picture says why: "⏸ Paused · 2:10 behind live". */
@Composable
internal fun PausedPill(vm: LiveViewModel, modifier: Modifier) {
    var text by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(vm) {
        while (true) {
            text = if (vm.current == null || vm.player.playWhenReady || !vm.playbackAllowed) null
                else Ui.tr("⏸ Paused") + if (vm.canShift && vm.catchupOf == null) " · " + Ui.tr("{0} behind live", behindText(vm.behindMs)) else ""
            delay(500)
        }
    }
    text?.let { Text(it, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
        modifier = modifier.clip(RoundedCornerShape(20.dp)).background(Color(0xCC000000)).padding(horizontal = 16.dp, vertical = 8.dp)) }
}

@Composable
private fun InfoBanner(vm: LiveViewModel, ch: Channel, number: Int, controls: (@Composable () -> Unit)? = null) {
    val (now, next) = vm.nowNext(ch)
    val t = System.currentTimeMillis()
    // Behind live after a pause or rewind: counted along while the banner shows.
    var late by remember { mutableStateOf(vm.behindMs) }
    LaunchedEffect(vm.behind) { while (vm.behind) { late = vm.behindMs; delay(1_000) } }
    // What the stream really is: resolution, frame rate, sound.
    val fmt = vm.player.videoFormat
    val audio = vm.player.audioFormat
    val tags = listOfNotNull(
        fmt?.height?.takeIf { it > 0 }?.let { h -> when { h >= 2000 -> "4K"; h >= 1000 -> "FHD"; h >= 700 -> "HD"; else -> "SD" } },
        fmt?.frameRate?.takeIf { it > 0 }?.let { "${it.toInt()} FPS" },
        audio?.channelCount?.takeIf { it > 0 }?.let { if (it >= 6) "5.1" else if (it == 2) "STEREO" else "MONO" },
        ("⏪ " + Ui.tr("{0} behind live", behindText(late))).takeIf { vm.behind },
        "CATCH-UP".takeIf { ch.archiveDays > 0 && vm.catchupOf == null },
        Ui.tr("⏩ = +15 MIN").takeIf { vm.catchupOf != null },            // replays: fast-forward skips halftime
        Ui.tr("🔁 AUTO-SWITCH").takeIf { vm.gameTitle != null && SportsCenter.switchMode() == "auto" },
    )
    Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000), Color(0xF2000000))))
        .padding(start = 40.dp, end = 40.dp, top = 60.dp, bottom = 28.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(96.dp, 64.dp).clip(RoundedCornerShape(8.dp)).background(Color(0x22FFFFFF)), contentAlignment = Alignment.Center) {
                if (ch.logo != null) AsyncImage(model = ch.logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(6.dp))
                else Text(vm.nameOf(ch).take(3), color = Color.White, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$number", color = Accent, fontWeight = FontWeight.Black, fontSize = 22.sp)
                    Spacer(Modifier.width(10.dp))
                    Text(vm.nameOf(ch), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false))
                    if (ch.key in vm.favorites) Text("  ★", color = Color(0xFFFFC107), fontSize = 20.sp)
                    tags.forEach { tag ->
                        Text(tag, color = Color(0xFFDDDDDD), fontSize = 11.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(start = 8.dp).clip(RoundedCornerShape(4.dp)).background(Color(0x33FFFFFF)).padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                    Text("   " + clock(t), color = Color(0xFFBBBBBB), fontSize = 16.sp)
                }
                Spacer(Modifier.height(6.dp))
                Text(now?.title ?: "No information", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (now != null) {
                    // IMDb rating, age rating and genres for films and shows (GuideMeta, saved on the device).
                    val info by produceState<GuideMeta.Info?>(null, now.title, now.start) {
                        value = null
                        if (!GuideMeta.skip(now)) { delay(300); value = runCatching { GuideMeta.lookup(now) }.getOrNull() }
                    }
                    info?.takeIf { it.rating != null || it.certification != null }?.let { i ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 4.dp)) {
                            i.rating?.let { RatingBadge(PlexRating("imdb", it)) }
                            i.certification?.let { Text(it, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.border(1.dp, Color(0xAAFFFFFF), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 1.dp)) }
                            i.genres.take(3).joinToString(", ").ifEmpty { null }?.let { Text(it, color = Color(0xFFCCCCCC), fontSize = 14.sp) }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                        Text("${clock(now.start)} – ${clock(now.end)}", color = Color(0xFFCCCCCC), fontSize = 15.sp)
                        Spacer(Modifier.width(12.dp))
                        val frac = ((t - now.start).toFloat() / (now.end - now.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                        Box(Modifier.width(220.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x44FFFFFF))) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(Accent))
                        }
                        Text("   ${((now.end - t) / 60_000).coerceAtLeast(0)} min left", color = Color(0xFFCCCCCC), fontSize = 15.sp)
                    }
                    if (now.desc.isNotEmpty()) Text(now.desc, color = Color(0xFFAAAAAA), fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp).widthIn(max = 900.dp))
                }
                next?.let { Text("Next  ${clock(it.start)}   ${it.title}", color = Color(0xFF9FB8D9), fontSize = 15.sp, maxLines = 1, modifier = Modifier.padding(top = 6.dp)) }
                vm.feedLabel?.let { f ->
                    Text((vm.gameTitle?.let { "$it  ·  " } ?: "") + f + "   " + Ui.tr("▲▼ switch feed"), color = Color(0xFFFFD54F), fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                    FeedTags(ch.name)
                }
                if (controls != null) controls()
                else if (vm.feedLabel == null) Text("OK controls   ▲▼ channels   ◀ or Back channel list   ▶ last channel   0-9 type a number", color = Color(0xFF777777), fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            }
        }
    }
}

/** The channel list over the picture: groups on the left, channels with what's on now. */
@Composable
private fun ChannelOverlay(vm: LiveViewModel, all: List<Channel>, refocus: Int, onPick: (Channel) -> Unit) {
    val listState = rememberLazyListState()
    val chans = vm.visibleChannels
    val start = chans.indexOfFirst { it.key == (vm.current ?: vm.recentChannels.firstOrNull())?.key }.coerceAtLeast(0)
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(vm.groupName, refocus) {
        listState.scrollToItem((start - 3).coerceAtLeast(0))
        // A slow box can take a few frames to lay the row out: keep trying so focus never stays behind the list.
        firstFocus.requestSoon()
    }
    Row(Modifier.fillMaxHeight().width(820.dp).background(Brush.horizontalGradient(listOf(Color(0xF20A0F1A), Color(0xE60A0F1A), Color.Transparent)))) {
        LazyColumn(Modifier.width(230.dp).fillMaxHeight().padding(vertical = 24.dp), contentPadding = PaddingValues(horizontal = 12.dp)) {
            itemsIndexed(vm.groups, key = { i, g -> "$i:$g" }) { i, g ->
                val sel = g == vm.groupName
                var focused by remember { mutableStateOf(false) }
                Text(g, color = if (sel) Accent else Color.White, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).onFocusChanged { focused = it.isFocused }
                        .clip(RoundedCornerShape(8.dp)).background(if (focused) Color(0x33FFFFFF) else Color.Transparent)
                        .clickable { vm.selectGroup(i) }.padding(horizontal = 12.dp, vertical = 9.dp))
            }
        }
        LazyColumn(Modifier.width(560.dp).fillMaxHeight().padding(vertical = 24.dp), state = listState, contentPadding = PaddingValues(end = 12.dp)) {
            if (chans.isEmpty()) item(key = "empty") {
                Text((if (all.isEmpty()) vm.error else null) ?: "No channels here yet.", color = Color(0xFFCCCCCC), fontSize = 16.sp, modifier = Modifier.padding(12.dp))
            }
            itemsIndexed(chans, key = { _, c -> c.key }) { i, ch ->
                val n = vm.channelNumbers[ch.key] ?: 0
                val playing = ch.key == vm.current?.key
                val now = vm.nowNext(ch).first
                var focused by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp).then(if (i == start) Modifier.focusRequester(firstFocus) else Modifier)
                    .onFocusChanged { focused = it.isFocused }.clip(RoundedCornerShape(8.dp))
                    .background(if (focused) Color.White else if (playing) Color(0x333D9BFF) else Color.Transparent)
                    .clickable { onPick(ch) }.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    val fg = if (focused) Color.Black else Color.White
                    Text("$n", color = if (focused) Color.Black else Accent, fontWeight = FontWeight.Bold, modifier = Modifier.width(44.dp))
                    Box(Modifier.size(52.dp, 34.dp), contentAlignment = Alignment.Center) {
                        if (ch.logo != null) AsyncImage(model = ch.logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text((if (ch.key in vm.favorites) "★ " else "") + vm.nameOf(ch), color = fg, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        // Event names can be long: two lines, and they scroll when the row is selected.
                        Text(now?.title ?: "No information", color = if (focused) Color(0xFF333333) else Color(0xFFAAAAAA), fontSize = 13.sp,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)   // same height focused or not: no jumping while you move
                        if (now != null) {
                            val t = System.currentTimeMillis()
                            val frac = ((t - now.start).toFloat() / (now.end - now.start).coerceAtLeast(1)).coerceIn(0f, 1f)
                            Box(Modifier.padding(top = 3.dp).fillMaxWidth(0.6f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(if (focused) Color(0x33000000) else Color(0x33FFFFFF))) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth(frac).background(Accent))
                            }
                        }
                    }
                    if (playing) Text("▶", color = if (focused) Color.Black else Accent)
                }
            }
        }
    }
}

/** Asks the TV side menu to take focus (Live TV's Back from full screen). */
object TvMenuRequest {
    var ask by androidx.compose.runtime.mutableIntStateOf(0)
    /** Set when Live TV is picked from the menu: it opens on the channel list instead of the last stream. */
    var openList by mutableStateOf(false)
}

/** Takes the remote's focus as soon as the target is on screen (a slow box can need a second to draw it). */
suspend fun FocusRequester.requestSoon() {
    repeat(40) { if (runCatching { requestFocus() }.isSuccess) return; delay(50) }
}

/** Pause, or play on from the same place (LiveViewModel keeps what came in meanwhile). */
private fun setLivePlaying(vm: LiveViewModel, on: Boolean) { if (vm.player.playWhenReady != on) vm.player.playWhenReady = on }

/** "2:35" */
internal fun behindText(ms: Long): String { val t = ms / 1000; return if (t >= 3600) "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60) else "%d:%02d".format(t / 60, t % 60) }

/** ⏪ / ⏩ on a live channel, with a word when it can't go further. */
internal fun moveLive(vm: LiveViewModel, ctx: android.content.Context, ms: Long) {
    if (vm.shiftBy(ms)) return
    val t = when {
        ms > 0 -> "This is live already"
        vm.canShift -> "That's as far back as it goes"
        else -> "This channel can't go back yet"
    }
    android.widget.Toast.makeText(ctx, Ui.tr(t), android.widget.Toast.LENGTH_SHORT).show()
}

/** The player controls row on the full-screen picture (OK opens it). */
@Composable
private fun LiveControls(vm: LiveViewModel, ch: Channel, onPoke: () -> Unit, onList: () -> Unit, onClose: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { first.requestSoon() }
    // Follows the player, so the label is right after the remote's pause key or a channel change too.
    var paused by remember { mutableStateOf(!vm.player.playWhenReady) }
    DisposableEffect(vm.player) {
        val l = object : androidx.media3.common.Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { paused = !playWhenReady }
        }
        vm.player.addListener(l)
        onDispose { vm.player.removeListener(l) }
    }
    var subsOff by remember { mutableStateOf(C.TRACK_TYPE_TEXT in vm.player.trackSelectionParameters.disabledTrackTypes) }
    var note by remember { mutableStateOf<String?>(null) }
    val p = vm.player
    @Composable
    fun Btn(label: String, mod: Modifier = Modifier, onClick: () -> Unit) {
        var f by remember { mutableStateOf(false) }
        Text(Ui.tr(label), color = if (f) Color.Black else Color.White, fontSize = 15.sp, maxLines = 1, softWrap = false, fontWeight = FontWeight.SemiBold,
            modifier = mod.clip(RoundedCornerShape(20.dp)).background(if (f) Color.White else Color(0x33FFFFFF))
                .onFocusChanged { f = it.isFocused }.clickable { onPoke(); onClick() }
                .padding(horizontal = 14.dp, vertical = 8.dp))
    }
    note?.let { Text(it, color = Color(0xFFBBBBBB), fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp)) }
    // Scrolls sideways when the buttons don't fit (longer words in Spanish).
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = 12.dp).onPreviewKeyEvent { onPoke(); false }
            .horizontalScroll(androidx.compose.foundation.rememberScrollState())) {
        Btn(if (paused) "▶ Play" else "⏸ Pause", Modifier.focusRequester(first)) {
            setLivePlaying(vm, !p.playWhenReady)
        }
        val ctx = androidx.compose.ui.platform.LocalContext.current
        // Once the channel has something to go back to (checked while the buttons show).
        var canBack by remember { mutableStateOf(vm.canShift) }
        LaunchedEffect(ch.key) { while (true) { canBack = vm.canShift; delay(1_000) } }
        if (canBack) Btn("⏪ 30 s") { moveLive(vm, ctx, -30_000) }
        if (vm.behind) {
            Btn("⏩ 30 s") { moveLive(vm, ctx, 30_000); if (!vm.behind) runCatching { first.requestFocus() } }   // live again: this button goes
            Btn("● Go live") { runCatching { first.requestFocus() }; vm.goLive() }
        }
        Btn("☰ Channels") { onList() }
        Btn("🔍 Search") { onClose(); vm.searchRequest = "" }
        Btn("📅 Guide") { onClose(); Buttons.request(Buttons.Action.GUIDE) }
        if (!Profiles.kids) {
            val recording = ch.url in Recorder.active
            Btn(if (recording) "■ Stop recording" else "⏺ Record") {
                if (recording) Recorder.stop(ctx, ch.url)
                else {
                    val now = vm.nowNext(ch).first
                    Recorder.start(ctx, ch.url, vm.nameOf(ch), (now?.end ?: (System.currentTimeMillis() + LiveViewModel.HOUR)) + Opt.int(Opt.REC_END, 2) * 60_000L)
                    note = Ui.tr(if (now != null) "Recording until the programme ends" else "Recording for an hour")
                }
            }
        }
        Btn(if (ch.key in vm.favorites) "★ Unfavorite" else "☆ Favorite") { vm.toggleFavorite(ch) }
        Btn("🔊 Audio") {
            val groups = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSupported }
            if (groups.size < 2) { note = Ui.tr("Only one audio track"); return@Btn }
            val cur = groups.indexOfFirst { it.isSelected }
            val next = groups[(cur + 1).mod(groups.size)]
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setOverrideForType(TrackSelectionOverride(next.mediaTrackGroup, 0)).build()
            note = next.getTrackFormat(0).let { it.label ?: it.language ?: Ui.tr("Track {0}", "${groups.indexOf(next) + 1}") }
        }
        Btn(if (subsOff) "CC On" else "CC Off") {
            val off = !subsOff
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, off).build()
            subsOff = off
        }
        if (Corners.slots.isNotEmpty()) Btn("⧉ Close windows") { Corners.closeAll() }
        Btn("↩ Last channel") { vm.playLast() }
    }
}
