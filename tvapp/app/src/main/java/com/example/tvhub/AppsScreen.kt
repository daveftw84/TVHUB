package com.example.tvhub

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The "All apps" / "Games on this device" screen: every app installed, with search, favorites, hiding and game marking. */
object AppsUi {
    /** null = closed, "all" = every app, "games" = games only. */
    var open by mutableStateOf<String?>(null)
}

private val tileShape = RoundedCornerShape(12.dp)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AppTile(e: AppLauncher.Entry, width: androidx.compose.ui.unit.Dp, onMenu: (AppLauncher.Entry) -> Unit) {
    val ctx = LocalContext.current
    var icon by remember(e.pkg) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(e.pkg) { icon = withContext(Dispatchers.IO) { AppLauncher.icon(ctx, e.pkg) } }
    Column(Modifier.width(width)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).focusRing(tileShape, 1.06f).clip(tileShape).background(Color(0xFF2A2A30))
            .combinedClickable(onClick = { AppLauncher.open(ctx, e.pkg) }, onLongClick = { onMenu(e) }), contentAlignment = Alignment.Center) {
            icon?.let { Image(it, e.label, Modifier.fillMaxSize().padding(if (it.width > it.height * 1.3f) 0.dp else 14.dp)) }
                ?: Text(e.label, textAlign = TextAlign.Center, modifier = Modifier.padding(6.dp))
            if (AppLauncher.fav(e.pkg)) Text("★", color = Color(0xFFFFD54F), modifier = Modifier.align(Alignment.TopEnd).padding(4.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(e.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            TextButton(onClick = { onMenu(e) }, contentPadding = PaddingValues(0.dp), modifier = Modifier.size(28.dp).focusRing(ButtonShape)) { Text("⋮") }
        }
    }
}

/** Options for one app: open, favorite, hide, game or not, app info, uninstall. */
@Composable
fun AppMenu(e: AppLauncher.Entry, onDone: () -> Unit) {
    val ctx = LocalContext.current
    AlertDialog(onDismissRequest = onDone, title = { Text(e.label) },
        text = {
            Column {
                Text(e.pkg + if (e.game) " · game" else "", style = MaterialTheme.typography.bodySmall)
                listOf(
                    "Open" to { AppLauncher.open(ctx, e.pkg) },
                    (if (AppLauncher.fav(e.pkg)) "Remove from favorites" else "★ Add to favorites (shown first)") to { AppLauncher.toggleFav(e.pkg) },
                    (if (e.game) "Not a game (take it out of Games)" else "🎮 This is a game (show it in Games)") to { AppLauncher.setGame(e.pkg, !e.game) },
                    (if (AppLauncher.hidden(e.pkg)) "Show it again" else "Hide this app") to { AppLauncher.toggleHidden(e.pkg) },
                    "App info (storage, permissions, force stop)" to { AppLauncher.info(ctx, e.pkg); Unit },
                ).plus(if (!e.system) listOf("Uninstall" to { AppLauncher.uninstall(ctx, e.pkg); Unit }) else emptyList()).forEach { (t, act) ->
                    TextButton(onClick = { act(); onDone() }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) { Text(t, modifier = Modifier.fillMaxWidth()) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") } })
}

@Composable
fun AllAppsScreen(gamesOnly: Boolean, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val tv = rememberIsTv()
    androidx.activity.compose.BackHandler { onClose() }
    var all by remember { mutableStateOf<List<AppLauncher.Entry>?>(null) }
    var filter by remember { mutableStateOf(if (gamesOnly) "Games" else "All") }
    var q by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf<AppLauncher.Entry?>(null) }
    LaunchedEffect(AppLauncher.changed, Opt.version) { all = withContext(Dispatchers.IO) { AppLauncher.all(ctx) } }
    val shown = all.orEmpty().filter { e ->
        val hid = AppLauncher.hidden(e.pkg)
        when (filter) { "Hidden" -> hid; "Games" -> e.game && !hid; "TV apps" -> e.tvApp && !hid; "Favorites" -> AppLauncher.fav(e.pkg) && !hid; "New" -> !hid; else -> !hid } &&
            (q.isBlank() || e.label.contains(q, true) || e.pkg.contains(q, true))
    }.let { l -> if (filter == "New") l.sortedByDescending { it.installed } else l.sortedWith(compareByDescending<AppLauncher.Entry> { AppLauncher.fav(it.pkg) }.thenBy { it.label.lowercase() }) }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (gamesOnly) "🎮 Games on this device" else "Apps", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { ScreenShare.panel = true }, modifier = Modifier.focusRing(ButtonShape)) { Text("📲 Share TV Hub") }
                Text("${shown.size}", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("✕") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(q, { q = it }, singleLine = true, label = { Text("Search apps") }, modifier = Modifier.width(if (tv) 320.dp else 200.dp))
                Spacer(Modifier.width(8.dp))
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(listOf("All", "Games", "TV apps", "Favorites", "New", "Hidden").size) { i ->
                        val f = listOf("All", "Games", "TV apps", "Favorites", "New", "Hidden")[i]
                        FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f) }, modifier = Modifier.focusRing(ButtonShape))
                    }
                }
            }
            Text(if (filter == "Games") "Games are found from what each app says it is, well-known game and emulator apps, and what you mark (⋮ or hold OK > This is a game)."
                else "Hold OK (or press ⋮) on an app to favorite, hide, mark as a game, see app info or uninstall.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
            when {
                all == null -> Text("Loading…")
                shown.isEmpty() -> Text(if (filter == "Games") "No games found. Mark any app as a game from All." else "Nothing here.")
                else -> LazyVerticalGrid(GridCells.Adaptive(if (tv) 180.dp else 130.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 40.dp)) {
                    items(shown.distinctBy { it.pkg }, key = { it.pkg }) { e -> AppTile(e, if (tv) 180.dp else 130.dp) { menu = it } }
                }
            }
        }
    }
    menu?.let { m -> AppMenu(m) { menu = null } }
}

/** A row of this device's games for the Games home. */
@Composable
fun DeviceGamesRow() {
    val ctx = LocalContext.current
    val tv = rememberIsTv()
    var games by remember { mutableStateOf<List<AppLauncher.Entry>>(emptyList()) }
    var menu by remember { mutableStateOf<AppLauncher.Entry?>(null) }
    LaunchedEffect(AppLauncher.changed, Opt.version) { games = withContext(Dispatchers.IO) { AppLauncher.games(ctx).distinctBy { it.pkg } } }   // an app with two launcher icons was listed twice
    Column {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("📱 Games on this device", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { AppsUi.open = "games" }, modifier = Modifier.focusRing(ButtonShape)) { Text("See all ›") }
        }
        if (games.isEmpty()) Text("No game apps found. Open See all › All and mark any app as a game.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
        androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(games.size, key = { games[it].pkg }) { i -> AppTile(games[i], if (tv) 180.dp else 130.dp) { menu = it } }
        }
    }
    menu?.let { m -> AppMenu(m) { menu = null } }
}
