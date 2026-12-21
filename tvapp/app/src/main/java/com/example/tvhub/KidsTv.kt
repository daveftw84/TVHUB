package com.example.tvhub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Kids Mode TV: a picture-first guide (big cards with the channel's logo, the show's picture and a progress bar, so
 * kids who can't read yet still know what's on), and a YouTube Kids hub of approved channels grouped by channel and
 * topic. Channels showing something above the kids' age are hidden until a kid-rated show starts again.
 */
object KidsTv {
    /** Settings › Kid Mode: let kids search YouTube (strict filters, no Shorts). Off by default. */
    const val TUBE_SEARCH = "kids_tube_search"
    var guideOpen by mutableStateOf(false)
    var tubeOpen by mutableStateOf(false)

    enum class Filter(val label: String) { ALL("📺 All Channels"), FAVS("⭐ Favorites"), TOONS("🦸 Cartoons"), LEARN("🐾 Animals & Learning"), SPANISH("🌐 Spanish") }
    private val toons = Regex("(?i)cartoon|toon|nick|disney|boomerang|pop\\b|anime|animation|cbbc|citv|universal\\s*kids")
    private val learn = Regex("(?i)nat\\s*geo|animal|discovery|pbs|learn|science|baby|nature|planet|smithsonian|cbeebies|duck\\s*tv|sesame")
    private val spanish = Regex("(?i)\\b(es|esp|spanish|espa[nñ]ol|latino|latam|mx|méxico|mexico)\\b")
    fun matches(f: Filter, ch: Channel, favs: Set<String>): Boolean = when (f) {
        Filter.ALL -> true
        Filter.FAVS -> ch.key in favs
        Filter.TOONS -> toons.containsMatchIn(ch.name + " " + ch.group)
        Filter.LEARN -> learn.containsMatchIn(ch.name + " " + ch.group)
        Filter.SPANISH -> spanish.containsMatchIn(ch.name + " " + ch.group)
    }

    // Shipped picks so the hub isn't empty: found by name once and added (a grown-up can remove any in Settings › Kid Mode).
    val defaults = listOf("PBS KIDS", "Sesame Street", "Super Simple Songs", "National Geographic Kids", "SciShow Kids", "Cosmic Kids Yoga", "Disney Junior", "Nick Jr.")
    suspend fun seedDefaults() {
        if (Opt.bool("kids_tube_seeded", false) || Kids.tubeChannels.isNotEmpty()) return
        Opt.set("kids_tube_seeded", true)
        for (name in defaults) {
            val c = withContext(Dispatchers.IO) { runCatching { YouTube.search(name).second.firstOrNull { it.name.contains(name.substringBefore(' '), true) } }.getOrNull() } ?: continue
            if (!Kids.isApproved(c.url)) Kids.toggleTube(c)
        }
    }

    val topics = listOf(
        "🎵 Songs & Rhymes" to Regex("(?i)song|rhyme|sing|music|dance|abc|lullab"),
        "🔬 Science & Animals" to Regex("(?i)science|animal|nature|experiment|dinosaur|space|planet|ocean|bug|wild"),
        "📖 Stories" to Regex("(?i)story|stories|read|book|bedtime|tale"),
        "🦸 Cartoons" to Regex("(?i)cartoon|episode|full\\s*episode|animation|compilation|clip"),
    )

    // Kid-safe search: no Shorts, no live streams, nothing with grown-up words, and nothing longer than an hour.
    private val bad = Regex("(?i)\\b(horror|scary|creepy|kill\\w*|murder|blood\\w*|gore|sex\\w*|nsfw|18\\+|prank\\w*|challenge|swear\\w*|drunk|weapon|gun\\w*|fight\\w*|" +
        "elsagate|huggy|poppy\\s*playtime|skibidi|five\\s*nights|fnaf|siren\\s*head)\\b")
    fun searchOk(v: TubeVideo): Boolean = !v.isShort && !v.isLive && !bad.containsMatchIn(v.title + " " + v.channel) && (v.durationSec <= 0 || v.durationSec <= 3600)
}

