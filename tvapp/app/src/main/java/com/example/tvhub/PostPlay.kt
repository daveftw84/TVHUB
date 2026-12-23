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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException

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
    /**
     * The search for one title's trailer: places to look, best first, each giving videos to try. When a video won't play,
     * the next one is tried, until the places run out. [now] is the trailer to play; null when there's none (left).
     */
    internal class Hunt(val key: String, val places: ArrayDeque<() -> List<String>>) {
        val waiting = ArrayDeque<String>()
        val tried = HashSet<String>()
        @Volatile var now: Trailer? = null
        var trouble = false   // a lookup failed (no connection): "none found" isn't certain
        var at = System.currentTimeMillis()
        // Found trailers are kept 4 hours (YouTube's video addresses expire after about 6); "none found" is tried again later.
        val fresh get() = System.currentTimeMillis() - at < (if (now != null) 4 * 3_600_000L else if (trouble) 60_000L else 15 * 60_000L)
    }
    private val hunts = java.util.concurrent.ConcurrentHashMap<String, Hunt>()

    /** Moves to the next video that might play. [resolve] gives null for one that surely can't (private, blocked here...). */
    internal fun advance(h: Hunt, resolve: (String) -> Trailer?) {
        h.now = null
        while (h.now == null) {
            val url = h.waiting.removeFirstOrNull()
            if (url == null) {
                val place = h.places.removeFirstOrNull() ?: break
                runCatching { h.waiting.addAll(place()) }.onFailure { h.trouble = true; android.util.Log.w("Previews", "Trailer lookup: ${it.message}") }
            } else if (h.tried.add(url)) h.now = resolve(url)
        }
        h.at = System.currentTimeMillis()
    }

    /** [t] wouldn't play: the title's next trailer, or null when there are no more. Blocking. */
    fun next(t: Trailer): Trailer? = synchronized(lookup) {
        val h = hunts[t.key] ?: return null
        if (h.now?.url == t.url) advance(h) { resolve(h.key, it) }   // (else another screen already moved on)
        h.now
    }
    fun focus(i: PlexItem?) { if (i != null) focused = i }
    fun clear() { focused = null }
    val on: Boolean get() = Opt.bool(Binge.PREVIEWS, true)

    /** A trailer to play: a plain address (your Plex server's extra), or a YouTube video's streams. */
    data class Trailer(val url: String, val yt: org.schabi.newpipe.extractor.stream.StreamInfo? = null, val ytId: String? = null, val key: String = "")

    /** A YouTube trailer has its streams when YouTube hands them out, else just its number (played in YouTube's own player). */
    internal fun resolve(key: String, url: String): Trailer? {
        val id = Regex("(?:[?&]v=|youtu\\.be/)([\\w-]{11})").find(url)?.groupValues?.get(1) ?: return Trailer(url, key = key)
        val info = try { YouTube.stream(url) } catch (e: Exception) {
            android.util.Log.w("Previews", "YouTube streams: ${e.message}")
            // These won't play in YouTube's own player either: straight on to the next video.
            if (e is AgeRestrictedContentException || e is PrivateContentException || e is GeographicRestrictionException ||
                e is PaidContentException || e is AccountTerminatedException) return null
            null
        }
        return Trailer(url, info, id, key)
    }

    /**
     * The title's trailer: your Plex server's own (Plex extras) first, then the official ones on YouTube (from TMDB), then a
     * YouTube search, since most servers (shared ones especially) have no extras. Cached. Blocking.
     * [asked]: you pressed Trailer, so look again even if none was found (or would play) a moment ago.
     */
    fun trailer(vm: PlexViewModel, i: PlexItem, asked: Boolean = false): Trailer? {
        val key = (if (i.type == "episode" || i.type == "season") i.showKey else i.ratingKey) ?: i.tmdb?.let { "tmdb:${i.type}:$it" } ?: return null
        wanted = key
        fun known() = hunts[key]?.takeIf { it.fresh && !(asked && it.now == null) }
        known()?.let { return it.now }
        // One lookup at a time (a YouTube lookup is heavy work for a TV); the others wait, then usually hit the cache.
        synchronized(lookup) {
            known()?.let { return it.now }
            // Titles you scrolled past while this waited its turn aren't looked up, so the one you're on doesn't wait for them.
            if (!asked && wanted != key) return null
            val show = i.type != "movie"
            val h = Hunt(key, ArrayDeque(listOf({ plexTrailers(vm, key) }, { tmdbTrailers(i) },
                { youtube(if (i.type == "episode" || i.type == "season") i.showTitle ?: i.title else i.title, if (show && i.type != "show") 0 else i.year, if (show) "show" else "movie") })))
            advance(h) { resolve(key, it) }
            if (hunts.size > 80) hunts.values.removeAll { !it.fresh }
            hunts[key] = h
            return h.now
        }
    }

    private val lookup = Any()
    @Volatile private var wanted = ""

    private fun plexTrailers(vm: PlexViewModel, key: String): List<String> {
        val s = vm.server ?: return emptyList()
        if (key.startsWith("tmdb:")) return emptyList()
        return PlexApi.extras(s, vm.clientId, key)
            .filter { it.title.contains("trailer", true) || it.title.contains("teaser", true) }   // only a real trailer, not an interview
            .mapNotNull { it.partKey }.take(2).map { if (it.startsWith("http")) it else PlexApi.streamUrl(s, it) }
    }

    /**
     * The official trailer key from TMDB (/videos): no YouTube search, so it's quicker and always the studio's trailer.
     * Movies and shows use their own TMDB number; episodes find their show on TMDB by name.
     */
    private fun tmdbTrailers(i: PlexItem): List<String> {
        if (!Tmdb.configured) return emptyList()
        val show = i.type != "movie"
        val id = (if (i.type == "movie" || i.type == "show") i.tmdb else null) ?: run {
            val name = (if (show) i.showTitle ?: i.title else i.title).ifBlank { return emptyList() }
            val q = java.net.URLEncoder.encode(name, "UTF-8")
            Tmdb.get(if (show) "/search/tv?query=$q" else "/search/movie?query=$q" + (if (i.year > 0) "&year=${i.year}" else ""), 7 * 86_400_000L)
                .optJSONArray("results")?.optJSONObject(0)?.optLong("id")?.takeIf { it > 0 }?.toString()
        } ?: return emptyList()
        val vids = Tmdb.get("/${if (show) "tv" else "movie"}/$id/videos?language=" + Tmdb.lang() + "&include_video_language=" + Tmdb.lang() + ",en,null",
            7 * 86_400_000L).optJSONArray("results") ?: return emptyList()
        val list = (0 until vids.length()).mapNotNull { vids.optJSONObject(it) }.filter { it.optString("site") == "YouTube" }
        return list.filter { it.optString("type") in setOf("Trailer", "Teaser") }.sortedWith(compareBy(
            { if (it.optString("type") == "Trailer") 0 else 1 },
            { if (it.optBoolean("official")) 0 else 1 }))
            .map { "https://www.youtube.com/watch?v=" + it.optString("key") }.distinct().take(4)
    }

    internal fun youtube(title: String, year: Int, type: String): List<String> {
        if (title.isBlank()) return emptyList()
        val q = title + (if (year > 0) " $year" else "") + if (type == "movie") " official trailer" else " official trailer series"
        val words = title.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 2 }.take(3)
        return YouTube.search(q).first.filter { v ->
            val name = v.title.lowercase()
            !v.isShort && !v.isLive && v.durationSec in 30..420 && (name.contains("trailer") || name.contains("tráiler")) && words.all { name.contains(it) }
        }.map { it.url }.take(3)
    }
}

