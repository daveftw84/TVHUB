package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

private val KidColors = listOf(Color(0xFFFF6B6B), Color(0xFFFFB347), Color(0xFF4ECDC4), Color(0xFF6C5CE7), Color(0xFF00B894), Color(0xFFFD79A8))

/**
 * Kid mode's home: big friendly buttons and rows of cartoons on TV right now, kids movies and shows from
 * Plex (rated for their age), and videos from YouTube channels a grown-up approved.
 */
@Composable
fun KidsHome(
    live: LiveViewModel, plex: PlexViewModel, tube: YouTubeViewModel,
    onWatchChannel: (Channel) -> Unit, onOpenPlex: (PlexItem) -> Unit, onOpenTube: (TubeVideo) -> Unit, onGoTab: (String) -> Unit,
    onSwitchProfile: () -> Unit,
) {
    val tv = rememberIsTv()
    LaunchedEffect(plex.server, plex.libraries) { plex.loadKids() }
    LaunchedEffect(Unit) { if ("youtube" in Kids.allowed) tube.loadFeed() }
    val pad = if (tv) 40.dp else 16.dp
    LazyColumn(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF2D1B69), Color(0xFF1B3A6B), Color(0xFF0F2A44)))),
        contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = pad, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Hi${Profiles.active?.name?.let { ", $it" } ?: ""}! 👋", color = Color.White, fontSize = if (tv) 38.sp else 30.sp, fontWeight = FontWeight.Black,
                    modifier = Modifier.weight(1f))
                Text("🙂 Switch", color = Color.White, modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
                    .background(Color(0x33FFFFFF)).clickable(onClick = onSwitchProfile).padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
        // Big buttons for what they're allowed to use.
        item {
            val tiles = listOfNotNull(
                Triple("📺", "Cartoons on TV", "LIVE").takeIf { "live" in Kids.allowed },
                Triple("🎬", "Movies & Shows", "LIBRARY").takeIf { "plex" in Kids.allowed },
                Triple("▶️", "Videos", "YOUTUBE").takeIf { "youtube" in Kids.allowed },
                Triple("🎮", "Games", "GAMES").takeIf { "games" in Kids.allowed },
                Triple("🎵", "Music", "MUSIC").takeIf { "music" in Kids.allowed },
                Triple("📚", "Story Time", "AI:story").takeIf { KidsAi.available },
                Triple("🦉", "Ask me anything", "AI:ask").takeIf { KidsAi.available },
            )
            LazyRow(contentPadding = PaddingValues(horizontal = pad), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(tiles.size) { i ->
                    val (icon, label, tab) = tiles[i]
                    Column(Modifier.size(if (tv) 190.dp else 140.dp, if (tv) 150.dp else 120.dp).focusRing(RoundedCornerShape(24.dp), 1.1f)
                        .clip(RoundedCornerShape(24.dp)).background(KidColors[i % KidColors.size]).clickable { if (tab.startsWith("AI:")) KidsAi.open = tab.removePrefix("AI:") else onGoTab(tab) }.padding(12.dp),
                        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(icon, fontSize = if (tv) 54.sp else 42.sp)
                        Text(label, color = Color.White, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, fontSize = if (tv) 20.sp else 16.sp)
                    }
                }
            }
        }
        if ("live" in Kids.allowed) {
            // Channels named for kids first (PBS KIDS before the PBS stations).
            val chans = live.channels.distinctBy { it.key }.sortedByDescending { it.name.contains("kid", true) }.take(40)
            item {
                KidRow(if (Kids.focus.isNotEmpty()) "📺 ${Kids.focus} on TV right now" else "📺 On TV right now", pad) {
                    if (chans.isEmpty()) item { KidEmpty(if (live.allChannels.isEmpty()) "Loading channels…" else "No kids channels found in your playlist.") }
                    items(chans) { ch ->
                        val now = live.nowNext(ch).first
                        Column(Modifier.width(if (tv) 220.dp else 170.dp).focusRing(RoundedCornerShape(18.dp), 1.08f).clip(RoundedCornerShape(18.dp))
                            .background(Color(0x22FFFFFF)).clickable { onWatchChannel(ch) }.padding(10.dp)) {
                            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).background(Color.White), contentAlignment = Alignment.Center) {
                                if (ch.logo != null) AsyncImage(model = ch.logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(10.dp))
                                else Text(live.nameOf(ch), color = Color.Black, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                            }
                            Text(now?.title ?: live.nameOf(ch), color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        }
        if ("plex" in Kids.allowed) {
            val f = Kids.focus.takeIf { it.isNotEmpty() }?.let { "$it " } ?: ""
            item { KidRow("🍿 ${f}Cartoons & Shows", pad) { if (plex.kidsShows.isEmpty()) item { KidEmpty("No ${f}shows for this age on Plex yet.") }; items(plex.kidsShows.take(60)) { m -> KidPoster(plex.poster(m), m.displayTitle, tv) { onOpenPlex(m) } } } }
            item { KidRow("🎬 ${f}Movies", pad) { if (plex.kidsMovies.isEmpty()) item { KidEmpty("No ${f}movies for this age on Plex yet.") }; items(plex.kidsMovies.take(60)) { m -> KidPoster(plex.poster(m), m.displayTitle, tv) { onOpenPlex(m) } } } }
        }
        if ("youtube" in Kids.allowed) {
            item {
                KidRow("▶️ Videos", pad) {
                    if (tube.feed.isEmpty()) item { KidEmpty(if (Kids.activeTube.isEmpty()) "A grown-up can pick video channels in Settings > Kid Mode." else "Loading videos…") }
                    items(tube.feed.take(40)) { v -> TubeCard(v, if (tv) 260.dp else 200.dp) { onOpenTube(v) } }
                }
            }
        }
    }
}

@Composable
private fun KidRow(title: String, pad: androidx.compose.ui.unit.Dp, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column(Modifier.padding(top = 20.dp)) {
        Text(title, color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = pad))
        LazyRow(contentPadding = PaddingValues(horizontal = pad, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun KidEmpty(text: String) {
    Text(text, color = Color(0xCCFFFFFF), modifier = Modifier.padding(8.dp))
}

@Composable
private fun KidPoster(img: String?, title: String, tv: Boolean, onClick: () -> Unit) {
    val w = if (tv) 150.dp else 118.dp
    Column(Modifier.width(w)) {
        Box(Modifier.width(w).aspectRatio(2f / 3f).focusRing(RoundedCornerShape(18.dp), 1.1f).clip(RoundedCornerShape(18.dp))
            .background(Color(0x33FFFFFF)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            Text(title, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(6.dp))
            if (img != null) AsyncImage(model = img, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Text(title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
    }
}
