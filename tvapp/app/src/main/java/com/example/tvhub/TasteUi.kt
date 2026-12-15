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
private class TasteState(val chosen: androidx.compose.runtime.snapshots.SnapshotStateList<Taste.Seed>) {
    var grid by mutableStateOf<List<Taste.Seed>?>(null)
    var round by mutableStateOf(0)
    var loading by mutableStateOf(false)
    fun has(s: Taste.Seed) = chosen.any { it.title == s.title && it.show == s.show }
    fun toggle(s: Taste.Seed) { if (has(s)) chosen.removeAll { it.title == s.title && it.show == s.show } else chosen += s }
}

@Composable
private fun rememberTasteState(vm: PlexViewModel): TasteState {
    val st = remember { TasteState(mutableStateListOf<Taste.Seed>().apply { addAll(Taste.seeds()) }) }
    LaunchedEffect(st.round) {
        st.loading = true
        // "Show different titles": the titles on screen now are left out, so the new batch is all new.
        val shown = if (st.round == 0) emptySet() else st.grid.orEmpty().map { seedKey(it) }.toSet()
        val g = vm.tasteGrid(st.round, shown)
        // Your picks stay on the grid, first (checked), whatever batch is showing.
        st.grid = (st.chosen.toList() + g).distinctBy { seedKey(it) }
        st.loading = false
    }
    return st
}

private fun seedKey(s: Taste.Seed) = (if (s.show) "tv" else "m") + (s.tmdb ?: s.imdb ?: s.title)

/** "🔄 Show different titles": a fresh, just as varied batch; titles you've checked stay. */
@Composable
private fun RefreshPill(st: TasteState) {
    if (!Tmdb.configured) return
    TextButton(onClick = { if (!st.loading) st.round++ }, enabled = !st.loading,
        modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).background(Color(0x22FFFFFF))) {
        Text(if (st.loading && st.grid != null) Ui.tr("Loading…") else Ui.tr("🔄 Show different titles"), color = Color.White, style = MaterialTheme.typography.labelLarge)
    }
}

/** One poster: tap / OK selects it (white border and a check), again to unselect. */
@Composable
private fun TastePoster(s: Taste.Seed, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(modifier.aspectRatio(2f / 3f).focusRing(shape, 1.05f).clip(shape)
        .then(if (on) Modifier.border(3.dp, Color.White, shape) else Modifier).clickable(onClick = onClick)) {
        AsyncImage(model = s.poster, contentDescription = s.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        if (on) Box(Modifier.fillMaxSize().background(Color(0x66000000)), contentAlignment = Alignment.Center) {
            Text("✓", color = Color.White, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
        }
        if (s.onPlex && Tmdb.configured) Text(Ui.tr("On Plex"), color = Color.Black, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color(0xFFE5A00D)).padding(horizontal = 5.dp, vertical = 1.dp))
    }
}

@Composable
private fun TasteButton(vm: PlexViewModel, st: TasteState, onSaved: () -> Unit, modifier: Modifier = Modifier) {
    val n = st.chosen.size
    Button(onClick = { vm.saveTaste(st.chosen.toList()); onSaved() }, enabled = n >= 3,
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53950)),
        modifier = modifier.fillMaxWidth().focusRing(ButtonShape)) {
        Text(when (n) { 0 -> Ui.tr("Pick 3 to continue"); 1 -> Ui.tr("Pick 2 more"); 2 -> Ui.tr("Pick 1 more"); else -> Ui.tr("Continue with {0} picks", n.toString()) })
    }
}

/** The picker inside the setup wizard (the wizard page scrolls, so the grid is plain rows here). */
@Composable
fun TastePicker(vm: PlexViewModel, columns: Int, onSaved: () -> Unit) {
    val st = rememberTasteState(vm)
    val chosen = st.chosen
    val g = st.grid
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (g != null && g.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { RefreshPill(st) }
        when {
            g == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp); Spacer(Modifier.width(12.dp)); Text(Ui.tr("Loading titles…"), color = Color.White)
            }
            g.isEmpty() -> Text(Ui.tr("Sign in to Plex or add a free TMDB key (Requests & ratings) to pick titles."), color = Color(0xFFAAAAAA))
            else -> g.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { sd -> TastePoster(sd, st.has(sd), Modifier.weight(1f)) { st.toggle(sd) } }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        TasteButton(vm, st, onSaved, Modifier.padding(top = 6.dp))
    }
}

/**
 * The picker on its own page (❤ in Movies / TV Shows, Settings › AI › Pick 3 again): "[Name], select 3 you like.",
 * a scrolling grid that works with touch and the remote, and the button stuck to the bottom.
 */
@Composable
fun TasteScreen(vm: PlexViewModel, onClose: () -> Unit) {
    BackHandler { onClose() }
    val tv = rememberIsTv()
    val st = rememberTasteState(vm)
    val name = Profiles.active?.name?.takeIf { it.isNotBlank() }
    Column(Modifier.fillMaxSize().background(Color(0xFF0B0B0D))) {
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(if (tv) 7 else 3),
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = if (tv) 64.dp else 16.dp, vertical = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(bottom = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (name != null) Ui.tr("{0}, select 3 or more you like.", name) else Ui.tr("Select 3 or more you like."),
                            style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f))
                        TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text(Ui.tr("Close"), color = Color(0xFFAAAAAA)) }
                    }
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(Ui.tr("This helps us find TV shows and movies you'll love. Select the ones you like."),
                            color = Color(0xFFCCCCCC), textAlign = TextAlign.Start, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(12.dp))
                        RefreshPill(st)
                    }
                    if (TraktAccount.signedIn && !vm.couchMoneyFound)
                        Text(Ui.tr("Tip: connect CouchMoney (couchmoney.tv) to your Trakt account once. It turns your picks and ratings into recommendation lists that update by themselves, and TV Hub shows them as rows."),
                            color = Color(0xFF9FD3FF), modifier = Modifier.padding(top = 10.dp))
                }
            }
            val g = st.grid
            when {
                g == null -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp); Spacer(Modifier.width(12.dp)); Text(Ui.tr("Loading titles…"), color = Color.White)
                    }
                }
                g.isEmpty() -> item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                    Text(Ui.tr("Sign in to Plex or add a free TMDB key (Requests & ratings) to pick titles."), color = Color(0xFFAAAAAA))
                }
                else -> items(g.size) { i -> val sd = g[i]; TastePoster(sd, st.has(sd), Modifier.fillMaxWidth()) { st.toggle(sd) } }
            }
        }
        // Stays at the bottom while the grid scrolls.
        Box(Modifier.fillMaxWidth().background(Color(0xFF121214)).padding(horizontal = if (tv) 64.dp else 16.dp, vertical = 12.dp)) {
            TasteButton(vm, st, onClose)
        }
    }
}