/** The picture-first guide. OK plays the channel (screen time and bedtime still apply). */
@Composable
fun KidsGuideScreen(live: LiveViewModel, onWatch: (Channel) -> Unit, onClose: () -> Unit) {
    BackHandler { onClose() }
    var filter by remember { mutableStateOf(KidsTv.Filter.ALL) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); tick++ } }
    val fav = MyChannels.all.firstOrNull { it.id == "fav_" + AutoChannels.profileId() }
    val smart = MyChannels.all.firstOrNull { it.id == SmartChannels.kidsId() }
    val chans = remember(live.channels, filter, tick, live.favorites) {
        live.channels.distinctBy { it.key }.filter { Kids.isKidsChannel(it) && KidsTv.matches(filter, it, live.favorites) }.take(120)
    }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF3A1C8C), Color(0xFF1565C0))))) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("📺 " + Ui.tr("What's on TV"), color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
                Text("✕", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black, modifier = Modifier.focusRing(androidx.compose.foundation.shape.CircleShape)
                    .clip(androidx.compose.foundation.shape.CircleShape).clickable { onClose() }.padding(horizontal = 14.dp, vertical = 4.dp))
            }
            LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(KidsTv.Filter.entries.toList()) { f -> PillChip(Ui.tr(f.label), filter == f) { filter = f } }
            }
            LazyColumn(contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // Their own channels always first: their non-stop TV, then their favorite shows.
                if (smart != null && "plex" in Kids.allowed && filter in setOf(KidsTv.Filter.ALL, KidsTv.Filter.FAVS)) item(key = "smart") {
                    Row(Modifier.fillMaxWidth().height(130.dp).focusRing(RoundedCornerShape(22.dp), 1.02f).clip(RoundedCornerShape(22.dp))
                        .background(Brush.horizontalGradient(listOf(Color(0xFF7C4DFF), Color(0xFFFF6BCB), Color(0xFFFFB347))))
                        .clickable { MyChannels.watchFromLive?.invoke(smart) }.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("✨", fontSize = 56.sp)
                        Text(smart.name, color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(start = 16.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (fav != null && "plex" in Kids.allowed && filter in setOf(KidsTv.Filter.ALL, KidsTv.Filter.FAVS)) item(key = "fav") {
                    Row(Modifier.fillMaxWidth().height(130.dp).focusRing(RoundedCornerShape(22.dp), 1.02f).clip(RoundedCornerShape(22.dp))
                        .background(Brush.horizontalGradient(listOf(Color(0xFFFF6B6B), Color(0xFFFFB347), Color(0xFFFFE066))))
                        .clickable { MyChannels.watchFromLive?.invoke(fav) }.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("⭐", fontSize = 56.sp)
                        Text(fav.name, color = Color(0xFF3A1C00), fontSize = 26.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(start = 16.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (chans.isEmpty()) item { Text(Ui.tr("No channels here right now. Try another button!"), color = Color.White, fontSize = 20.sp, modifier = Modifier.padding(20.dp)) }
                items(chans.distinctBy { it.key }, key = { it.key }) { ch -> KidsGuideCard(live, ch) { onWatch(ch) } }
            }
        }
    }
}

@Composable
private fun KidsGuideCard(live: LiveViewModel, ch: Channel, onClick: () -> Unit) {
    val now = System.currentTimeMillis()
    val (p, next) = live.nowNext(ch, now)
    val info by produceState<GuideMeta.Info?>(p?.let { GuideMeta.cachedInfo(it) }, p?.title) {
        val pp = p ?: return@produceState
        if (value == null && !GuideMeta.skip(pp)) value = withContext(Dispatchers.IO) { runCatching { GuideMeta.lookup(pp) }.getOrNull() }
    }
    val nextInfo = next?.let { GuideMeta.cachedInfo(it) }
    Row(Modifier.fillMaxWidth().height(150.dp).focusRing(RoundedCornerShape(22.dp), 1.02f).clip(RoundedCornerShape(22.dp))
        .background(Color(0x33FFFFFF)).clickable { onClick() }, verticalAlignment = Alignment.CenterVertically) {
        // Left: the channel's logo, big.
        Box(Modifier.width(150.dp).fillMaxHeight().background(Color(0x22FFFFFF)), contentAlignment = Alignment.Center) {
            if (ch.logo != null) AsyncImage(model = ch.logo, contentDescription = ch.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(14.dp))
            else Text(live.nameOf(ch).take(3), color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black)
        }
        // Middle: the show's picture with its title logo, and how far through it is.
        Box(Modifier.weight(1f).fillMaxHeight()) {
            (info?.backdrop ?: p?.icon ?: info?.poster)?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))))
            Column(Modifier.align(Alignment.BottomStart).padding(12.dp).fillMaxWidth()) {
                if (info?.logo != null) AsyncImage(model = info?.logo, contentDescription = p?.title, contentScale = ContentScale.Fit, modifier = Modifier.height(44.dp).widthIn(max = 260.dp))
                else Text(p?.title ?: live.nameOf(ch), color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (p != null && p.end > p.start) {
                    val f = ((now - p.start).toFloat() / (p.end - p.start)).coerceIn(0f, 1f)
                    Box(Modifier.padding(top = 8.dp).fillMaxWidth().height(10.dp).clip(RoundedCornerShape(50)).background(Color(0x55FFFFFF))) {
                        Box(Modifier.fillMaxWidth(f).fillMaxHeight().clip(RoundedCornerShape(50))
                            .background(Brush.horizontalGradient(listOf(Color(0xFFFFE066), Color(0xFFFF6B6B)))))
                    }
                }
            }
        }
        // Right: what's next, as a small picture.
        if (next != null) Column(Modifier.width(130.dp).fillMaxHeight().padding(8.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(Ui.tr("Up Next"), color = Color(0xCCFFFFFF), fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Box(Modifier.padding(top = 4.dp).fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(Color(0x33FFFFFF)), contentAlignment = Alignment.Center) {
                (nextInfo?.backdrop ?: next.icon ?: nextInfo?.poster)?.let { AsyncImage(model = it, contentDescription = next.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                    ?: Text(next.title, color = Color.White, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(4.dp))
            }
        }
    }
}

/** YouTube Kids: approved channels only, by channel and by topic. */
@Composable
fun KidsTubeHub(tube: YouTubeViewModel, onOpen: (TubeVideo) -> Unit, onClose: () -> Unit) {
    BackHandler { onClose() }
    LaunchedEffect(Unit) { KidsTv.seedDefaults(); tube.loadFeed() }
    val feed = tube.feed.filter { !it.isShort }
    val byTopic = remember(feed) { KidsTv.topics.map { (name, rx) -> name to feed.filter { rx.containsMatchIn(it.title) }.take(30) }.filter { it.second.size >= 3 } }
    val byChannel = remember(feed) { feed.groupBy { it.channel }.entries.sortedByDescending { it.value.size }.map { it.key to it.value.take(30) } }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFFD32F2F), Color(0xFF7B1FA2))))) {
        LazyColumn(contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                Row(Modifier.padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("▶️ " + Ui.tr("YouTube Kids"), color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
                    Text("✕", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Black, modifier = Modifier.focusRing(androidx.compose.foundation.shape.CircleShape)
                        .clip(androidx.compose.foundation.shape.CircleShape).clickable { onClose() }.padding(horizontal = 14.dp, vertical = 4.dp))
                }
            }
            if (feed.isEmpty()) item { Text(Ui.tr(if (Kids.activeTube.isEmpty()) "A grown-up can pick video channels in Settings > Kid Mode." else "Loading videos…"),
                color = Color.White, fontSize = 20.sp, modifier = Modifier.padding(24.dp)) }
            (byTopic.map { Ui.tr(it.first) to it.second } + byChannel).forEach { (name, vids) ->
                item(key = "t:$name") {
                    Column {
                        Text(name, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
                        LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(vids.distinctBy { name + it.url }, key = { name + it.url }) { v -> TubeCard(v, 240.dp) { onOpen(v) } }
                        }
                    }
                }
            }
        }
    }
}

/** A kids channel started showing something grown-up: it pauses and offers channels that are fine right now. */
@Composable
fun KidsBreakDialog(live: LiveViewModel, onClose: () -> Unit) {
    val safe = remember(live.channels) { live.channels.distinctBy { it.key }.filter { Kids.isKidsChannel(it) && it.key != live.current?.key }.take(8) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose) {
        Column(Modifier.clip(RoundedCornerShape(28.dp)).background(Brush.verticalGradient(listOf(Color(0xFF3A1C8C), Color(0xFF1565C0)))).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("🦉", fontSize = 64.sp)
            Text(Ui.tr("This channel is taking a break — pick another cartoon!"), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Black,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(safe.distinctBy { it.key }, key = { it.key }) { ch ->
                    Column(Modifier.width(150.dp).focusRing(RoundedCornerShape(18.dp), 1.08f).clip(RoundedCornerShape(18.dp)).background(Color(0x33FFFFFF))
                        .clickable { live.play(ch); onClose() }.padding(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(110.dp, 70.dp), contentAlignment = Alignment.Center) {
                            if (ch.logo != null) AsyncImage(model = ch.logo, contentDescription = ch.name, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                            else Text(live.nameOf(ch).take(3), color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Black)
                        }
                        Text(live.nowNext(ch).first?.title ?: live.nameOf(ch), color = Color.White, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
