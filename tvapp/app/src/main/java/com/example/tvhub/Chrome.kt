package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The app's colours: near-black, white and greys, like the big streaming apps. The artwork brings the colour; the
 * menus stay out of its way. Kids profiles keep the bright, playful look.
 */
val HubColors = androidx.compose.material3.darkColorScheme(
    primary = Color(0xFFF2F2F2), onPrimary = Color(0xFF0A0A0A),
    primaryContainer = Color(0xFF2B2B2F), onPrimaryContainer = Color(0xFFF2F2F2),
    inversePrimary = Color(0xFF0A0A0A),
    secondary = Color(0xFFC4C4C8), onSecondary = Color(0xFF0A0A0A),
    secondaryContainer = Color(0xFF2B2B2F), onSecondaryContainer = Color(0xFFF2F2F2),
    tertiary = Color(0xFFC4C4C8), onTertiary = Color(0xFF0A0A0A),
    tertiaryContainer = Color(0xFF2B2B2F), onTertiaryContainer = Color(0xFFF2F2F2),
    background = Color(0xFF0B0B0C), onBackground = Color(0xFFF2F2F2),
    surface = Color(0xFF0B0B0C), onSurface = Color(0xFFF2F2F2),
    surfaceVariant = Color(0xFF232326), onSurfaceVariant = Color(0xFFA3A3A8),
    surfaceTint = Color(0xFF0B0B0C),
    outline = Color(0xFF4A4A4F), outlineVariant = Color(0xFF2B2B2F),
    surfaceBright = Color(0xFF2B2B2F), surfaceDim = Color(0xFF0B0B0C),
    surfaceContainerLowest = Color(0xFF0B0B0C), surfaceContainerLow = Color(0xFF141416),
    surfaceContainer = Color(0xFF18181B), surfaceContainerHigh = Color(0xFF1E1E21), surfaceContainerHighest = Color(0xFF26262A),
)

/** The app's backdrop: plain near-black (kids profiles: deep navy with soft coloured glows). */
fun Modifier.hubBackground(): Modifier = drawBehind {
    if (!Profiles.kids) { drawRect(Color(0xFF0B0B0C)); return@drawBehind }
    drawRect(Brush.verticalGradient(listOf(Color(0xFF0B1020), Color(0xFF0A0D18), Color(0xFF07080F))))
    val m = maxOf(size.width, size.height)
    drawRect(Brush.radialGradient(listOf(Color(0x553D5AFE), Color.Transparent), Offset(size.width * 0.12f, size.height * 0.05f), m * 0.55f))
    drawRect(Brush.radialGradient(listOf(Color(0x448E2DE2), Color.Transparent), Offset(size.width * 0.95f, size.height * 0.25f), m * 0.5f))
    drawRect(Brush.radialGradient(listOf(Color(0x3300BFA5), Color.Transparent), Offset(size.width * 0.55f, size.height * 1.05f), m * 0.6f))
}

data class SideItem(val label: String, val icon: ImageVector, val color: Color, val selected: Boolean, val onClick: () -> Unit)

/**
 * TV side menu, hidden until Back or Left at the screen's edge (App.kt), then sliding over the screen. Kids: a bright
 * panel with a colour per section. Everyone else: white icons and names on black; the focused one turns into a white
 * pill, the open section is bright with a thin bar.
 */
