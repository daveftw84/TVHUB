package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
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

/** The app's backdrop: deep navy with soft coloured glows (drawn once, light on slower TV boxes). */
fun Modifier.hubBackground(): Modifier = drawBehind {
    drawRect(Brush.verticalGradient(listOf(Color(0xFF0B1020), Color(0xFF0A0D18), Color(0xFF07080F))))
    val m = maxOf(size.width, size.height)
    drawRect(Brush.radialGradient(listOf(Color(0x553D5AFE), Color.Transparent), Offset(size.width * 0.12f, size.height * 0.05f), m * 0.55f))
    drawRect(Brush.radialGradient(listOf(Color(0x448E2DE2), Color.Transparent), Offset(size.width * 0.95f, size.height * 0.25f), m * 0.5f))
    drawRect(Brush.radialGradient(listOf(Color(0x3300BFA5), Color.Transparent), Offset(size.width * 0.55f, size.height * 1.05f), m * 0.6f))
}

data class SideItem(val label: String, val icon: ImageVector, val color: Color, val selected: Boolean, val onClick: () -> Unit)

/** TV side menu: a glass panel; each section has its colour, the focused one glows, the open one has a bar. */
@Composable
fun TvSideMenu(items: List<SideItem>, focus: androidx.compose.ui.focus.FocusRequester? = null, onFocused: (Boolean) -> Unit = {}) {
    Column(
        Modifier.fillMaxHeight().width(108.dp)
            .onFocusChanged { onFocused(it.hasFocus) }
            .background(if (Profiles.kids) Brush.verticalGradient(listOf(Color(0xFF3A1C8C), Color(0xFF1E4D9B), Color(0xFF0E3A5C)))
                else Brush.horizontalGradient(listOf(Color(0xF0080B16), Color(0xE6080B16))))
            // Scrolls with the remote, so every section (Settings at the bottom too) can be reached on any screen size.
            .verticalScroll(rememberScrollState())
            .padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Brush.linearGradient(listOf(Color(0xFF3D7BFF), Color(0xFF8E2DE2)))),
            contentAlignment = Alignment.Center) { Text("▶", color = Color.White, fontSize = 18.sp) }
        Spacer(Modifier.height(10.dp))
        // Back on the remote lands on the section that's open (or the first one).
        val target = items.indexOfFirst { it.selected }.let { if (it < 0) 0 else it }
        items.forEachIndexed { i, it -> SideMenuItem(it, if (i == target) focus else null) }
    }
}

@Composable
private fun SideMenuItem(item: SideItem, focus: androidx.compose.ui.focus.FocusRequester? = null) {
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
            Box(Modifier.size(if (Profiles.kids) 42.dp else 34.dp).clip(RoundedCornerShape(if (Profiles.kids) 21.dp else 11.dp)).background(item.color.copy(alpha = if (item.selected || focused) 1f else 0.22f)),
                contentAlignment = Alignment.Center) {
                Icon(item.icon, contentDescription = item.label, tint = if (item.selected || focused) Color.White else item.color, modifier = Modifier.size(20.dp))
            }
            Text(item.label, color = if (item.selected || focused || Profiles.kids) Color.White else Color(0xFFB0B6C3), fontSize = if (Profiles.kids) 13.sp else 11.sp,
                fontWeight = if (item.selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1, modifier = Modifier.padding(top = 4.dp))
        }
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
