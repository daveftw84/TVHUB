package com.example.tvhub

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The TV Home's spotlight, Netflix style: the title you're on fills the top of the screen (its backdrop fading in
 * behind everything, its logo, year, rating and story), and rows glide so the focused card stays at the left edge.
 */
object Spotlight {
    const val KEY = "home_spotlight"   // on by default on TVs
    var title by mutableStateOf<HubTitle?>(null)
    val on: Boolean get() = Opt.bool(KEY, true)
}

/**
 * Keeps the focused item near the start of a row (and the focused row near the top). A critically damped spring, so
 * holding an arrow key glides instead of stuttering through half-finished animations. Items already sitting at the
 * pivot don't move, and the first items of a row stay where they are.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
val PivotScroll = object : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = spring(dampingRatio = 1f, stiffness = 1100f)
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val pivot = containerSize * 0.04f
        val d = offset - pivot
        return if (kotlin.math.abs(d) < 2f) 0f else d
    }
}

/** Up and down through rows: the focused card sits [titleRoom] px from the top, so the row's title above it stays in view. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun rowPivot(titleRoom: Float): BringIntoViewSpec = RowPivot(titleRoom)

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
class RowPivot(private val titleRoom: Float) : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = spring(dampingRatio = 1f, stiffness = 1100f)
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val d = offset - titleRoom
        return if (kotlin.math.abs(d) < 2f) 0f else d
    }
}

/** Card rows inside a list that keeps row titles in view: sideways they still glide to the left edge. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@androidx.compose.runtime.Composable
fun CardRows(content: @androidx.compose.runtime.Composable () -> Unit) {
    val cur = androidx.compose.foundation.gestures.LocalBringIntoViewSpec.current
    if (cur is RowPivot) androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides PivotScroll, content = content)
    else content()
}

/**
 * The TV default for every other screen: scroll only when the focused item gets near an edge, then keep 18% of
 * room around it (so you can see what's next), with the same smooth spring.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
val TvScroll = object : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = spring(dampingRatio = 1f, stiffness = 1100f)
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        if (size >= containerSize) return offset   // taller than the screen: show its start
        val margin = minOf(containerSize * 0.18f, (containerSize - size) / 2f)
        val end = offset + size
        return when {
            offset < margin -> offset - margin
            end > containerSize - margin -> end - (containerSize - margin)
            else -> 0f
        }
    }
}

private fun imdbOf(t: HubTitle) = t.traktId?.imdb ?: t.item?.imdb

/** A card's score, running time, genres and kind: your library's details, else Trakt's. */
fun HubTitle.score(): Double = item?.rating?.takeIf { it > 0 } ?: facts.rating
fun HubTitle.minutes(): Int = item?.duration?.takeIf { it > 0 }?.let { (it / 60_000).toInt() } ?: facts.runtime
fun HubTitle.genreList(): List<String> = item?.genres?.takeIf { it.isNotEmpty() } ?: facts.genres
fun HubTitle.isShow(): Boolean = item?.type?.let { it == "show" || it == "episode" || it == "season" } ?: (traktId?.isShow == true)

fun spotBackdrop(plex: PlexViewModel, t: HubTitle): String? =
    t.item?.let { plex.backdrop(it) } ?: imdbOf(t)?.let { Cinemeta.background(it) } ?: t.poster

private fun spotLogo(plex: PlexViewModel, t: HubTitle): String? =
    t.item?.clearLogo?.let { plex.image(it, 800, 300) } ?: imdbOf(t)?.let { Cinemeta.logo(it) }

/**
 * The billboard's backdrop and logo: Fanart.tv, then TMDB (each with your own key: textless backdrops, logos in
 * your language), then Plex's own art, then Cinemeta.
 */
suspend fun spotArt(plex: PlexViewModel, t: HubTitle): Pair<String?, String?> {
    val i = t.item
    val best = if (Fanart.anyConfigured) runCatching {
        Fanart.best(t.isShow(), imdbOf(t), t.traktId?.tmdb ?: i?.tmdb?.takeIf { i.type != "episode" }, t.traktId?.tvdb ?: i?.tvdb)
    }.getOrNull() else null
    return (best?.background ?: spotBackdrop(plex, t)) to (best?.logo ?: spotLogo(plex, t))
}

/** [spotArt] as Compose state: Plex / Cinemeta at once without keys; with keys, once they've answered. */
@Composable
fun rememberSpotArt(plex: PlexViewModel, t: HubTitle?): Pair<String?, String?> {
    val quick = if (t == null || Fanart.anyConfigured) null to null else spotBackdrop(plex, t) to spotLogo(plex, t)
    val art by produceState(quick, t, Fanart.anyConfigured) { value = t?.let { spotArt(plex, it) } ?: (null to null) }
    return art
}