@Composable
fun TvSideMenu(items: List<SideItem>, focus: androidx.compose.ui.focus.FocusRequester? = null, onFocused: (Boolean) -> Unit = {}) {
    val kids = Profiles.kids
    Column(
        Modifier.fillMaxHeight().width(if (kids) 108.dp else 236.dp)
            .onFocusChanged { onFocused(it.hasFocus) }
            .background(if (kids) Brush.verticalGradient(listOf(Color(0xFF3A1C8C), Color(0xFF1E4D9B), Color(0xFF0E3A5C)))
                else Brush.horizontalGradient(listOf(Color.Transparent, Color.Transparent)))   // App.kt shades the screen behind it
            // Scrolls with the remote, so every section (Settings at the bottom too) can be reached on any screen size.
            .verticalScroll(rememberScrollState())
            .padding(vertical = 18.dp),
        horizontalAlignment = if (kids) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(if (kids) 4.dp else 2.dp),
    ) {
        if (kids) Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Brush.linearGradient(listOf(Color(0xFF3D7BFF), Color(0xFF8E2DE2)))),
            contentAlignment = Alignment.Center) { Text("▶", color = Color.White, fontSize = 18.sp) }
        else Text("TV HUB", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp, modifier = Modifier.padding(start = 30.dp))
        Spacer(Modifier.height(if (kids) 10.dp else 18.dp))
        // Back on the remote lands on the section that's open (or the first one).
        val target = items.indexOfFirst { it.selected }.let { if (it < 0) 0 else it }
        items.forEachIndexed { i, it ->
            if (kids) KidsMenuItem(it, if (i == target) focus else null) else SideMenuItem(it, if (i == target) focus else null)
        }
    }
}

