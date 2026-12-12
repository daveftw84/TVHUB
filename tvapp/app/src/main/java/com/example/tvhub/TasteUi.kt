package com.example.tvhub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

/**
 * "Pick 3 you like": a grid of well-known posters; picking three or more makes recommendations personal from day one.
 * [columns] posters per row. [onSaved] runs after the picks are saved.
 */
@Composable
fun TastePicker(vm: PlexViewModel, columns: Int, onSaved: () -> Unit) {
    var grid by remember { mutableStateOf<List<Taste.Seed>?>(null) }
    val chosen = remember { mutableStateListOf<Taste.Seed>().apply { addAll(Taste.seeds()) } }
    LaunchedEffect(Unit) {
        val g = vm.tasteGrid()
        // Earlier picks stay on the grid, first.
        grid = (chosen.toList() + g).distinctBy { (if (it.show) "tv" else "m") + (it.tmdb ?: it.imdb ?: it.title) }
    }
    val g = grid
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when {
            g == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp); Spacer(Modifier.width(12.dp)); Text(Ui.tr("Loading titles…"), color = Color.White)
            }
            g.isEmpty() -> Text(Ui.tr("Sign in to Plex or add a free TMDB key (Requests & ratings) to pick titles."), color = Color(0xFFAAAAAA))
            else -> g.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { s ->
                        val on = chosen.any { it.title == s.title && it.show == s.show }
                        val shape = RoundedCornerShape(10.dp)
                        Box(Modifier.weight(1f).aspectRatio(2f / 3f).focusRing(shape, 1.05f).clip(shape)
                            .then(if (on) Modifier.border(3.dp, Color.White, shape) else Modifier)
                            .clickable { if (on) chosen.removeAll { it.title == s.title && it.show == s.show } else chosen += s }) {
                            AsyncImage(model = s.poster, contentDescription = s.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            if (on) Box(Modifier.fillMaxSize().background(Color(0x66000000)), contentAlignment = Alignment.Center) {
                                Text("✓", color = Color.White, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                            }
                            if (s.onPlex && Tmdb.configured) Text(Ui.tr("On Plex"), color = Color.Black, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFFE5A00D)).padding(horizontal = 5.dp, vertical = 1.dp))
                        }
                    }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        val n = chosen.size
        Button(onClick = { vm.saveTaste(chosen.toList()); onSaved() }, enabled = n >= 3,
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53950)),
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp).focusRing(ButtonShape)) {
            Text(when (n) { 0 -> Ui.tr("Pick 3 to continue"); 1 -> Ui.tr("Pick 2 more"); 2 -> Ui.tr("Pick 1 more"); else -> Ui.tr("Continue with {0} picks", n) })
        }
    }
}

/** The picker on its own page (Movies / TV Shows › "Pick titles you like"). */
@Composable
fun TasteScreen(vm: PlexViewModel, onClose: () -> Unit) {
    BackHandler { onClose() }
    val tv = rememberIsTv()
    Column(Modifier.fillMaxSize().background(Color(0xFF0B0B0D)).verticalScroll(rememberScrollState())
        .padding(horizontal = if (tv) 64.dp else 16.dp, vertical = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(Ui.tr("Pick 3 or more you like"), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text(Ui.tr("Close"), color = Color(0xFFAAAAAA)) }
        }
        Text(Ui.tr("They shape your rows straight away: Top picks for you, and Because you picked… Signed in to Trakt, they're rated there too."),
            color = Color(0xFFAAAAAA), textAlign = TextAlign.Start, modifier = Modifier.padding(top = 6.dp, bottom = 16.dp))
        if (TraktAccount.signedIn && !vm.couchMoneyFound)
            Text(Ui.tr("Tip: connect CouchMoney (couchmoney.tv) to your Trakt account once. It turns your picks and ratings into recommendation lists that update by themselves, and TV Hub shows them as rows."),
                color = Color(0xFF9FD3FF), modifier = Modifier.padding(bottom = 14.dp))
        TastePicker(vm, if (tv) 7 else 3, onClose)
    }
}
