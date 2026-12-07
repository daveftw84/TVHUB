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
    override val scrollAnimationSpec: AnimationSpec<Float> = spring(dampingRatio = 1f, stiffness = 420f)
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val pivot = containerSize * 0.04f
        val d = offset - pivot
        return if (kotlin.math.abs(d) < 2f) 0f else d
    }
}

/**
 * The TV default for every other screen: scroll only when the focused item gets near an edge, then keep 18% of
 * room around it (so you can see what's next), with the same smooth spring.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
val TvScroll = object : BringIntoViewSpec {
    override val scrollAnimationSpec: AnimationSpec<Float> = spring(dampingRatio = 1f, stiffness = 480f)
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

fun spotBackdrop(plex: PlexViewModel, t: HubTitle): String? =
    t.item?.let { plex.backdrop(it) } ?: imdbOf(t)?.let { Cinemeta.background(it) } ?: t.poster

/** The backdrop layer: fills the screen behind Home, fading between titles, darkened toward the rows and the left. */
@Composable
fun SpotlightBackdrop(plex: PlexViewModel, modifier: Modifier = Modifier) {
    val bg = MaterialTheme.colorScheme.background
    // Wait a moment on a card before swapping the picture, so fast scrolling stays calm.
    var shown by remember { mutableStateOf(Spotlight.title) }
    LaunchedEffect(Spotlight.title) { delay(260); shown = Spotlight.title }
    Box(modifier.fillMaxSize().background(bg)) {
        Crossfade(shown, animationSpec = tween(700), label = "backdrop",
            modifier = Modifier.align(Alignment.TopEnd).fillMaxWidth(0.72f).fillMaxHeight(0.68f)) { t ->
            // The wide picture, or the poster when a title has none (new releases often don't yet).
            val wide = t?.let { spotBackdrop(plex, it) }
            var bad by remember(wide) { mutableStateOf(false) }
            val url = if (bad) t?.poster else wide ?: t?.poster
            if (url != null) AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop, onError = { if (url == wide) bad = true },
                modifier = Modifier.fillMaxSize())
        }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to bg, 0.30f to bg.copy(alpha = 0.92f), 0.55f to bg.copy(alpha = 0.35f), 1f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.42f to bg.copy(alpha = 0.25f), 0.66f to bg.copy(alpha = 0.95f), 1f to bg)))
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
fun SpotlightInfo(plex: PlexViewModel, modifier: Modifier = Modifier) {
    var shown by remember { mutableStateOf(Spotlight.title) }
    LaunchedEffect(Spotlight.title) { delay(260); shown = Spotlight.title }
    AnimatedContent(shown, transitionSpec = { (fadeIn(tween(450)) + slideInVertically(tween(450)) { it / 12 }) togetherWith fadeOut(tween(200)) },
        label = "spot", modifier = modifier) { t ->
        if (t == null) Box(Modifier.fillMaxWidth()) else Column(Modifier.fillMaxWidth(0.46f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val logo = t.item?.clearLogo?.let { plex.image(it, 800, 300) } ?: imdbOf(t)?.let { Cinemeta.logo(it) }
            // The title in big letters until (and unless) its logo arrives.
            var logoShown by remember(logo) { mutableStateOf(false) }
            Box(Modifier.heightIn(min = 72.dp), contentAlignment = Alignment.CenterStart) {
                if (!logoShown) Text(t.title, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (logo != null) AsyncImage(model = logo, contentDescription = t.title, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart,
                    onSuccess = { logoShown = true }, modifier = Modifier.height(96.dp).fillMaxWidth())
            }
            val i = t.item
            val kind = when (i?.type) { "movie" -> "movies"; "show" -> "shows"; null -> t.traktId?.let { if (it.isShow) "shows" else "movies" }; else -> null }
            val story = storyIn(kind, imdbOf(t), t.overview ?: i?.summary)
            val meta = listOfNotNull(
                i?.year?.takeIf { it > 0 }?.toString(),
                i?.contentRating?.takeIf { it.isNotBlank() },
                i?.duration?.takeIf { it > 0 && i.type == "movie" }?.let { d -> "${d / 3_600_000}h ${(d / 60_000) % 60}m" },
                i?.leafCount?.takeIf { it > 0 && i.type == "show" }?.let { "$it episodes" },
                i?.rating?.takeIf { it > 0 }?.let { "★ " + String.format(java.util.Locale.US, "%.1f", it) },
                i?.resolution?.takeIf { i.is4k }?.let { "4K" },
                i?.genres?.take(3)?.joinToString(" · ")?.ifEmpty { null },
            ).ifEmpty { listOfNotNull(t.subtitle.ifEmpty { null }) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (t.item != null) Text("IN YOUR LIBRARY", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = Color.White,
                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xFFE50914)).padding(horizontal = 6.dp, vertical = 2.dp))
                Text(meta.joinToString("  •  "), style = MaterialTheme.typography.titleSmall, color = Color(0xFFDDDDDD), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (t.progress > 0f) Box(Modifier.width(220.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x55FFFFFF))) {
                Box(Modifier.fillMaxWidth(t.progress).fillMaxHeight().background(Color(0xFFE50914)))
            }
            story?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodyLarge, color = Color(0xFFE8E8E8), maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