@Composable
private fun SideMenuItem(item: SideItem, focus: androidx.compose.ui.focus.FocusRequester? = null) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(8.dp)
    val ink = when {
        focused -> Color(0xFF0A0A0A)
        item.selected -> Color.White
        else -> Color.White.copy(alpha = 0.6f)
    }
    Box(Modifier.fillMaxWidth()) {
        if (item.selected && !focused) Box(Modifier.align(Alignment.CenterStart).padding(start = 8.dp).width(3.dp).height(22.dp)
            .clip(RoundedCornerShape(2.dp)).background(Color.White))
        Row(
            Modifier.padding(horizontal = 16.dp).fillMaxWidth()
                .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .clip(shape)
                .background(if (focused) Color.White else Color.Transparent)
                .clickable(onClick = item.onClick)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(item.icon, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(16.dp))
            Text(item.label, color = ink, fontSize = 16.sp, fontWeight = if (item.selected || focused) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun KidsMenuItem(item: SideItem, focus: androidx.compose.ui.focus.FocusRequester? = null) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    Box(Modifier.width(96.dp)) {
        if (item.selected) Box(Modifier.align(Alignment.CenterStart).width(4.dp).height(34.dp).clip(RoundedCornerShape(2.dp)).background(item.color))
        Column(
            Modifier.align(Alignment.Center).width(84.dp).scale(if (focused) 1.06f else 1f)
                .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .clip(shape)
                .background(if (focused) Brush.verticalGradient(listOf(item.color.copy(alpha = 0.55f), item.color.copy(alpha = 0.25f)))
                    else Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent)))
                .clickable(onClick = item.onClick)
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(Modifier.size(42.dp).clip(RoundedCornerShape(21.dp)).background(item.color.copy(alpha = if (item.selected || focused) 1f else 0.22f)),
                contentAlignment = Alignment.Center) {
                Icon(item.icon, contentDescription = item.label, tint = if (item.selected || focused) Color.White else item.color, modifier = Modifier.size(20.dp))
            }
            Text(item.label, color = Color.White, fontSize = 13.sp,
                fontWeight = if (item.selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/**
 * The TV's top bar (everyone but kids profiles): the name on the left, the main sections as words, then search,
 * language, the profile and a More list for everything else. It sits over the top of the screen like the big streaming
 * apps; Up from the top of a screen, or Back, lands on it. The section you're in is bright and underlined; the one
 * the remote is on turns into a white pill.
 */
@Composable
fun TvTopBar(
    sections: List<SideItem>,
    more: List<SideItem>,
    onSearch: () -> Unit,
    focus: androidx.compose.ui.focus.FocusRequester,
    overArt: Boolean,
    onFocused: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onMyStuff: (() -> Unit)? = null,
) {
    var moreOpen by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().height(TopBarHeight)
            .onFocusChanged { onFocused(it.hasFocus || moreOpen) }
            // Over Home's big picture: a soft shade that fades out; elsewhere the page colour, so lists scroll under it cleanly.
            .background(if (overArt) Brush.verticalGradient(listOf(Color(0xCC000000), Color(0x00000000)))
                else Brush.verticalGradient(listOf(Color(0xFF0B0B0C), Color(0xFF0B0B0C))))
            .padding(horizontal = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("TV HUB", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp, maxLines = 1)
        Spacer(Modifier.width(14.dp))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val target = sections.indexOfFirst { it.selected }.let { if (it < 0) 0 else it }
            sections.forEachIndexed { i, it -> TopBarTab(it, if (i == target) focus else null) }
        }
        Spacer(Modifier.width(12.dp))
        TopBarIcon(HubIcons.Search, "Search", onClick = onSearch)
        // My Stuff: your watchlist, favourites, history and lists, one press away.
        if (onMyStuff != null) TopBarIcon(androidx.compose.material.icons.Icons.Default.Star, "My Stuff", onClick = onMyStuff)
        Box {
            TopBarIcon(androidx.compose.material.icons.Icons.Default.Menu, "More", onClick = { moreOpen = true })
            androidx.compose.material3.DropdownMenu(expanded = moreOpen, onDismissRequest = { moreOpen = false }) {
                more.forEach { m ->
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text(m.label, color = Color.White, fontWeight = if (m.selected) FontWeight.SemiBold else FontWeight.Normal) },
                        leadingIcon = { Icon(m.icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp)) },
                        onClick = { moreOpen = false; m.onClick() })
                }
            }
        }
        Profiles.active?.let { p ->
            Spacer(Modifier.width(6.dp))
            var f by remember { mutableStateOf(false) }
            Box(Modifier.onFocusChanged { f = it.isFocused }.clip(RoundedCornerShape(50))
                .border(2.dp, if (f) Color.White else Color.Transparent, RoundedCornerShape(50))
                .clickable { Profiles.pickerRequested = true }.padding(3.dp)) { ProfileAvatar(p, 30) }
        }
    }
}

val TopBarHeight = 60.dp

/** Set by a screen (Movies, TV Shows) while the remote is in its rows: the TV top bar slides away until you go back up. */
object TopBarAuto { var hide by androidx.compose.runtime.mutableStateOf(false) }

@Composable
private fun TopBarTab(item: SideItem, focus: androidx.compose.ui.focus.FocusRequester?) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    Column(
        Modifier.then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .clip(shape)
            .background(if (focused) Color.White else Color.Transparent)
            .clickable(onClick = item.onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(item.label, fontSize = 14.sp, maxLines = 1,
            color = when { focused -> Color(0xFF0A0A0A); item.selected -> Color.White; else -> Color.White.copy(alpha = 0.66f) },
            fontWeight = if (item.selected || focused) FontWeight.SemiBold else FontWeight.Medium)
        // The section you're in: a short white line under its name.
        Box(Modifier.padding(top = 3.dp).width(18.dp).height(2.dp).clip(RoundedCornerShape(1.dp))
            .background(if (item.selected && !focused) Color.White else Color.Transparent))
    }
}

@Composable
private fun TopBarIcon(icon: ImageVector, label: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(Modifier.onFocusChanged { focused = it.isFocused }.clip(RoundedCornerShape(50))
        .background(if (focused) Color.White else Color.Transparent).clickable(onClick = onClick).padding(9.dp),
        contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = label, tint = if (focused) Color(0xFF0A0A0A) else Color.White, modifier = Modifier.size(22.dp))
    }
}

/**
 * Players that fill the screen outside the usual sections (My Channels, sport mixes, recordings...) call [FullVideoOn]
 * so the TV side menu steps out of the way while they play.
 */
object FullVideo { var count by androidx.compose.runtime.mutableIntStateOf(0) }

@Composable
fun FullVideoOn() {
    androidx.compose.runtime.DisposableEffect(Unit) { FullVideo.count++; onDispose { FullVideo.count-- } }
}