/**
 * A trailer: muted behind the billboard, or [full] screen. Fades in once it really plays. When one won't play (or hasn't
 * started after a while) the next way is tried: YouTube's own player, then the title's next trailer, until none are left.
 */
@Composable
fun PreviewVideo(trailer: Previews.Trailer, modifier: Modifier = Modifier, sound: Boolean = false, full: Boolean = false,
                 onStart: () -> Unit = {}, onEnd: () -> Unit = {}, onGone: () -> Unit = {}) {
    var cur by remember(trailer) { mutableStateOf<Previews.Trailer?>(trailer) }
    var bad by remember(trailer) { mutableStateOf<Previews.Trailer?>(null) }
    LaunchedEffect(bad) {
        val b = bad ?: return@LaunchedEffect
        cur = withContext(Dispatchers.IO) { Previews.next(b) }
        if (cur == null) onGone()
    }
    val t = cur ?: return
    key(t.url) {
        // YouTube refused its video addresses (or they wouldn't play): YouTube's own player plays it instead.
        var web by remember { mutableStateOf(t.yt == null && t.ytId != null) }
        var started by remember(web) { mutableStateOf(false) }
        val fail: () -> Unit = { if (t.ytId != null && !web) web = true else bad = t }
        val start: () -> Unit = { started = true; onStart() }
        LaunchedEffect(web) {
            var waited = 0
            while (waited < if (web) 20 else 12) { delay(1_000); if (started) return@LaunchedEffect; if (AppVisible.foreground) waited++ }
            fail()
        }
        if (web && t.ytId != null) YouTubeEmbed(t.ytId, modifier, sound || Opt.bool(Binge.PREVIEW_SOUND, false), full, start, onEnd, fail)
        else NativePreview(t, modifier, sound, full, start, onEnd, fail)
    }
}

