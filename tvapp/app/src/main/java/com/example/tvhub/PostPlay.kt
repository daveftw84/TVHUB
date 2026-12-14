package com.example.tvhub

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

/**
 * Binge control, like the big streaming apps: the next episode starts after a countdown, and after 3 episodes in a
 * row (or 90 minutes) with no button pressed it asks "Are you still watching?" instead of playing on.
 */
object Binge {
    const val STILL = "still_watching"
    const val RECS = "postplay_recs"
    const val PREVIEWS = "autoplay_previews"
    const val PREVIEW_SOUND = "preview_sound"

    @Volatile var lastInput = System.currentTimeMillis()
    @Volatile var autoCount = 0

    /** Any remote button or touch (MainActivity calls this). */
    fun input() { lastInput = System.currentTimeMillis(); autoCount = 0 }
    fun shouldAsk(): Boolean = KidsGuard.windingDown() ||   // kids near bedtime: no next episode by itself
        Opt.bool(STILL, true) && (autoCount >= 3 || System.currentTimeMillis() - lastInput > 90 * 60_000L)
}

enum class PostMode { NEXT, RECOMMEND, STILL }

/**
 * The end-of-video card: next episode with a 10 s countdown, a recommendation after a movie (15 s), or the
 * "Are you still watching?" check. The video shrinks into the corner while it shows (the caller does that).
 * [onGo] gets true when the countdown ran out by itself.
 */
@Composable
fun PostPlayCard(vm: PlexViewModel, mode: PostMode, media: PlexItem, next: PlexItem?, rec: PlexItem?,
                 onGo: (auto: Boolean) -> Unit, onCredits: () -> Unit, onBrowse: () -> Unit, stinger: Boolean = false) {
    val total = when (mode) { PostMode.NEXT -> 10; PostMode.RECOMMEND -> 15; PostMode.STILL -> 0 }
    var left by remember(mode) { mutableIntStateOf(total) }
    LaunchedEffect(mode) {
        if (total == 0) return@LaunchedEffect
        while (left > 0) { delay(1000); left-- }
        onGo(true)
    }
    // Nobody answers "Are you still watching?": back to browsing after 10 minutes (no frozen picture on the TV all night).
    if (mode == PostMode.STILL) LaunchedEffect(Unit) { delay(10 * 60_000L); onBrowse() }
    val go = remember { FocusRequester() }
    LaunchedEffect(mode) { runCatching { go.requestFocus() } }
    BackHandler { if (mode == PostMode.STILL) onBrowse() else onCredits() }
    val bed = KidsGuard.windingDown()
    val item = if (mode == PostMode.RECOMMEND) rec else next.takeUnless { bed && mode == PostMode.STILL }
    val shape = RoundedCornerShape(14.dp)
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color(0xF2000000), Color(0xCC000000), Color(0x33000000))))) {
        Column(Modifier.align(Alignment.CenterStart).padding(start = 48.dp, end = 24.dp).widthIn(max = 560.dp)) {
            Text(when (mode) {
                PostMode.NEXT -> Ui.tr("Next episode")
                PostMode.RECOMMEND -> Ui.tr("Because you watched {0}").replace("{0}", media.showTitle ?: media.title)
                PostMode.STILL -> if (bed) Ui.tr("That's the last one for tonight 🌙") else Ui.tr("Are you still watching?")
            }, color = Color(0xFFBBBBBB), fontSize = 15.sp, fontWeight = FontWeight.Bold)
            if (item != null) {
                Spacer(Modifier.height(10.dp))
                Box(Modifier.width(360.dp).aspectRatio(16f / 9f).clip(shape).background(Color(0xFF222222))) {
                    val img = if (item.type == "episode") vm.landscape(item, 720) else vm.backdrop(item)
                    img?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                    if (total > 0) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(5.dp).background(Color(0x55FFFFFF))) {
                        val f by animateFloatAsState((total - left).toFloat() / total, tween(950), label = "count")
                        Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(Color.White))
                    }
                }
                Spacer(Modifier.height(10.dp))
                Text(if (item.type == "episode") (item.showTitle ?: "") else item.title, color = Color.White, fontSize = 26.sp,
                    fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val sub = if (item.type == "episode") "S${item.season} · E${item.index}  ${item.title}"
                    else listOfNotNull(item.year.takeIf { it > 0 }?.toString(), item.contentRating, item.genres.take(2).joinToString(" • ").ifEmpty { null }).joinToString("  ·  ")
                if (sub.isNotBlank()) Text(sub, color = Color(0xFFDDDDDD), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                item.summary?.let { Text(it, color = Color(0xFFAAAAAA), fontSize = 13.sp, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp)) }
            } else if (mode == PostMode.STILL) {
                Text(media.showTitle ?: media.title, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CardButton(when (mode) {
                    PostMode.NEXT -> if (left > 0) Ui.tr("▶  Next episode in {0}").replace("{0}", "$left") else Ui.tr("▶  Play now")
                    PostMode.RECOMMEND -> if (left > 0) Ui.tr("▶  Play in {0}").replace("{0}", "$left") else Ui.tr("▶  Play")
                    PostMode.STILL -> if (bed) Ui.tr("Goodnight!") else Ui.tr("Continue watching")
                }, primary = true, modifier = Modifier.focusRequester(go)) { if (bed && mode == PostMode.STILL) onBrowse() else onGo(false) }
                if (mode != PostMode.STILL) CardButton(if (stinger) Ui.tr("Watch credits ✨ scene after") else Ui.tr("Watch credits")) { onCredits() }
                if (!(bed && mode == PostMode.STILL)) CardButton(Ui.tr("Back to browse")) { onBrowse() }
            }
        }
    }
}