/** The backdrop layer: fills the screen behind Home, fading between titles, darkened toward the rows and the left. */
@Composable
fun SpotlightBackdrop(plex: PlexViewModel, modifier: Modifier = Modifier) {
    val bg = MaterialTheme.colorScheme.background
    // Wait a moment on a card before swapping the picture, so fast scrolling stays calm.
    var shown by remember { mutableStateOf(Spotlight.title) }
    LaunchedEffect(Spotlight.title) { delay(260); shown = Spotlight.title }
    Box(modifier.fillMaxSize().background(bg)) {
        Crossfade(shown, animationSpec = tween(700), label = "backdrop",
            modifier = Modifier.fillMaxSize()) { t ->
            // The wide picture, or the poster when a title has none (new releases often don't yet).
            val wide = rememberSpotArt(plex, t).first
            var bad by remember(wide) { mutableStateOf(false) }
            val url = if (bad) t?.poster else wide ?: t?.poster
            if (url != null) AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, onError = { if (url == wide) bad = true },
                modifier = Modifier.fillMaxSize())
        }
        // After a second on a Plex title, its trailer plays (muted) over the picture, like the big streaming apps.
        val item = shown?.item
        if (item != null && Previews.on) {
            var trailer by remember(item.ratingKey) { mutableStateOf<Previews.Trailer?>(null) }
            LaunchedEffect(item.ratingKey) {
                delay(1_400)   // only once you've stopped on it, so scrolling stays quick
                trailer = withContext(Dispatchers.IO) { runCatching { Previews.trailer(plex, item) }.getOrNull() }
            }
            trailer?.let { u -> androidx.compose.runtime.key(u.url) { PreviewVideo(u, Modifier.fillMaxSize()) } }
        }
        // The picture fills the screen; it fades on the left (behind the story) and at the bottom (behind the rows).
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to bg.copy(alpha = 0.85f), 0.38f to bg.copy(alpha = 0.45f), 0.7f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.38f to Color.Transparent, 0.6f to bg.copy(alpha = 0.8f), 0.76f to bg, 1f to bg)))
    }
}

/**
 * A title's story in the viewer's language (Spanish app, or a language mode) from Trakt's translations, no AI;
 * [fallback] (the source's own story) until it arrives or when Trakt has none. [kind]: movies or shows.
 */
@Composable
fun storyIn(kind: String?, imdb: String?, fallback: String?): String? {
    val ctx = LocalContext.current
    val lang = LangMode.storyLang
    val story by produceState<String?>(null, kind, imdb, lang) {
        value = null
        if (lang != null && kind != null && imdb != null) value = withContext(Dispatchers.IO) {
            runCatching { TraktApi.overviewIn(TraktAccount.clientId(ctx), kind, imdb, lang) }.getOrNull()
        }
    }
    return story ?: fallback
}