/** 🎞 Trailer pressed: the trailer full screen, with sound. Back closes it; it closes by itself at the end. */
@Composable
fun TrailerScreen(vm: PlexViewModel, item: PlexItem, onClose: () -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        var trailer by remember { mutableStateOf<Previews.Trailer?>(null) }
        var message by remember { mutableStateOf<String?>("Loading trailer…") }
        var over by remember { mutableStateOf(false) }
        LaunchedEffect(item.ratingKey) {
            trailer = withContext(Dispatchers.IO) { runCatching { Previews.trailer(vm, item, asked = true) }.getOrNull() }
            if (trailer == null) { message = "No trailer found for this title."; over = true }
        }
        LaunchedEffect(over) { if (over) { delay(4_000); onClose() } }
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            trailer?.let { t ->
                PreviewVideo(t, Modifier.fillMaxSize(), sound = true, full = true, onStart = { message = null }, onEnd = onClose,
                    onGone = { message = "This title's trailers won't play right now."; over = true })
            }
            message?.let { Text(it, color = Color.White, fontSize = 18.sp) }
        }
    }
}

@Composable
private fun NativePreview(trailer: Previews.Trailer, modifier: Modifier, sound: Boolean, full: Boolean, onStart: () -> Unit, onEnd: () -> Unit, onFail: () -> Unit) {
    val url = trailer.url
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var shown by remember(url) { mutableStateOf(false) }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(600), label = "preview")
    // Streams that can't be put together at all: the next way, instead of taking the page down.
    val source = remember(url) { trailer.yt?.let { yt -> runCatching { YouTube.mediaSource(yt, if (full) 1080 else 720) } } }
    if (source?.isFailure == true) { LaunchedEffect(url) { onFail() }; return }
    val player = remember(url) {
        ExoPlayer.Builder(ctx).setMediaSourceFactory(Net.mediaSources(ctx)).build().apply {
            val yt = source?.getOrNull()
            if (yt != null) setMediaSource(yt) else setMediaItem(MediaItem.fromUri(url))
            volume = if (sound) 1f else if (Opt.bool(Binge.PREVIEW_SOUND, false)) 0.6f else 0f
            repeatMode = Player.REPEAT_MODE_OFF
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) { shown = true; onStart() } }
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) { shown = false; onEnd() } }
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    android.util.Log.w("Previews", "Trailer wouldn't play: ${error.errorCodeName}")
                    shown = false; onFail()
                }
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
        useController = false; this.player = player; keepScreenOn = full
        resizeMode = if (full) AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        isFocusable = false; isFocusableInTouchMode = false
    } }, modifier = modifier.alpha(alpha))
}