@Composable
private fun CardButton(label: String, primary: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Text(label, color = if (primary) Color.Black else Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp,
        modifier = modifier.focusRing(shape, 1.06f).clip(shape).background(if (primary) Color.White else Color(0x99505050))
            .clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp))
}

/**
 * Autoplay previews: the title you rest on in the Library home plays its trailer, muted, in the billboard.
 * [focus] is called by the cards; the billboard waits a moment so passing over titles doesn't start videos.
 */
object Previews {
    var focused by mutableStateOf<PlexItem?>(null); private set
    // Found trailers are kept 4 hours (YouTube's video addresses expire after about 6); "none found" is tried again after 15 minutes.
    private val trailers = HashMap<String, Pair<Trailer?, Long>>()
    private fun cached(key: String): Pair<Trailer?, Long>? = synchronized(trailers) {
        trailers[key]?.takeIf { (t, at) -> System.currentTimeMillis() - at < (if (t == null) 15 * 60_000L else 4 * 3_600_000L) }
    }
    /** Forgets a trailer that wouldn't play, so the next look finds a fresh one. */
    fun failed(t: Trailer) { synchronized(trailers) { trailers.entries.removeAll { it.value.first == t } } }
    fun focus(i: PlexItem?) { if (i != null) focused = i }
    fun clear() { focused = null }
    val on: Boolean get() = Opt.bool(Binge.PREVIEWS, true)

    /** A trailer to play: a plain address (your Plex server's extra), or a YouTube video's streams. */
    data class Trailer(val url: String, val yt: org.schabi.newpipe.extractor.stream.StreamInfo? = null)

    /**
     * The title's trailer: your Plex server's own (Plex extras) first, then the official trailer on YouTube, since
     * most servers (shared ones especially) have no extras. Cached. Blocking.
     */
    fun trailer(vm: PlexViewModel, i: PlexItem): Trailer? {
        val key = (if (i.type == "episode" || i.type == "season") i.showKey else i.ratingKey) ?: return null
        cached(key)?.let { return it.first }
        // One lookup at a time (a YouTube lookup is heavy work for a TV); the others wait, then usually hit the cache.
        synchronized(lookup) { return find(vm, i, key) }
    }

    private val lookup = Any()

    private fun find(vm: PlexViewModel, i: PlexItem, key: String): Trailer? {
        cached(key)?.let { return it.first }
        val s = vm.server ?: return null
        val extras = runCatching { PlexApi.extras(s, vm.clientId, key) }.getOrDefault(emptyList())
        val t = extras.firstOrNull { it.title.contains("trailer", true) } ?: extras.firstOrNull()
        val plex = t?.partKey?.let { if (it.startsWith("http")) it else PlexApi.streamUrl(s, it) }?.let { Trailer(it) }
        val out = plex ?: runCatching { tmdbTrailer(i) }.onFailure { android.util.Log.w("Previews", "TMDB trailer: ${it.message}") }.getOrNull() ?: runCatching { youtube(if (i.type == "episode" || i.type == "season") i.showTitle ?: i.title else i.title, i.year, i.type) }.getOrNull()
        synchronized(trailers) { trailers[key] = out to System.currentTimeMillis() }
        return out
    }