/** Logo (or title), details and story of the focused title, sliding in as it changes. */
@Composable
fun SpotlightInfo(plex: PlexViewModel, modifier: Modifier = Modifier, onPlay: ((HubTitle) -> Unit)? = null, onInfo: ((HubTitle) -> Unit)? = null) {
    var shown by remember { mutableStateOf(Spotlight.title) }
    LaunchedEffect(Spotlight.title) { delay(260); shown = Spotlight.title }
    AnimatedContent(shown, transitionSpec = { (fadeIn(tween(450)) + slideInVertically(tween(450)) { it / 12 }) togetherWith fadeOut(tween(200)) },
        label = "spot", modifier = modifier) { t ->
        if (t == null) Box(Modifier.fillMaxWidth()) else Column(Modifier.fillMaxWidth(0.46f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val logo = rememberSpotArt(plex, t).second
            // The title in big letters until (and unless) its logo arrives.
            var logoShown by remember(logo) { mutableStateOf(false) }
            Box(Modifier.height(72.dp), contentAlignment = Alignment.CenterStart) {
                if (!logoShown) Text(t.title, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (logo != null) TitleLogo(logo, t.title, Modifier.height(72.dp).fillMaxWidth()) { logoShown = true }
            }
            val i = t.item
            val kind = when (i?.type) { "movie" -> "movies"; "show" -> "shows"; null -> t.traktId?.let { if (it.isShow) "shows" else "movies" }; else -> null }
            val story = storyIn(kind, imdbOf(t), t.overview ?: i?.summary)
            // One line of details: score, year, running time, age rating, 4K, kind, genres.
            val year = i?.year?.takeIf { it > 0 }?.toString() ?: t.subtitle.takeIf { Regex("\\d{4}").matches(it) }
            val mins = t.minutes()
            val length = when {
                t.isShow() -> i?.leafCount?.takeIf { it > 0 }?.let { "$it episodes" }
                mins >= 60 -> "${mins / 60}h ${mins % 60}m"
                mins > 0 -> "${mins}m"
                else -> null
            }
            val cert = i?.contentRating?.takeIf { it.isNotBlank() } ?: t.facts.cert
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (t.item != null) Text("IN YOUR LIBRARY", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                    color = Color(0xFFBDBDBD))
                t.score().takeIf { it > 0 }?.let { r ->
                    Text("★ " + String.format(java.util.Locale.US, "%.1f", r), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
                        color = Color(0xFF0A0A0A), modifier = Modifier.clip(RoundedCornerShape(3.dp)).background(Color.White).padding(horizontal = 6.dp, vertical = 1.dp))
                }
                listOfNotNull(year, length).forEach { Text(it, style = MaterialTheme.typography.titleSmall, color = Color(0xFFE6E6E6)) }
                listOfNotNull(cert, i?.resolution?.takeIf { i.is4k }?.let { "4K" }, if (t.isShow()) "Series" else "Film").forEach {
                    Text(it, style = MaterialTheme.typography.labelMedium, color = Color(0xFFE6E6E6),
                        modifier = Modifier.border(1.dp, Color(0x99FFFFFF), RoundedCornerShape(3.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
                }
                t.genreList().take(3).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                    Text(it, style = MaterialTheme.typography.titleSmall, color = Color(0xFFBDBDBD), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (t.progress > 0f) Box(Modifier.width(220.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x55FFFFFF))) {
                Box(Modifier.fillMaxWidth(t.progress).fillMaxHeight().background(Color.White))
            }
            story?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFE8E8E8), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            // Play and More info, like the big streaming apps' billboard. Titles not known to be on Plex are looked
            // up on the server when pressed (its page or the info page when it isn't there).
            if (onPlay != null || onInfo != null) Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val canPlay = onPlay != null
                if (canPlay) HeroButton("▶   Play", Color.White, Color(0xFF0A0A0A)) { onPlay?.invoke(t) }
                if (onInfo != null) HeroButton("ⓘ   More info", if (canPlay) Color(0x996D6D6E) else Color.White,
                    if (canPlay) Color.White else Color(0xFF0A0A0A)) { onInfo(t) }
            }
        }
    }
}

/** A title's logo. Mostly black ones, made for light backgrounds, are drawn in white so they can be read on the dark page. */
@Composable
fun TitleLogo(url: String, title: String, modifier: Modifier = Modifier, alignment: Alignment = Alignment.CenterStart, onShown: () -> Unit = {}) {
    val ctx = LocalContext.current
    // Not a hardware bitmap: its pixels have to be readable to tell how dark it is.
    val request = remember(url) { coil.request.ImageRequest.Builder(ctx).data(url).allowHardware(false).build() }
    var dark by remember(url) { mutableStateOf(false) }
    AsyncImage(model = request, contentDescription = title, contentScale = ContentScale.Fit, alignment = alignment,
        colorFilter = if (dark) androidx.compose.ui.graphics.ColorFilter.tint(Color.White) else null,
        onSuccess = { dark = runCatching { isDarkLogo(it.result.drawable) }.getOrDefault(false); onShown() }, modifier = modifier)
}

/** Mostly black lettering with next to no light parts. Logos that fill their box are left alone (they'd turn into a white block). */
internal fun isDarkLogo(d: android.graphics.drawable.Drawable): Boolean {
    val w = 64; val h = 24
    val px = IntArray(w * h)
    d.toBitmap(w, h).getPixels(px, 0, w, 0, 0, w, h)
    var solid = 0; var black = 0; var light = 0
    px.forEach { c ->
        if (c ushr 24 > 128) {
            solid++
            val lum = (299 * (c shr 16 and 255) + 587 * (c shr 8 and 255) + 114 * (c and 255)) / 1000
            if (lum < 60) black++ else if (lum > 160) light++
        }
    }
    return solid > 0 && solid < px.size * 0.65f && black > solid * 0.4f && light < solid * 0.15f
}

@Composable
fun HeroButton(label: String, bg: Color, ink: Color, onClick: () -> Unit) {
    val shape = RoundedCornerShape(4.dp)
    Box(Modifier.focusRing(shape, 1.04f).clip(shape).background(bg).clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center) {
        Text(label, color = ink, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.titleSmall)
    }
}