/** YouTube's own embedded player, muted unless [sound]; no controls, fades in once the video starts. */
@android.annotation.SuppressLint("SetJavaScriptEnabled")
@Composable
private fun YouTubeEmbed(id: String, modifier: Modifier, sound: Boolean, full: Boolean, onStart: () -> Unit, onEnd: () -> Unit, onFail: () -> Unit) {
    var shown by remember(id) { mutableStateOf(false) }
    val alpha by animateFloatAsState(if (shown) 1f else 0f, tween(600), label = "embed")
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    var view by remember { mutableStateOf<android.webkit.WebView?>(null) }
    DisposableEffect(owner, view) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) view?.onPause()
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) view?.onResume()
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    DisposableEffect(Unit) { onDispose { view?.apply { stopLoading(); loadUrl("about:blank"); destroy() } } }
    // Behind a page it fills (and crops to) the space; full screen shows the whole picture.
    val size = if (full) "position:absolute;inset:0;width:100%;height:100%"
        else "position:absolute;top:50%;left:50%;width:177.78vh;height:56.25vw;min-width:100%;min-height:100%;transform:translate(-50%,-50%)"
    // YouTube asks apps to say who they are with their own id as the web address (it refuses to play otherwise, "error 153").
    val home = "https://" + androidx.compose.ui.platform.LocalContext.current.packageName
    val html = """<!doctype html><html><head><meta name="referrer" content="strict-origin-when-cross-origin"><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{$size}</style></head>
<body><div id="p"></div><script src="https://www.youtube.com/iframe_api"></script><script>
function onYouTubeIframeAPIReady(){new YT.Player('p',{videoId:'$id',playerVars:{autoplay:1,mute:${if (sound) 0 else 1},controls:0,disablekb:1,fs:0,iv_load_policy:3,modestbranding:1,playsinline:1,rel:0,origin:'$home',widget_referrer:'$home'},
events:{onReady:function(e){${if (sound) "e.target.unMute();e.target.setVolume(100);" else "e.target.mute();"}e.target.playVideo();},
onStateChange:function(e){if(e.data===1)Tv.playing();if(e.data===0)Tv.ended();},onError:function(){Tv.failed();}}});}
</script></body></html>"""
    val web = androidx.compose.ui.platform.LocalContext.current.let { c ->
        remember(id) { runCatching { android.webkit.WebView(c) }.getOrNull() }   // some TV boxes have no web view at all
    }
    if (web == null) { LaunchedEffect(id) { onFail() }; return }
    androidx.compose.ui.viewinterop.AndroidView(factory = {
        web.apply {
            view = this
            setBackgroundColor(android.graphics.Color.BLACK)
            isFocusable = false; isFocusableInTouchMode = false
            setOnTouchListener { _, _ -> true }   // it's a backdrop: taps go to the page, not YouTube
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            webChromeClient = android.webkit.WebChromeClient()
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            addJavascriptInterface(object {
                @android.webkit.JavascriptInterface fun playing() { main.post { shown = true; onStart() } }
                @android.webkit.JavascriptInterface fun ended() { main.post { shown = false; onEnd() } }
                @android.webkit.JavascriptInterface fun failed() { main.post { shown = false; onFail() } }
            }, "Tv")
            keepScreenOn = full
            loadDataWithBaseURL(home, html, "text/html", "utf-8", null)
        }
    }, modifier = modifier.alpha(alpha))
}