    /**
     * The official trailer key from TMDB (/videos): no YouTube search, so it's quicker and always the studio's trailer.
     * Movies and shows use their own TMDB number; episodes find their show on TMDB by name.
     */
    private fun tmdbTrailer(i: PlexItem): Trailer? {
        if (!Tmdb.configured) return null
        val show = i.type != "movie"
        val id = (if (i.type == "movie" || i.type == "show") i.tmdb else null) ?: run {
            val name = (if (show) i.showTitle ?: i.title else i.title).ifBlank { return null }
            val q = java.net.URLEncoder.encode(name, "UTF-8")
            Tmdb.get(if (show) "/search/tv?query=$q" else "/search/movie?query=$q" + (if (i.year > 0) "&year=${i.year}" else ""), 7 * 86_400_000L)
                .optJSONArray("results")?.optJSONObject(0)?.optLong("id")?.takeIf { it > 0 }?.toString()
        } ?: return null
        val vids = Tmdb.get("/${if (show) "tv" else "movie"}/$id/videos?language=" + Tmdb.lang() + "&include_video_language=" + Tmdb.lang() + ",en,null",
            7 * 86_400_000L).optJSONArray("results") ?: return null
        val list = (0 until vids.length()).mapNotNull { vids.optJSONObject(it) }.filter { it.optString("site") == "YouTube" }
        val v = list.sortedWith(compareBy(
            { if (it.optString("type") == "Trailer") 0 else if (it.optString("type") == "Teaser") 1 else 2 },
            { if (it.optBoolean("official")) 0 else 1 })).firstOrNull()?.takeIf { it.optString("type") in setOf("Trailer", "Teaser") } ?: return null
        val url = "https://www.youtube.com/watch?v=" + v.optString("key")
        return Trailer(url, YouTube.stream(url))
    }

    private fun youtube(title: String, year: Int, type: String): Trailer? {
        if (title.isBlank()) return null
        val q = title + (if (year > 0) " $year" else "") + if (type == "movie") " official trailer" else " official trailer series"
        val words = title.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 2 }.take(3)
        val v = YouTube.search(q).first.firstOrNull { v ->
            !v.isShort && !v.isLive && v.durationSec in 30..420 && v.title.contains("trailer", true) &&
                words.all { v.title.lowercase().contains(it) }
        } ?: return null
        return Trailer(v.url, YouTube.stream(v.url))
    }
}

/** A muted video behind the billboard; fades in once it really plays. */
@Composable
fun PreviewVideo(trailer: Previews.Trailer, modifier: Modifier = Modifier, sound: Boolean = false) {
    val url = trailer.url
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var shown by remember(url) { mutableStateOf(false) }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(600), label = "preview")
    val player = remember(url) {
        ExoPlayer.Builder(ctx).setMediaSourceFactory(Net.mediaSources(ctx)).build().apply {
            val yt = trailer.yt
            if (yt != null) setMediaSource(YouTube.mediaSource(yt, 720)) else setMediaItem(MediaItem.fromUri(url))
            volume = if (sound) 1f else if (Opt.bool(Binge.PREVIEW_SOUND, false)) 0.6f else 0f
            repeatMode = Player.REPEAT_MODE_OFF
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) shown = true }
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) shown = false }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) { shown = false; Previews.failed(trailer) }
            })
            prepare(); playWhenReady = true
        }
    }
    // Stops when the app goes to the background (Home button, screen off) and carries on when you come back.
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(player, owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) player.pause()
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME && player.playbackState != Player.STATE_ENDED) player.play()
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    DisposableEffect(player) { onDispose { player.release() } }
    AndroidView(factory = { c -> PlayerView(c).apply {
        useController = false; this.player = player; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        isFocusable = false; isFocusableInTouchMode = false
    } }, modifier = modifier.alpha(alpha))
}
