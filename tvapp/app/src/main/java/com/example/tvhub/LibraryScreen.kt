package com.example.tvhub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.blur
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun LibraryScreen(vm: PlexViewModel) {
    val tv = rememberIsTv()
    val playing = vm.playing
    val url = playing?.let { vm.streamUrl(it) }
    if (playing != null && url != null) {
        androidx.compose.runtime.key(playing.ratingKey) { PlexPlayerScreen(vm, playing, url) }
        return
    }

    BackHandler(enabled = vm.canGoBack) { vm.back() }

    Box(Modifier.fillMaxSize()) {
        when (val s = vm.state) {
            PlexState.SignedOut -> CenterColumn {
                // Straight to the code: one less step.
                LaunchedEffect(Unit) { vm.signIn() }
                Text("Getting your Plex sign-in code…", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(16.dp))
                Button(onClick = { vm.signIn() }, modifier = Modifier.focusRing(ButtonShape)) { Text("Get a new code") }
            }
            is PlexState.WaitingForCode -> CenterColumn {
                Text("Sign in to Plex", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    val qr = remember { SetupServer.qr("https://plex.tv/link") }
                    androidx.compose.foundation.Image(qr, contentDescription = "QR code for plex.tv/link", modifier = Modifier.size(180.dp).clip(RoundedCornerShape(10.dp)))
                    Column {
                        Text("1. Scan with your phone, or go to")
                        Text("plex.tv/link", style = MaterialTheme.typography.headlineMedium, color = Color(0xFFE5A00D), fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(10.dp))
                        Text("2. Enter this code")
                        Text(s.code, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Black, letterSpacing = androidx.compose.ui.unit.TextUnit(6f, androidx.compose.ui.unit.TextUnitType.Sp))
                        Text("This page continues by itself once you're in.", style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
                    }
                }
                if (!tv) {
                    Spacer(Modifier.height(12.dp))
                    val ctx = LocalContext.current
                    Button(onClick = {
                        val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("Plex code", s.code))
                        try { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://plex.tv/link"))) } catch (_: Exception) {}
                    }, modifier = Modifier.focusRing(ButtonShape)) { Text("Copy code & open Plex") }
                }
            }
            PlexState.Loading -> CenterColumn { Text("Connecting to your Plex server…") }
            is PlexState.Failed -> CenterColumn {
                Text(s.message)
                Spacer(Modifier.height(16.dp))
                Button(onClick = { vm.retry() }, modifier = Modifier.focusRing(ButtonShape)) {
                    Text("Try again")
                }
            }
            PlexState.Ready -> Browser(vm)
        }
    }
}

@Composable
private fun CenterColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content,
    )
}

// ---------------------------------------------------------------- Pages

@Composable
private fun Browser(vm: PlexViewModel) {
    val tv = rememberIsTv()
    when (val scr = vm.screen) {
        // The Library tab opens on your libraries (Home has Continue Watching and the Trakt rows).
        // Netflix-style home (Settings > Appearance > Library home can switch back to the simple list).
        PlexScreen.Home, PlexScreen.Libraries -> if (vm.section != null || Opt.str("lib_home_style", "netflix") == "netflix") NetflixHome(vm) else
            if (tv) {
                Column(Modifier.fillMaxSize()) {
                    TvTopBar(vm, onHome = false)
                    Notice(vm)
                    Box(Modifier.weight(1f).fillMaxWidth()) { LibrariesContent(vm) }
                }
            } else {
                TopLevel(vm, onHome = false) { LibrariesContent(vm) }
            }
        is PlexScreen.Library -> LibraryPage(vm, scr.lib)
        is PlexScreen.Grid -> Column(Modifier.fillMaxSize()) {
            TopBar(scr.title, vm.server?.name, onBack = { vm.back() }, onSearch = { vm.openSearch() })
            Notice(vm)
            PagedGrid(vm, Modifier.weight(1f))
        }
        is PlexScreen.Detail -> DetailScreen(vm, scr.item)
        PlexScreen.Search -> SearchPage(vm)
        PlexScreen.Trakt -> TraktHub(vm, onBack = { vm.back() }, onSearchPlex = { vm.openSearch() })
    }
}

/** Phone: Home and Libraries share a header with a Home / Libraries switch underneath. */
@Composable
private fun TopLevel(vm: PlexViewModel, onHome: Boolean, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        TopBar("TV Hub", vm.server?.name, onBack = null, onSearch = { vm.openSearch() })
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Chip("Libraries", true) { vm.goLibraries() }
            if (TraktAccount.signedIn) Chip("Trakt", false) { vm.openTrakt() }
        }
        Notice(vm)
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
    }
}

@Composable
private fun TopBar(title: String, subtitle: String?, onBack: (() -> Unit)?, onSearch: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            TextButton(onClick = onBack, modifier = Modifier.focusRing(ButtonShape)) {
                Text("←", style = MaterialTheme.typography.headlineSmall)
            }
        }
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onSearch != null) {
            IconButton(onClick = onSearch, modifier = Modifier.focusRing(CircleShape)) {
                Icon(Icons.Default.Search, contentDescription = "Search")
            }
        }
    }
}

@Composable
private fun Notice(vm: PlexViewModel) {
    vm.notice?.let {
        Text(
            it,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun Chip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
        modifier = modifier.focusRing(RoundedCornerShape(8.dp)),
    )
}

/** Tabs in a rounded dark pill, like the Plex library tabs. */
@Composable
private fun PillTabs(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        Modifier.clip(CircleShape).background(Color(0x33FFFFFF)).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.forEachIndexed { i, label ->
            Text(
                label,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier
                    .focusRing(CircleShape)
                    .clip(CircleShape)
                    .then(if (i == selected) Modifier.border(1.dp, Color(0x99FFFFFF), CircleShape) else Modifier)
                    .clickable { onSelect(i) }
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }
    }
}

// ---------------------------------------------------------------- TV home

@Composable
private fun TvClock(modifier: Modifier) {
    val fmt = remember { java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(15_000)
        }
    }
    Text(fmt.format(java.util.Date(now)), style = MaterialTheme.typography.titleMedium, modifier = modifier)
}

@Composable
private fun TvTopBar(vm: PlexViewModel, onHome: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, top = 10.dp, end = 120.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Chip("Libraries", true) { vm.goLibraries() }
        if (TraktAccount.signedIn) Chip("Trakt", false) { vm.openTrakt() }
        IconButton(onClick = { vm.openSearch() }, modifier = Modifier.focusRing(CircleShape)) {
            Icon(Icons.Default.Search, contentDescription = "Search")
        }
    }
}

private fun formatDate(iso: String?): String? {
    if (iso.isNullOrEmpty()) return null
    return try {
        val d = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(iso) ?: return null
        java.text.SimpleDateFormat("MMM d, yyyy", java.util.Locale.getDefault()).format(d)
    } catch (_: Exception) {
        null
    }
}

/** Title, episode name, date, length, rating and summary of whatever poster is focused. */
@Composable
private fun HeroInfo(media: PlexItem?, modifier: Modifier) {
    Column(modifier.padding(horizontal = 24.dp)) {
        if (media != null) {
            Text(
                media.displayTitle,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (media.type == "episode") {
                Text(
                    media.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val meta = listOfNotNull(
                if (media.type == "episode") "S${media.season} • E${media.index}" else null,
                formatDate(media.released) ?: media.year.takeIf { it > 0 }?.toString(),
                media.duration.takeIf { it > 0 }?.let { "${it / 60000}m" },
            ).joinToString("    ")
            Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (meta.isNotEmpty()) Text(meta, style = MaterialTheme.typography.bodyMedium)
                media.contentRating?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .padding(start = 12.dp)
                            .border(1.dp, Color(0xAAFFFFFF), RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            media.summary?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

/** TV home: a big backdrop that follows the focused poster, with the rows underneath. */
@Composable
private fun TvHome(vm: PlexViewModel) {
    var focused by remember { mutableStateOf<PlexItem?>(null) }
    val hero = focused ?: vm.homeRows.firstOrNull()?.items?.firstOrNull()
    val bg = MaterialTheme.colorScheme.background

    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().fillMaxHeight(0.7f)) {
            val art = hero?.let { vm.backdrop(it) }
            if (art != null) {
                AsyncImage(
                    model = art,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                Modifier.fillMaxSize()
                    .background(Brush.horizontalGradient(listOf(bg, bg.copy(alpha = 0.7f), Color.Transparent)))
            )
            Box(
                Modifier.fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, bg)))
            )
        }

        Column(Modifier.fillMaxSize()) {
            TvTopBar(vm, onHome = true)
            HeroInfo(hero, Modifier.fillMaxWidth(0.55f).height(150.dp))
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 16.dp)) {
                if (vm.homeRows.isEmpty()) {
                    item {
                        Text(
                            if (vm.homeLoading) "Loading…" else "Nothing to show yet. Open Libraries to browse.",
                            modifier = Modifier.padding(24.dp),
                        )
                    }
                }
                items(vm.homeRows) { row ->
                    TvMediaRow(vm, row, vm.server?.name, onFocused = { focused = it })
                }
                item {
                    OutlinedButton(
                        onClick = { vm.signOut() },
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).focusRing(ButtonShape),
                    ) { Text("Sign out of Plex") }
                }
            }
        }
    }
}

@Composable
private fun TvMediaRow(vm: PlexViewModel, row: HomeRow, subtitle: String?, onFocused: (PlexItem) -> Unit) {
    val isContinue = row.title.startsWith("Continue")
    Column {
        Row(Modifier.padding(start = 24.dp, top = 8.dp, bottom = 2.dp), verticalAlignment = Alignment.Bottom) {
            Text(row.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (subtitle != null) {
                Text(
                    "  ·  $subtitle",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(row.items) { entry ->
                MediaCard(vm, entry, Modifier.width(120.dp), onFocused = onFocused) {
                    // Continue Watching resumes right away; everything else opens its page.
                    if (isContinue && entry.playable) vm.play(entry) else vm.open(entry)
                }
            }
            row.seeAll?.let { path ->
                item { SeeAllCard(Modifier.width(120.dp)) { vm.openGrid(row.title, path) } }
            }
        }
    }
}

@Composable
private fun SeeAllCard(modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier
            .aspectRatio(2f / 3f)
            .focusRing(shape, 1.08f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text("See all ›", style = MaterialTheme.typography.bodyLarge)
    }
}

// ---------------------------------------------------------------- Phone home and Libraries

@Composable
private fun HomeContent(vm: PlexViewModel) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        if (vm.homeRows.isEmpty()) {
            item {
                Text(
                    if (vm.homeLoading) "Loading…" else "Nothing to show yet. Open Libraries to browse.",
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        items(vm.homeRows) { row -> MediaRow(vm, row, vm.server?.name) }
        item {
            Spacer(Modifier.height(16.dp))
            OutlinedButton(
                onClick = { vm.signOut() },
                modifier = Modifier.padding(horizontal = 16.dp).focusRing(ButtonShape),
            ) { Text("Sign out of Plex") }
        }
    }
}

@Composable
private fun LibrariesContent(vm: PlexViewModel) {
    if (vm.libraries.isEmpty()) {
        Text("No movie or TV libraries found on this server.", modifier = Modifier.padding(16.dp))
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(vm.libraries) { lib ->
            val shape = RoundedCornerShape(12.dp)
            Column(
                Modifier
                    .fillMaxWidth()
                    .focusRing(shape)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { vm.openLibrary(lib) }
                    .padding(20.dp)
            ) {
                Text(lib.title, style = MaterialTheme.typography.titleLarge)
                Text(
                    if (lib.type == "movie") "Movies" else "TV Shows",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------------------------------------------------------------- Library page

@Composable
private fun LibraryPage(vm: PlexViewModel, lib: PlexLibrary) {
    val tv = rememberIsTv()
    // Movies and TV libraries get the Trakt menus too.
    val tabs = LibTab.values().filter { it != LibTab.TRAKT || lib.type == "movie" || lib.type == "show" }
    Column(Modifier.fillMaxSize()) {
        // On TV the Back key goes up a level, so no back arrow is needed.
        if (!tv) TopBar(lib.title, vm.server?.name, onBack = { vm.back() }, onSearch = { vm.openSearch() })
        Row(
            Modifier.horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = if (tv) 12.dp else 4.dp),
        ) {
            PillTabs(tabs.map { it.label }, tabs.indexOf(vm.libTab)) { i -> vm.selectLibTab(tabs[i]) }
        }
        Notice(vm)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (vm.libTab) {
                LibTab.RECOMMENDED -> if (Opt.str("lib_home_style", "netflix") == "netflix") LibraryNetflix(vm, lib) else RecommendedTab(vm)
                LibTab.BROWSE -> BrowseTab(vm, lib)
                LibTab.COLLECTIONS -> CollectionsTab(vm)
                LibTab.CATEGORIES -> CategoriesTab(vm)
                LibTab.TRAKT -> TraktLibTab(vm, lib)
            }
        }
    }
}

@Composable
private fun RecommendedTab(vm: PlexViewModel) {
    val tv = rememberIsTv()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        if (vm.libHubs.isEmpty()) {
            item {
                Text(
                    if (vm.libLoading) "Loading…" else "Nothing recommended yet.",
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        items(vm.libHubs) { row ->
            if (tv) TvMediaRow(vm, row, null, onFocused = {}) else MediaRow(vm, row, null)
        }
    }
}

@Composable
private fun BrowseTab(vm: PlexViewModel, lib: PlexLibrary) {
    val tv = rememberIsTv()
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Chip("All", !vm.gridUnwatched) { vm.setUnwatched(false) }
            Chip("Unwatched", vm.gridUnwatched) { vm.setUnwatched(true) }
            Text("by", style = MaterialTheme.typography.bodyMedium)
            GridSort.values().forEach { sort -> Chip(sort.label, vm.gridSort == sort) { vm.setSort(sort) } }
            if (vm.gridTotalItems > 0) {
                Text(
                    "%,d items".format(vm.gridTotalItems),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(Modifier.weight(1f).fillMaxWidth()) {
            PagedGrid(vm, Modifier.weight(1f))
            // A–Z jump bar down the right edge (TV only, and only while sorted A–Z).
            if (tv && vm.gridSort == GridSort.TITLE && !vm.gridUnwatched && vm.letters.isNotEmpty()) {
                JumpBar(vm)
            }
        }
    }
}

@Composable
private fun JumpBar(vm: PlexViewModel) {
    LazyColumn(
        Modifier.width(44.dp).fillMaxHeight().padding(top = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        items(vm.letters) { letter ->
            val shape = RoundedCornerShape(6.dp)
            Text(
                letter.label,
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRing(shape)
                    .clip(shape)
                    .clickable { vm.jumpTo(letter.index) }
                    .padding(vertical = 3.dp),
            )
        }
    }
}

@Composable
private fun CollectionsTab(vm: PlexViewModel) {
    val tv = rememberIsTv()
    if (vm.libCollections.isEmpty()) {
        Text(
            if (vm.libLoading) "Loading…" else "No collections in this library.",
            modifier = Modifier.padding(16.dp),
        )
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(if (tv) 130.dp else 110.dp),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(vm.libCollections) { _, c ->
            MediaCard(vm, c, Modifier.fillMaxWidth()) { vm.open(c) }
        }
    }
}

private val tileColors = listOf(
    0xFF2E7D9A, 0xFF3B7A57, 0xFF9C3B5B, 0xFF8A5A2B,
    0xFF5B4B9A, 0xFF2F6F6A, 0xFF9A7B2E, 0xFF6A3B7A,
)

private fun tileColor(title: String): Color =
    Color(tileColors[(title.hashCode() and 0x7fffffff) % tileColors.size])

@Composable
private fun CategoriesTab(vm: PlexViewModel) {
    val tv = rememberIsTv()
    if (vm.libGenres.isEmpty()) {
        Text(
            if (vm.libLoading) "Loading…" else "No categories in this library.",
            modifier = Modifier.padding(16.dp),
        )
        return
    }
    LazyVerticalGrid(
        columns = if (tv) GridCells.Adaptive(190.dp) else GridCells.Fixed(2),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxSize(),
    ) {
        itemsIndexed(vm.libGenres) { _, g ->
            // Like Plezy: a picture from the genre under a coloured tint, with the name on top.
            val shape = RoundedCornerShape(12.dp)
            var art by remember(g.path) { mutableStateOf<String?>(null) }
            LaunchedEffect(g.path) { art = vm.genreArt(g.path) }
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(if (tv) 110.dp else 90.dp)
                    .focusRing(shape, if (tv) 1.05f else 1f)
                    .clip(shape)
                    .background(tileColor(g.title))
                    .clickable { vm.openGrid(g.title, g.path) },
                contentAlignment = Alignment.Center,
            ) {
                art?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                Box(Modifier.fillMaxSize().background(tileColor(g.title).copy(alpha = 0.72f)))
                Text(
                    g.title,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    modifier = Modifier.padding(8.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------- Search

@Composable
private fun SearchPage(vm: PlexViewModel) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        try {
            focus.requestFocus()
        } catch (_: Throwable) {
        }
    }
    Column(Modifier.fillMaxSize()) {
        TopBar(when (vm.searchKind) { "movie" -> "Search movies"; "show" -> "Search TV shows"; else -> "Search" }, vm.server?.name, onBack = { vm.back() }, onSearch = null)
        OutlinedTextField(
            value = vm.searchQuery,
            onValueChange = { vm.updateSearch(it) },
            singleLine = true,
            placeholder = { Text(when (vm.searchKind) { "movie" -> "Movie title or IMDb number"; "show" -> "Show or episode title"; else -> "Movies and shows" }) },
            trailingIcon = if (vm.searchQuery.isNotEmpty()) ({ Text("✕", Modifier.clickable { vm.updateSearch("") }.padding(12.dp)) }) else null,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { vm.searchEverywhere() }),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).focusRequester(focus),
        )
        vm.indexStatus?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        val q = vm.searchQuery.trim()
        val ctx = LocalContext.current
        val prefs = remember { AppPrefs(ctx) }
        var recents by remember { mutableStateOf(prefs.recentSearches("plex")) }
        if (q.length < 2 && recents.isNotEmpty()) {
            Text("Recent searches", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 16.dp, top = 8.dp))
            androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(recents.size) { i -> Chip(recents[i], false) { vm.updateSearch(recents[i]) } }
                item { Chip("Clear", false) { prefs.clearRecentSearches("plex"); recents = emptyList() } }
            }
        }
        when {
            q.length < 2 -> Text("Type at least two letters.", modifier = Modifier.padding(16.dp))
            vm.searching && vm.searchResults.isEmpty() -> Text("Searching…", modifier = Modifier.padding(16.dp))
            vm.searchResults.isEmpty() && vm.searchProblem == null ->
                Text("No results for \"$q\".", modifier = Modifier.padding(16.dp))
        }
        if (vm.searching && vm.searchResults.isNotEmpty()) {
            Text("Checking your server for more…", modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        vm.searchProblem?.let { problem ->
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(problem, modifier = Modifier.weight(1f))
                Chip("Try again", false) { vm.retrySearch() }
            }
        }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(110.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(vm.searchResults.distinctBy { it.ratingKey ?: (it.type + "|" + it.title + "|" + it.year) }, key = { it.ratingKey ?: (it.type + "|" + it.title + "|" + it.year) }) { result ->   // same-name titles not on Plex both stay
                MediaCard(vm, result, Modifier.fillMaxWidth()) {
                    prefs.addRecentSearch("plex", vm.searchQuery)
                    vm.openSearchResult(result)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Rows, grid, cards

@Composable
private fun RowHeader(title: String, subtitle: String?, onClick: (() -> Unit)?) {
    val shape = RoundedCornerShape(8.dp)
    val base = Modifier.padding(start = 12.dp, top = 14.dp, bottom = 6.dp, end = 12.dp).focusRing(shape).clip(shape)
    val clickable = if (onClick != null) base.clickable(onClick = onClick) else base
    Column(clickable.padding(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (onClick != null) Text("  ›", style = MaterialTheme.typography.titleMedium)
        }
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MediaRow(vm: PlexViewModel, row: HomeRow, subtitle: String?) {
    val seeAll: (() -> Unit)? = row.seeAll?.let { path -> { vm.openGrid(row.title, path) } }
    val isContinue = row.title.startsWith("Continue")
    Column {
        RowHeader(row.title, subtitle, seeAll)
        LazyRow(
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(row.items) { entry ->
                MediaCard(vm, entry, Modifier.width(112.dp)) {
                    // Continue Watching resumes right away; everything else opens its page.
                    if (isContinue && entry.playable) vm.play(entry) else vm.open(entry)
                }
            }
        }
    }
}

@Composable
private fun PagedGrid(vm: PlexViewModel, modifier: Modifier) {
    val tv = rememberIsTv()
    // Settings > Appearance: grid or list, density and spacing.
    val list = Opt.str("view_mode", "grid") == "list"
    val density = Opt.int("lib_density", 3).coerceIn(1, 5)
    val gap = when (Opt.str("grid_spacing", "normal")) { "tight" -> 4.dp; "spacious" -> 14.dp; else -> 8.dp }
    LazyVerticalGrid(
        state = vm.gridState,
        columns = if (list) GridCells.Fixed(1) else GridCells.Adaptive(((if (tv) 130 else 110) + (density - 3) * 22).dp),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalArrangement = Arrangement.spacedBy(gap),
        modifier = modifier.fillMaxWidth(),
    ) {
        itemsIndexed(vm.gridItems) { index, entry ->
            // Near the end of what's loaded? Fetch the next page.
            if (index >= vm.gridItems.size - 15) {
                LaunchedEffect(vm.gridItems.size) { vm.loadMore() }
            }
            if (list) ListRow(vm, entry) { vm.open(entry) }
            else MediaCard(vm, entry, Modifier.fillMaxWidth()) { vm.open(entry) }
        }
        if (vm.gridLoading) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text("Loading…", modifier = Modifier.padding(16.dp))
            }
        } else if (vm.gridItems.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text("Nothing here.", modifier = Modifier.padding(16.dp))
            }
        }
    }
}

@Composable
private fun MediaCard(
    vm: PlexViewModel,
    media: PlexItem,
    modifier: Modifier,
    onFocused: ((PlexItem) -> Unit)? = null,
    onClick: () -> Unit,
) {
    val tv = rememberIsTv()
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier
            .onFocusChanged { if (it.hasFocus) onFocused?.invoke(media) }
            .focusRing(shape, if (tv) 1.08f else 1f)
            .clip(shape)
            .clickable(onClick = onClick)
            .padding(4.dp)
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            val img = vm.poster(media)
            if (img != null) {
                AsyncImage(
                    model = img,
                    contentDescription = media.displayTitle,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Badges(media)
        }
        Text(
            media.displayTitle,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 6.dp),
        )
        media.displaySubtitle?.let {
            Text(
                it,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Bottom of the picture: a progress bar if partly watched, otherwise the rating.
 * Top corner: a tick for watched items, or the unwatched count for shows.
 */
@Composable
private fun BoxScope.Badges(media: PlexItem) {
    val inProgress = media.progress > 0f && media.progress < 0.97f
    if (inProgress) {
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .height(4.dp)
                .background(Color(0x99000000))
        ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(media.progress)
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
    } else if (media.ratings.isNotEmpty() && Opt.bool("card_ratings", true) && media.type != "episode") {
        // IMDb / Rotten Tomatoes / TMDB, like Plezy's cards.
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0xCC000000)).padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            media.ratings.take(3).forEach {
                Text(if (it.source == "imdb") "IMDb %.1f".format(it.value) else it.label, style = MaterialTheme.typography.labelSmall,
                    maxLines = 1, color = Color.White)
            }
        }
    } else if (media.rating > 0 && media.type != "episode" && media.type != "collection") {
        Text(
            "★ %.1f".format(media.rating),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(4.dp)
                .background(Color(0xCC000000), RoundedCornerShape(6.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
    val corner: String? = when {
        media.type == "show" || media.type == "season" ->
            if (media.leafCount > 0) (if (media.unwatched > 0) media.unwatched.toString().takeIf { Opt.bool("show_unwatched", true) }
                else "✓".takeIf { Opt.bool("show_watched", true) }) else null
        media.type == "collection" -> null
        media.watched && Opt.bool("show_watched", true) -> "✓"
        else -> null
    }
    if (corner != null) {
        Text(
            corner,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .background(Color(0xCC000000), RoundedCornerShape(10.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

// ---------------------------------------------------------------- Detail page

private fun formatTime(ms: Long): String {
    val total = ms / 1000
    val h = total / 3600
    val m = (total % 3600) / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

private fun playTarget(vm: PlexViewModel, media: PlexItem): PlexItem? =
    if (media.playable) media
    else vm.episodes.firstOrNull { it.viewOffset > 0 }
        ?: vm.episodes.firstOrNull { !it.watched }
        ?: vm.episodes.firstOrNull()

@Composable
private fun DetailScreen(vm: PlexViewModel, media: PlexItem) {
    val background = MaterialTheme.colorScheme.background
    val isSeries = media.type == "show" || media.type == "season"

    val ctx = LocalContext.current
    val full = vm.detailFull?.takeIf { it.ratingKey == media.ratingKey } ?: media
    val target = playTarget(vm, media)
    var more by remember { mutableStateOf(false) }
    var recap by remember { mutableStateOf<String?>(null) }
    recap?.let { r ->
        androidx.compose.material3.AlertDialog(onDismissRequest = { recap = null },
            title = { Text(Ui.tr("Previously on {0}").replace("{0}", media.showTitle ?: media.title)) },
            text = { Text(r) },
            confirmButton = { TextButton(onClick = { recap = null }, modifier = Modifier.focusRing(ButtonShape)) { Text(Ui.tr("Got it")) } })
    }
    var rate by remember { mutableStateOf(false) }
    var addTo by remember { mutableStateOf(false) }
    var addToList by remember { mutableStateOf<TraktId?>(null) }
    addToList?.let { id -> AddToTraktListDialog(vm, id) { addToList = null } }
    // The trailer plays with sound in the artwork at the top (your server's, else TMDB's official one, else YouTube).
    var trailer by remember(full.ratingKey) { mutableStateOf<Previews.Trailer?>(null) }
    var trailerRun by remember(full.ratingKey) { mutableStateOf(0) }
    if (Previews.on) LaunchedEffect(full.ratingKey) {
        kotlinx.coroutines.delay(800)
        trailer = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Previews.trailer(vm, full) }
    }
    val trailerScope = rememberCoroutineScope()
    fun playTrailer() {
        val t = vm.detailExtras.firstOrNull { it.title.contains("trailer", true) || it.title.contains("teaser", true) }
        if (t != null && trailer?.ytId == null) vm.play(t)
        else if (trailer != null) trailerRun++
        else trailerScope.launch {
            val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Previews.trailer(vm, full) }
            if (found != null) { trailer = found; trailerRun++ } else vm.showNotice("No trailer found for this title.")
        }
    }
    val heroTrailer: (@Composable () -> Unit) = {
        val t = trailer
        if (t != null && vm.playing == null) androidx.compose.runtime.key(t.url, trailerRun) { PreviewVideo(t, Modifier.fillMaxSize(), sound = true) }
    }
    val tv = rememberIsTv()
    fun download() {
        val t = target ?: return vm.showNotice(if (isSeries) "Open an episode to download it." else "Nothing to download.")
        val u = vm.streamUrl(t) ?: return
        val r = Downloads.start(ctx, t, u, vm.poster(t))
        vm.showNotice(r)
        if (r.startsWith("Downloading")) vm.collectOnTrakt(t)   // into your Trakt collection too
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        if (tv) item { DetailHeroTv(vm, full, media, isSeries, heroTrailer) { rate = true } }
        if (!tv) item {
            // Backdrop, the title's logo (or name), facts, ratings and genres.
            Box(Modifier.fillMaxWidth().height(430.dp)) {
                // Fanart.tv, then TMDB (when you have keys), Plex's art otherwise.
                var fan by remember(full.ratingKey) { mutableStateOf<Fanart.Art?>(null) }
                if (Fanart.anyConfigured) LaunchedEffect(full.ratingKey) { fan = Fanart.bestForItem(full) }
                (fan?.background ?: vm.backdrop(full))?.let { art ->
                    AsyncImage(model = art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                heroTrailer()
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x22000000), Color(0x66000000), background))))
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val logo = fan?.logo ?: full.clearLogo?.let { vm.image(it, 600, 240) }
                    if (logo != null) AsyncImage(model = logo, contentDescription = full.displayTitle, contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth(0.8f).height(110.dp))
                    else Text(full.displayTitle, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (full.type == "episode") Text("S${full.season} · E${full.index} · ${full.title}", color = Color(0xFFCCCCCC))
                    val facts = listOfNotNull(
                        full.year.takeIf { it > 0 }?.toString(), full.contentRating,
                        full.duration.takeIf { it > 0 && !isSeries }?.let { d -> val m = d / 60000; if (m >= 60) "${m / 60}h ${m % 60}min" else "${m}min" },
                        full.resolution?.let { r -> if (full.is4k) "4K" else if (r.all { it.isDigit() }) "${r}p" else r.uppercase() },
                        full.audio,
                        if (isSeries && full.leafCount > 0) "${full.leafCount} episodes" else null,
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        facts.forEach { DetailPill(it) }
                        DetailPill(if (full.userRating > 0) "★ ${full.userRating.toInt()}/10" else "☆ Rate") { rate = true }
                    }
                    if (full.ratings.isNotEmpty()) Row(Modifier.clip(RoundedCornerShape(50)).background(Color(0x66000000))
                        .padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        full.ratings.forEach { Text(it.label, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium) }
                    }
                    if (full.genres.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        full.genres.take(5).forEach { DetailPill(it) }
                    }
                }
                Text("←", style = MaterialTheme.typography.titleLarge, color = Color.White,
                    modifier = Modifier.align(Alignment.TopStart).padding(12.dp).focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
                        .background(Color(0x88555555)).clickable { vm.back() }.padding(horizontal = 16.dp, vertical = 10.dp))
            }
        }

        item {
            // Play, trailer, download, watched, watchlist, more.
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = if (tv) 48.dp else 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(if (tv) 14.dp else 10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (target != null) {
                    Button(onClick = { vm.play(target) }, modifier = Modifier.height(52.dp).focusRing(ButtonShape),
                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color(0xFFEEEEEE), contentColor = Color.Black)) {
                        val left = if (target.viewOffset > 0 && target.duration > target.viewOffset) ((target.duration - target.viewOffset) / 60_000).toInt() else 0
                        Text(when {
                            left > 0 -> "▶  " + Ui.tr("Resume · {0}m left").replace("{0}", "$left") + if (isSeries) "  ·  S${target.season} E${target.index}" else ""
                            target.viewOffset > 0 -> "▶  ${formatTime(target.viewOffset)}"
                            isSeries -> "▶  S${target.season} E${target.index}"
                            else -> "▶  Play"
                        }, fontWeight = FontWeight.Bold)
                    }
                }
                RoundAction("🎞", "Trailer") { playTrailer() }
                if (!isSeries) RoundAction(if (Downloads.isDownloaded(media.ratingKey)) "✔" else "⤓", "Download") { download() }
                RoundAction(if (full.watched) "✓" else "○", if (full.watched) "Mark unwatched" else "Mark watched") { vm.setWatched(full, !full.watched) }
                // Watchlist: adds to both your Plex and Trakt watchlists and your Trakt collection (Trakt when signed in).
                val trakt = TraktAccount.signedIn && vm.detailTrakt != null
                val onList = vm.onPlexWatchlist == true || (trakt && vm.onWatchlist == true)
                RoundAction(if (onList) "🔖" else "＋", "Watchlist") {
                    val add = !onList
                    if ((vm.onPlexWatchlist == true) != add) vm.togglePlexWatchlist(full)
                    if (trakt && (vm.onWatchlist == true) != add) vm.toggleWatchlist()
                    // Also your Trakt collection (so the Calendar and Up Next follow it). Removing leaves it collected: you still have it.
                    if (trakt && add && vm.inCollection != true) vm.toggleCollection()
                }
                // 🎉 Watch it with friends; 📺 make a live TV channel out of it (the show, collection, or the movie's genre).
                val actCtx = LocalContext.current
                val actScope = rememberCoroutineScope()
                // 📝 Previously on: a spoiler-free catch-up of the episodes before the next one (Claude, with the AI key).
                val recapShow = full.showKey ?: full.ratingKey.takeIf { full.type == "show" }
                if (isSeries && target != null && target.type == "episode" && (target.season > 1 || target.index > 1) && recapShow != null &&
                    !Profiles.kids && Ai.any) RoundAction("📝", "Previously on") {
                    recap = Ui.tr("Catching you up…")
                    actScope.launch { recap = runCatching { Recap.make(vm, recapShow, target) }.getOrElse { Ui.tr("Couldn't make the recap: {0}").replace("{0}", it.message ?: "error") } }
                }
                if (target != null) RoundAction("🎉", "Watch party") { Party.watchTogether(actCtx) { vm.play(target) } }
                RoundAction("📺", "Make a TV channel") {
                    actScope.launch {
                        val src = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { MyChannels.sourceFor(vm, full) }.getOrNull() }
                        if (src == null) vm.showNotice("Can't make a channel from this one.")
                        else MyChannels.make(if (full.type == "movie") src.label else full.title, src)
                    }
                }
                // Grown-ups: keep this title away from kids profiles, whatever its rating says.
                if (!Profiles.kids && Profiles.all.any { it.kids }) {
                    val k = if (full.type == "episode" || full.type == "season") full.showKey ?: full.ratingKey else full.ratingKey
                    val hidden = k in Kids.blocked
                    RoundAction(if (hidden) "👶" else "🚫", if (hidden) "Allow for kids" else "Hide from kids") {
                        Kids.block(k, !hidden); vm.showNotice(if (hidden) "Kids can see it again (if its rating fits)." else "Hidden from kids profiles.")
                    }
                }
                RoundAction("⋮", "More") { more = true }
            }
        }
        if (target != null && target.viewOffset > 0) item {
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.play(target.copy(viewOffset = 0)) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Start over") }
                CastButton({
                    CastRequest("plex", url = vm.streamUrl(target).orEmpty(), title = target.displayTitle,
                        ratingKey = target.ratingKey.orEmpty(), startMs = target.viewOffset)
                })
            }
        }
        item { Notice(vm) }

        // Trakt: rating and your actions (actions only when signed in).
        vm.detailTrakt?.let { dt ->
            item {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    dt.rating?.takeIf { it.votes > 0 }?.let {
                        Text("Trakt ${(it.rating * 10).toInt()}%  ·  ${it.votes} votes", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        // Why the AI picked it for you.
        vm.aiWhy[media.ratingKey]?.let { why ->
            item { Text("✨ " + Ui.tr("Why it fits you") + ": " + why, color = Color(0xFFC9B6FF), style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = if (tv) 40.dp else 16.dp, vertical = 6.dp)) }
        }
        if (!tv) (vm.detailOverview ?: full.summary ?: media.summary)?.let { summary ->
            item {
                Text("Overview", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(start = 16.dp, top = 8.dp))
            }
            item {
                val hide = Opt.bool("hide_spoilers", false) && media.type == "episode" && !media.watched
                Text(
                    if (hide) "Description hidden until you watch it." else summary,
                    maxLines = 8,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }

        if (media.type == "show" && vm.seasons.isNotEmpty()) {
            item {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    vm.seasons.forEach { season ->
                        Chip(season.title, vm.selectedSeason?.ratingKey == season.ratingKey) {
                            vm.selectSeason(season)
                        }
                    }
                }
            }
        }

        if (isSeries) {
            if (vm.detailLoading && vm.episodes.isEmpty()) {
                item { Text("Loading…", modifier = Modifier.padding(16.dp)) }
            }
            items(vm.episodes) { ep -> EpisodeRow(vm, ep) }
        }

        // Cast & Crew: round photos with the name and the part (cast first, then director and writers).
        val people = full.cast.take(30) + full.crew
        if (people.isNotEmpty()) item {
            Column(Modifier.padding(top = 12.dp)) {
                Text("Cast & Crew", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = if (tv) 48.dp else 16.dp))
                val size = if (tv) 128.dp else 92.dp
                androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = if (tv) 40.dp else 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (tv) 18.dp else 10.dp)) {
                    items(people.size) { i ->
                        val p = people[i]
                        Column(Modifier.width(size + 16.dp).focusRing(RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp))
                            .clickable { vm.openActor(p, full.sectionId ?: media.sectionId) }.padding(vertical = 6.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(size).clip(androidx.compose.foundation.shape.CircleShape).background(MaterialTheme.colorScheme.surfaceVariant),
                                contentAlignment = Alignment.Center) {
                                val ph = p.thumb?.let { vm.image(it, 300, 300) }
                                if (ph != null) AsyncImage(model = ph, contentDescription = p.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                else Text(p.name.take(1), style = MaterialTheme.typography.headlineLarge)
                            }
                            Text(p.name, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                                modifier = Modifier.padding(top = 8.dp))
                            p.role?.let { Text(Ui.tr(it), style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA), maxLines = 1,
                                overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) }
                        }
                    }
                }
            }
        }
        if (vm.detailExtras.isNotEmpty()) item {
            Column(Modifier.padding(top = 8.dp)) {
                Text("Trailers & Extras", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp))
                androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(vm.detailExtras.size) { i ->
                        val x = vm.detailExtras[i]
                        Column(Modifier.width(200.dp).focusRing(RoundedCornerShape(10.dp)).clickable { vm.play(x) }) {
                            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                                vm.landscape(x)?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                            }
                            Text(x.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }
        }
        if (vm.detailClips.isNotEmpty()) item {
            Column(Modifier.padding(top = 8.dp)) {
                Text(Ui.tr("Reviews & behind the scenes"), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = if (tv) 48.dp else 16.dp))
                androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(horizontal = if (tv) 40.dp else 12.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(vm.detailClips.size) { i ->
                        val c = vm.detailClips[i]
                        Column(Modifier.width(240.dp).focusRing(RoundedCornerShape(10.dp)).clickable { TubeClips.open = c.video }) {
                            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                                c.video.thumb?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                                CardLabel(c.kind)
                            }
                            Text(c.video.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
                            Text(c.video.channel, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
                        }
                    }
                }
            }
        }
        vm.detailRelated.forEach { hub ->
            item {
                Column(Modifier.padding(top = 8.dp)) {
                    Text(hub.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp))
                    androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(hub.items.size) { i -> val it = hub.items[i]; MediaCard(vm, it, Modifier.width(110.dp)) { vm.open(it) } }
                    }
                }
            }
        }
        vm.actorRow?.let { (name, titles) ->
            item {
                Column(Modifier.padding(top = 8.dp)) {
                    Text("More with $name", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp))
                    androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(titles.size) { i -> val it = titles[i]; MediaCard(vm, it, Modifier.width(110.dp)) { vm.open(it) } }
                    }
                }
            }
        }

        // Watch Together with others on this Wi-Fi.
        if (full.type == "movie" || full.type == "episode" || full.type == "show") item {
            var together by remember { mutableStateOf(false) }
            if (together) {
                val playable = if (full.type == "show") null else full
                if (playable != null) WatchTogetherDialog(vm, playable) { together = false } else { together = false }
            }
            if (full.type != "show") Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) { DetailPill("👥 Watch Together") { together = true } }
        }

        // Favorite show: download every episode, and each new one as it comes out.
        if (full.type == "show" && full.ratingKey != null) item {
            val sc = androidx.compose.runtime.rememberCoroutineScope()
            var auto by remember(full.ratingKey) { mutableStateOf(AutoDownloads.isOn(full.ratingKey)) }
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                DetailPill(if (auto) "⬇ Downloading every episode (tap to stop)" else "⬇ Download every episode, new ones too") {
                    val rk = full.ratingKey
                    if (auto) { AutoDownloads.remove(rk); auto = false; vm.showNotice("New episodes won't download automatically.") }
                    else { AutoDownloads.add(rk, full.title); auto = true; sc.launch { vm.showNotice(vm.runAutoDownloads(rk)) } }
                }
            }
        }

        // Look it up elsewhere: IMDb, TVDB, Trakt, TMDB.
        if (full.imdb != null || full.tvdb != null || full.tmdb != null) item {
            val c3 = LocalContext.current
            fun web(u: String) { try { c3.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {} }
            val show = full.type == "show" || full.type == "episode"
            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                full.imdb?.let { id -> DetailPill("IMDb") { web("https://www.imdb.com/title/$id/") } }
                full.tvdb?.let { id -> DetailPill("TVDB") { web("https://thetvdb.com/dereferrer/${if (show) "series" else "movie"}/$id") } }
                full.tmdb?.let { id -> DetailPill("TMDB") { web("https://www.themoviedb.org/${if (show) "tv" else "movie"}/$id") } }
                (full.imdb ?: full.tmdb)?.let { id -> DetailPill("Trakt") { web("https://trakt.tv/search/${if (full.imdb != null) "imdb" else "tmdb"}/$id") } }
            }
        }

        // On Live TV: channels showing this now or soon (watch, or set a reminder).
        if (full.type == "show" || full.type == "movie" || full.type == "episode") item {
            val live: LiveViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
            val airings = remember(full.ratingKey, live.epg) { live.findAirings(full.displayTitle) }
            val ctx2 = LocalContext.current
            Column(Modifier.padding(top = 12.dp)) {
                Text("On Live TV", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp))
                if (airings.isEmpty()) Text(if (live.allChannels.isEmpty()) "Open Live TV once so TV Hub can search your channels."
                    else "Not in your TV guide right now.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF999999),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(airings.size) { i ->
                        val (ch, p) = airings[i]
                        val now = System.currentTimeMillis()
                        val fmt = java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault())
                        val id = "${ch.key}-${p.start}"
                        var reminded by remember(id) { mutableStateOf(Reminders.isSet(ctx2, id)) }
                        Column(Modifier.width(220.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF1E1F24)).padding(10.dp)) {
                            Text(live.nameOf(ch), fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (p.start <= now) "On now · until ${java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(p.end))}" else fmt.format(java.util.Date(p.start)),
                                style = MaterialTheme.typography.bodySmall, color = if (p.start <= now) Color(0xFF4CAF50) else Color(0xFFBBBBBB))
                            if (p.subTitle.isNotEmpty() || p.season > 0) Text(listOfNotNull(if (p.season > 0) "S${p.season} E${p.episode}" else null, p.subTitle.ifEmpty { null }).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                                if (p.start <= now) DetailPill("▶ Watch") { live.play(ch); Shortcuts.pending = "tab:LIVE" }
                                else DetailPill(if (reminded) "✓ Reminder set" else "⏰ Remind me") {
                                    if (reminded) { Reminders.cancel(ctx2, id); reminded = false }
                                    else { Reminders.set(ctx2, id, p.title, "Starting now on ${live.nameOf(ch)}", p.start); reminded = true }
                                }
                            }
                        }
                    }
                }
            }
        }

        // More like this (from Trakt), only titles in your library.
        vm.detailTrakt?.related?.takeIf { it.isNotEmpty() }?.let { rel ->
            item {
                Column(Modifier.padding(top = 12.dp)) {
                    Text("More Like This", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp))
                    androidx.compose.foundation.lazy.LazyRow(contentPadding = PaddingValues(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(rel.size) { i ->
                            val it = rel[i].item ?: return@items
                            MediaCard(vm, it, Modifier.width(110.dp)) { vm.open(it) }
                        }
                    }
                }
            }
        }
    }
    if (rate) androidx.compose.material3.AlertDialog(
        onDismissRequest = { rate = false },
        title = { Text("Rate ${full.displayTitle}") },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    (1..5).forEach { n -> Text("★", style = MaterialTheme.typography.headlineMedium,
                        color = if (full.userRating >= n * 2) Color(0xFFFFC107) else Color(0xFF666666),
                        modifier = Modifier.focusRing(RoundedCornerShape(50)).clickable { vm.ratePlex(full, n * 2); if (TraktAccount.signedIn && vm.detailTrakt != null) vm.traktRate(n * 2); rate = false }.padding(6.dp)) }
                }
                Text(if (TraktAccount.signedIn) "Saved on Plex and Trakt." else "Saved on Plex.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = {
            vm.ratePlex(full, 0); if (TraktAccount.signedIn && vm.detailTrakt != null) vm.traktRate(0); rate = false
        }) { Text("Clear") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { rate = false }) { Text("Cancel") } },
    )
    // "Add to…": your Plex Watchlist and your Trakt lists.
    if (addTo) HubSheet(scroll = true, onDismissRequest = { addTo = false }) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text("Add to…", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
            @Composable fun Pick(icon: String, label: String, on: Boolean?, go: () -> Unit) {
                Row(Modifier.fillMaxWidth().focusRing().clickable { addTo = false; go() }.padding(horizontal = 24.dp, vertical = 14.dp)) {
                    Text(icon, modifier = Modifier.width(36.dp)); Text(label, modifier = Modifier.weight(1f))
                    if (on == true) Text("✓", color = Color(0xFF4CAF50))
                }
            }
            Pick("🔖", if (vm.onPlexWatchlist == true) "Remove from Plex Watchlist" else "Plex Watchlist", vm.onPlexWatchlist) { vm.togglePlexWatchlist(full) }
            if (TraktAccount.signedIn && vm.detailTrakt != null) {
                Pick("✔", if (vm.onWatchlist == true) "Remove from Trakt Watchlist" else "Trakt Watchlist", vm.onWatchlist) { vm.toggleWatchlist() }
                Pick("▦", if (vm.inCollection == true) "Remove from Trakt Collection" else "Trakt Collection", vm.inCollection) { vm.toggleCollection() }
                Pick("♥", "Trakt Favorites", null) { vm.traktFavorite() }
                Pick("☰", "A Trakt list…", null) { addToList = vm.detailTrakt?.id }
            }
        }
    }
    if (more) HubSheet(scroll = true, onDismissRequest = { more = false }) {
        Column(Modifier.padding(bottom = 24.dp)) {
            Text(full.displayTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
            @Composable fun Item(icon: String, label: String, go: () -> Unit) {
                Row(Modifier.fillMaxWidth().focusRing().clickable { more = false; go() }.padding(horizontal = 24.dp, vertical = 14.dp)) {
                    Text(icon, modifier = Modifier.width(36.dp)); Text(label)
                }
            }
            Item("🎞", "Play trailer") { playTrailer() }
            Item(if (full.watched) "○" else "✓", if (full.watched) "Mark as Unwatched" else "Mark as Watched") {
                vm.setWatched(full, !full.watched)
                if (!full.watched && TraktAccount.signedIn && vm.detailTrakt != null) vm.traktMarkWatched()   // on Trakt too
            }
            Item("★", "Rate") { rate = true }
            if (TraktAccount.signedIn) vm.detailTrakt?.id?.let { tid ->
                Item("↺", "Remove from Trakt History") { vm.traktUnwatch(tid) }
                if (tid.isShow) Item("⊘", "Drop Show (hide from Up Next)") { vm.traktDrop(tid) }
            }
            if (target != null) {
                Item("⤓", "Download") { download() }
                Item("↗", "Play in External Player") {
                    val u = vm.streamUrl(target) ?: return@Item
                    val i = android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(android.net.Uri.parse(u), "video/*")
                        .putExtra("position", target.viewOffset.toInt()).putExtra("title", target.displayTitle)
                    try { ctx.startActivity(android.content.Intent.createChooser(i, "Play with")) } catch (_: Exception) {}
                }
                Item("⧉", "Play in corner") {
                    val u = vm.streamUrl(target) ?: return@Item
                    vm.showNotice(Corners.addPlex(ctx, target, u) ?: "Playing in a corner window.")
                }
            }
            Item("＋", "Add to…") { addTo = true }
            Item("ⓘ", "File Info") {
                vm.showNotice(listOfNotNull(full.resolution?.let { "Video: $it" }, full.audio?.let { "Audio: $it" },
                    full.partKey?.substringAfterLast('.')?.let { "Container: ${it.uppercase()}" }, full.sectionId?.let { "Library #$it" }).joinToString(" · ").ifEmpty { "No file details." })
            }
        }
    }
}

@Composable
private fun EpisodeRow(vm: PlexViewModel, ep: PlexItem) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .focusRing(shape)
            .clip(shape)
            .clickable { vm.play(ep) }
            .padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .width(140.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
        ) {
            val img = vm.landscape(ep, 320)
            val spoiler = Opt.bool("hide_spoilers", false) && !ep.watched
            if (img != null) {
                AsyncImage(
                    model = img,
                    contentDescription = ep.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().then(if (spoiler) Modifier.blur(24.dp) else Modifier),
                )
            }
            Badges(ep)
        }
        Column(Modifier.weight(1f)) {
            Text(
                "${ep.index}. ${ep.title}",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
            )
            if (ep.duration > 0) {
                Text(
                    "${ep.duration / 60000} min",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ep.summary?.takeIf { !(Opt.bool("hide_spoilers", false) && !ep.watched) }?.let {
                Text(
                    it,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

// ---------------------------------------------------------------- Player

@Composable
private fun PlexPlayerScreen(vm: PlexViewModel, media: PlexItem, url: String) {
    val context = LocalContext.current
    // Watch Together: publish (host) or follow (guest) this player.
    val togetherOn = Together.hosting?.ratingKey == media.ratingKey || Together.joined != null
    val prefs = remember { AppPrefs(context) }
    // Spanish libraries, and every title in Spanish mode, play in Spanish (subtitles in Spanish when there's no Spanish audio).
    val spanish = remember(media.ratingKey) { vm.isSpanish(media) && !LangMode.on }
    val modeLang = if (LangMode.on) LangMode.lang else null
    val player = remember {
        // Subtitle files stored beside the video on the server.
        val subs = media.subtitles.mapNotNull { sub ->
            val u = vm.subtitleUrl(sub) ?: return@mapNotNull null
            val mime = when (sub.codec?.lowercase()) {
                "srt", "subrip" -> androidx.media3.common.MimeTypes.APPLICATION_SUBRIP
                "ass", "ssa" -> androidx.media3.common.MimeTypes.TEXT_SSA
                "vtt", "webvtt" -> androidx.media3.common.MimeTypes.TEXT_VTT
                else -> return@mapNotNull null
            }
            MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(u))
                .setMimeType(mime)
                .setLanguage(sub.language)
                .setLabel(sub.title)
                .build()
        }
        ExoPlayer.Builder(context).setMediaSourceFactory(Net.mediaSources(context)).build().also { RingDoor.track(it); VoiceControl.track(it); PlayerExtras.track(it) }.apply {
            setMediaItem(MediaItem.Builder().setUri(url).setSubtitleConfigurations(subs).build())
            // Subtitle and audio language from Settings; Spanish libraries always play in Spanish.
            // AI translation needs subtitles to translate: pick a track even if subtitles are normally off.
            val mode = if (LiveTranslate.on && prefs.subtitleMode != "always") "always" else prefs.subtitleMode
            val subLang = modeLang ?: if (spanish) "es" else AppPrefs.lang(prefs.subtitleLang) ?: AppPrefs.lang("system")
            val audio = modeLang ?: if (spanish) "es" else AppPrefs.lang(prefs.audioLang)
            trackSelectionParameters = trackSelectionParameters.buildUpon().apply {
                setPreferredAudioLanguage(audio)
                when (mode) {
                    "off" -> setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
                    "always" -> {
                        setPreferredTextLanguage(subLang)
                        setSelectUndeterminedTextLanguage(true)
                    }
                    else -> {
                        // Forced only: just the subtitles for foreign-language parts.
                        setPreferredTextLanguage(null)
                        setIgnoredTextSelectionFlags(androidx.media3.common.C.SELECTION_FLAG_DEFAULT)
                    }
                }
            }.build()
            addListener(LangMode.listener(this, live = false))
            PlaybackDoctor.attach(this)
            SceneContext.attach(this); SceneContext.plexPlayer = this; Party.bind(this)
            Upscale.attach(context, this)
            // Resume (Settings > V.O.D): automatically, after asking, or never.
            val resumable = media.viewOffset > 0 && (media.duration == 0L || media.viewOffset < media.duration * 0.95)
            val resumeMode = Opt.str(Opt.VOD_RESUME, "dialog")
            if (resumable && resumeMode == "auto") seekTo(media.viewOffset)
            prepare()
            playWhenReady = !(resumable && resumeMode == "dialog")
        }
    }
    fun duration() = if (player.duration > 0) player.duration else media.duration
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var nextUp by remember { mutableStateOf<PlexItem?>(null) }
    // End of the video: next-episode countdown, a recommendation, or "Are you still watching?".
    var post by remember { mutableStateOf<PostMode?>(null) }
    var postDone by remember { mutableStateOf(false) }
    var rec by remember { mutableStateOf<PlexItem?>(null) }
    var speed by remember { mutableStateOf(1f) }
    var sleepAt by remember { mutableStateOf(0L) }
    var showTools by remember { mutableStateOf(false) }
    var subsOnline by remember { mutableStateOf(false) }
    if (subsOnline) OnlineSubsDialog(vm, media, player) { subsOnline = false }
    // Subtitles from the internet when the video has none in your language (Spanish in Spanish mode).
    LaunchedEffect(media.ratingKey) { OnlineSubs.auto(context, vm, player, media, prefs) }
    var cornerPicker by remember { mutableStateOf(false) }
    var resize by remember { mutableStateOf(0) }          // fit, fill, zoom
    var locked by remember { mutableStateOf(false) }      // screen lock: touches ignored
    var rotationLocked by remember { mutableStateOf(false) }
    var tick by remember { mutableStateOf(0) }            // redraws the clock
    // The clock and the ⋯ button show and hide with the player's own controls (they used to stay on screen for good).
    var controlsShown by remember { mutableStateOf(false) }   // set by the player's own controls (shown or hidden)
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }
    LaunchedEffect(Unit) { while (true) { delay(15_000); tick++ } }

    LaunchedEffect(togetherOn) { if (togetherOn) Together.keepInSync(player) }

    DisposableEffect(Unit) {
        // Auto-play the next episode when this one ends.
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state != androidx.media3.common.Player.STATE_ENDED) return
                when (post) {
                    PostMode.NEXT -> nextUp?.let { Binge.autoCount++; vm.playNow(it) }
                    PostMode.STILL, PostMode.RECOMMEND -> {}   // the card decides
                    null -> if (prefs.autoPlayNext && media.type == "episode") scope.launch {
                        val next = vm.nextEpisode(media)
                        when {
                            next == null -> vm.back()
                            Binge.shouldAsk() -> { nextUp = next; post = PostMode.STILL }
                            else -> { Binge.autoCount++; vm.playNow(next) }
                        }
                    }
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            vm.report(media, "stopped", player.currentPosition, duration())
            Party.unbind(player)
            if (SceneContext.plexPlayer === player) SceneContext.plexPlayer = null
            // "Lock rotation" only lasts while this video plays (it used to stay locked for the rest of the app).
            if (rotationLocked) (context as? android.app.Activity)?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            player.release()
        }
    }
    LaunchedEffect(Unit) {
        // Look up the next episode so "Next episode" can be shown near the end.
        if (media.type == "episode") nextUp = vm.nextEpisode(media)
    }
    // When the credits start (Plex's marker) or in the last seconds: the end card.
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            if (post != null || postDone || Pip.active) continue
            val dur = duration(); val pos = player.currentPosition
            if (dur <= 0 || pos <= 0) continue
            val credits = media.markers.any { it.type == "credits" && it.start > dur * 0.7 && pos >= it.start }
            val nearEnd = dur - pos in 1..(if (media.type == "episode") 25_000L else 20_000L)
            if (!credits && !nearEnd) continue
            val n = nextUp
            if (media.type == "episode" && n != null) {
                if (!prefs.autoPlayNext) postDone = true
                else post = if (Binge.shouldAsk()) PostMode.STILL else PostMode.NEXT
            } else if (Opt.bool(Binge.RECS, true) && !Party.active) {
                rec = vm.recommendAfter(media)
                if (rec != null) post = PostMode.RECOMMEND else postDone = true
            } else postDone = true
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000)
            vm.report(media, if (player.isPlaying) "playing" else "paused", player.currentPosition, duration())
            if (sleepAt > 0 && System.currentTimeMillis() >= sleepAt) {
                player.pause()
                sleepAt = 0
            }
        }
    }

    // Resume dialog.
    var askResume by remember {
        mutableStateOf(media.viewOffset > 0 && (media.duration == 0L || media.viewOffset < media.duration * 0.95) &&
            Opt.str(Opt.VOD_RESUME, "dialog") == "dialog")
    }
    // Skip intro / credits (markers Plex detected).
    var skipFor by remember { mutableStateOf<PlexMarker?>(null) }
    val autoSkipped = remember { HashSet<Long>() }
    LaunchedEffect(Unit) {
        val mode = Opt.str(Opt.SKIP_INTRO, "button")
        if (mode == "off" || media.markers.isEmpty()) return@LaunchedEffect
        while (true) {
            delay(500)
            val pos = player.currentPosition
            val m = media.markers.firstOrNull { pos >= it.start && pos < it.end - 1000 }
            if (m != null && mode == "auto" && m.type == "intro" && autoSkipped.add(m.start)) {
                player.seekTo(m.end)
                skipFor = null
            } else skipFor = m
        }
    }
    BackHandler {
        if (showTools) showTools = false else vm.back()
    }
    if (askResume) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { askResume = false; player.play() },
            title = { Text("Resume?") },
            text = { Text("You stopped at ${formatTime(media.viewOffset)}.") },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = { askResume = false; player.seekTo(media.viewOffset); player.play() },
                    modifier = Modifier.focusRing(ButtonShape)) { Text("Resume from ${formatTime(media.viewOffset)}") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { askResume = false; player.seekTo(0); player.play() },
                    modifier = Modifier.focusRing(ButtonShape)) { Text("Start from the beginning") }
            },
        )
    }
    Box(Modifier.fillMaxSize()) {
        // The video, plus corner windows (Live TV channels or other Plex videos) in the chosen layout.
        // The video shrinks into the corner while the end card shows.
        val shrunk = post != null
        val size by androidx.compose.animation.core.animateFloatAsState(if (shrunk) 0.36f else 1f, androidx.compose.animation.core.tween(450), label = "shrink")
        Box(Modifier.align(Alignment.TopEnd).padding(if (shrunk) 28.dp else 0.dp).fillMaxWidth(size).fillMaxHeight(size)) {
        MultiView(enabled = !Pip.active) { m ->
            AndroidView(
                modifier = m,
                factory = { ctx -> PlayerView(ctx).apply {
                    this.player = player; useController = true
                    controllerShowTimeoutMs = 4_000
                    setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { v ->
                        controlsShown = v == android.view.View.VISIBLE
                        // When the controls hide, the remote goes back to the video, so the next press shows them again.
                        if (!controlsShown && !showTools) requestFocus()   // not while the options are open (the remote was being pulled off them)
                    })
                    playerViewRef = this
                    // Like Plex: the extra options live in the control bar with the other buttons, not floating on top.
                    findViewById<android.view.ViewGroup>(androidx.media3.ui.R.id.exo_basic_controls)?.let { bar ->
                        val b = android.widget.ImageButton(ctx).apply {
                            setImageResource(androidx.media3.ui.R.drawable.exo_styled_controls_overflow_show)
                            background = (findViewById<android.view.View>(androidx.media3.ui.R.id.exo_settings)?.background?.constantState?.newDrawable())
                            contentDescription = "More options"
                            isFocusable = true
                            setOnClickListener { showTools = true }
                        }
                        val size = (52 * ctx.resources.displayMetrics.density).toInt()
                        bar.addView(b, 0, android.view.ViewGroup.LayoutParams(size, size))
                    }
                }.applyOptions() },
                update = {
                    it.useController = !Pip.active && !locked && !shrunk   // no controls in the small window, when locked or shrunk
                    it.resizeMode = when (resize) {
                        1 -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
                        2 -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        else -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                    }
                },
            )
        }
        }
        NerdStats(player, Modifier.align(Alignment.TopStart))
        TranslatedCaptions(player)   // AI-translated subtitles, when turned on
        AiDubController(player, url, media.duration)   // AI voice in another language, when turned on
        VoiceDubber(player)   // the same on the device (text-to-speech), when there's no dubbing server
        LaunchedEffect(Corners.mainMuted) { player.volume = if (Corners.mainMuted) 0f else 1f }
        if (cornerPicker) CornerPickerDialog { cornerPicker = false }
        skipFor?.let { m ->
            if (!Pip.active && post == null) {
                // On a TV the button takes focus when it appears, so one press of OK skips.
                val skipFocus = remember { FocusRequester() }
                LaunchedEffect(m.start) { runCatching { skipFocus.requestFocus() } }
                androidx.compose.material3.Button(
                    onClick = {
                        val n = nextUp
                        if (m.type == "credits" && n != null) vm.playNow(n) else player.seekTo(m.end)
                        skipFor = null
                    },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 90.dp, end = 24.dp).focusRequester(skipFocus).focusRing(ButtonShape),
                ) { Text(if (m.type == "credits") (if (nextUp != null) "Next episode ▶" else "Skip credits") else "Skip intro") }
            }
        }
        // A scene after the credits: Plex found two credits sections, or the credits end well before the video does.
        val hasStinger = remember(media) {
            val c = media.markers.filter { it.type == "credits" }.sortedBy { it.start }
            val d = media.duration
            c.size > 1 || (c.isNotEmpty() && d > 0 && d - c.last().end > 45_000)
        }
        post?.let { mode ->
            if (!Pip.active) PostPlayCard(vm, mode, media, nextUp, rec,
                onGo = { auto ->
                    when (mode) {
                        PostMode.NEXT, PostMode.STILL -> nextUp?.let { if (auto) Binge.autoCount++ else Binge.input(); vm.playNow(it) }
                        PostMode.RECOMMEND -> rec?.let { r -> vm.back(); if (r.type == "movie") vm.playNow(r) else vm.open(r) }
                    }
                },
                onCredits = { post = null; postDone = true },
                onBrowse = { post = null; postDone = true; vm.back() },
                stinger = hasStinger)
        }
        // Like Plex's player: with the controls, a dark bar across the top with the title on the left and
        // "Ends at" and ⋯ on the right. It comes and goes with the controls.
        if (!Pip.active && post == null && !locked && (controlsShown || showTools)) {
            Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(120.dp)
                .background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))))
            Column(Modifier.align(Alignment.TopStart).padding(start = 28.dp, top = 18.dp).fillMaxWidth(0.6f)) {
                Text(media.showTitle?.takeIf { media.type == "episode" } ?: media.displayTitle, color = Color.White,
                    fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = if (media.type == "episode") listOfNotNull("S${media.season} · E${media.index}", media.title.takeIf { it.isNotBlank() }).joinToString(" · ")
                    else listOfNotNull(media.year.takeIf { it > 0 }?.toString(), media.contentRating).joinToString(" · ")
                if (sub.isNotBlank()) Text(sub, color = Color(0xCCFFFFFF), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        // Player tools: speed, sleep timer, next episode, picture-in-picture.
        if (!Pip.active && post == null) Row(
            Modifier.align(Alignment.TopEnd).padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (showTools) {
                // Opened from the control bar: the remote moves to the options.
                val toolsFocus = remember { FocusRequester() }
                LaunchedEffect(Unit) { delay(80); runCatching { toolsFocus.requestFocus() } }
                Chip("Speed ${if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()}x", false, Modifier.focusRequester(toolsFocus)) {
                    val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
                    speed = speeds[(speeds.indexOf(speed) + 1) % speeds.size]
                    player.setPlaybackSpeed(speed)
                }
                val sleepTick = tick; if (sleepTick < 0) return@Row
                val sleepLabel = if (sleepAt == 0L) "Sleep: off" else "Sleep: ${((sleepAt - System.currentTimeMillis()) / 60_000).coerceAtLeast(0)} min"
                Chip(sleepLabel, false) {
                    sleepAt = when {
                        sleepAt == 0L -> System.currentTimeMillis() + 30 * 60_000
                        sleepAt - System.currentTimeMillis() < 31 * 60_000 -> System.currentTimeMillis() + 60 * 60_000
                        sleepAt - System.currentTimeMillis() < 61 * 60_000 -> System.currentTimeMillis() + 90 * 60_000
                        else -> 0L
                    }
                }
                Chip("Skip +90s", false) { player.seekTo(player.currentPosition + 90_000) }
                Chip("💬 Subtitles online", false) { showTools = false; subsOnline = true }
                Chip("▭ " + listOf("Fit", "Fill", "Zoom")[resize], false) { resize = (resize + 1) % 3 }
                Chip("🔒 Lock screen", false) { showTools = false; locked = true }
                (context as? android.app.Activity)?.let { a ->
                    Chip(if (rotationLocked) "⟲ Rotation locked" else "⟲ Lock rotation", rotationLocked) {
                        rotationLocked = !rotationLocked
                        a.requestedOrientation = if (rotationLocked) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LOCKED
                            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                    }
                }
                nextUp?.let { n -> Chip("Next: S${n.season} E${n.index}", false) { vm.playNow(n) } }
                if (!Corners.full) Chip("⧉ TV in corner", false) { showTools = false; cornerPicker = true }
                if (Corners.slots.isNotEmpty()) {
                    Chip("🔊 " + (Corners.slots.firstOrNull { it.id == Corners.soundId }?.title ?: "this video"), false) { Corners.cycleSound() }
                    Chip("▦ ${Corners.layout.label}", false) { Corners.cycleLayout() }
                    if (Corners.slots.size > 1) Chip("⟳ Rotate windows", false) { Corners.rotateWindows() }
                    if (Corners.layout == Corners.Layout.CORNERS) {
                        Chip(if (Corners.large) "Smaller corners" else "Bigger corners", false) { Corners.toggleSize() }
                    }
                    Chip("✕ Close corners", false) { Corners.closeAll() }
                }
                (context as? android.app.Activity)?.takeIf { Pip.supported(it) }?.let { a ->
                    Chip("⧉ PiP", false) { showTools = false; Pip.enter(a) }
                }
                Chip("Other player", false) {
                    // VLC, MX Player, Kodi...: hands over the stream at the current position.
                    val i = android.content.Intent(android.content.Intent.ACTION_VIEW)
                        .setDataAndType(android.net.Uri.parse(url), "video/*")
                        .putExtra("position", player.currentPosition.toInt())
                        .putExtra("title", media.displayTitle)
                    try {
                        player.pause()
                        context.startActivity(android.content.Intent.createChooser(i, "Play with"))
                    } catch (_: Exception) {
                    }
                }
            }
            if (!locked && (controlsShown || showTools)) {
                // The time now and when this ends.
                val clockTick = tick; if (clockTick < 0) return@Row
                val left = ((duration() - player.currentPosition).coerceAtLeast(0) / speed.coerceAtLeast(0.25f)).toLong()   // at 1.5x it ends sooner
                val fmt = remember { java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()) }
                Text(Ui.tr("Ends at {0}", fmt.format(java.util.Date(System.currentTimeMillis() + left))),
                    color = Color.White, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 6.dp))
                if (showTools) Chip("Close", true) {
                    showTools = false
                    // Closing the tools hands the remote back to the video, and the controls time out as usual.
                    playerViewRef?.let { it.requestFocus(); it.showController() }
                }
            }
        }
        if (locked) {
            // Screen lock: swallows touches; long-press the lock to unlock.
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { } }) {
                Text("🔒 Hold to unlock", color = Color.White,
                    modifier = Modifier.align(Alignment.TopEnd).padding(16.dp).clip(RoundedCornerShape(50)).background(Color(0x88000000))
                        .pointerInput(Unit) { detectTapGestures(onLongPress = { locked = false }) }.padding(horizontal = 14.dp, vertical = 8.dp))
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            (context as? android.app.Activity)?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}

@Composable
private fun DetailPill(text: String, onClick: (() -> Unit)? = null) {
    val m = Modifier.clip(RoundedCornerShape(50)).background(Color(0x99000000))
    Text(text, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium, color = Color.White,
        modifier = (if (onClick != null) m.focusRing(RoundedCornerShape(50)).clickable(onClick = onClick) else m).padding(horizontal = 12.dp, vertical = 6.dp))
}

/**
 * TV detail header, like the big streaming apps: the picture on the right fading into the page, and on the left the
 * logo (or name), year · length · genres · age rating, rating badges, the story and "Directed by".
 */
@Composable
private fun DetailHeroTv(vm: PlexViewModel, full: PlexItem, media: PlexItem, isSeries: Boolean, trailer: @Composable () -> Unit, onRate: () -> Unit) {
    val bg = MaterialTheme.colorScheme.background
    var fan by remember(full.ratingKey) { mutableStateOf<Fanart.Art?>(null) }
    if (Fanart.anyConfigured) LaunchedEffect(full.ratingKey) { fan = Fanart.bestForItem(full) }
    Box(Modifier.fillMaxWidth().height(470.dp)) {
        (fan?.background ?: vm.backdrop(full))?.let { art ->
            AsyncImage(model = art, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.align(Alignment.TopEnd).fillMaxWidth(0.72f).fillMaxHeight())
        }
        Box(Modifier.align(Alignment.TopEnd).fillMaxWidth(0.72f).fillMaxHeight()) { trailer() }
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to bg, 0.32f to bg.copy(alpha = 0.92f), 0.62f to bg.copy(alpha = 0.25f), 1f to Color.Transparent)))
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.7f to Color.Transparent, 1f to bg)))
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth(0.58f).padding(start = 48.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val logo = fan?.logo ?: full.clearLogo?.let { vm.image(it, 800, 300) }
            var logoShown by remember(logo) { mutableStateOf(false) }
            Box(Modifier.height(120.dp).fillMaxWidth(), contentAlignment = Alignment.BottomStart) {
                if (!logoShown) Text(full.displayTitle, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = Color.White,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (logo != null) AsyncImage(model = logo, contentDescription = full.displayTitle, contentScale = ContentScale.Fit, alignment = Alignment.BottomStart,
                    onSuccess = { logoShown = true }, modifier = Modifier.fillMaxSize())
            }
            if (full.type == "episode") Text("S${full.season} · E${full.index} · ${full.title}", color = Color.White, fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleMedium)
            // 1990   1h 42m   Comedy, Family   [PG]   [4K]
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val m = (full.duration / 60_000).toInt()
                listOfNotNull(
                    full.year.takeIf { it > 0 }?.toString(),
                    m.takeIf { it > 0 && !isSeries }?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" },
                    if (isSeries && full.leafCount > 0) Ui.tr("{0} episodes").replace("{0}", "${full.leafCount}") else null,
                    full.genres.take(2).joinToString(", ").ifEmpty { null },
                ).forEach { Text(it, color = Color(0xFFE6E6E6), style = MaterialTheme.typography.titleMedium) }
                full.contentRating?.let { OutlineTag(it) }
                if (full.is4k) OutlineTag("4K")
            }
            // IMDb 7.7   🍅 66%   🍿 80%   TMDB 7.5   ★ yours
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                full.ratings.forEach { RatingBadge(it) }
                Text(if (full.userRating > 0) "★ ${full.userRating.toInt()}/10" else "☆ " + Ui.tr("Rate"), color = Color.White, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).clickable(onClick = onRate).padding(horizontal = 8.dp, vertical = 2.dp))
            }
            (vm.detailOverview ?: full.summary ?: media.summary)?.let { summary ->
                val hide = Opt.bool("hide_spoilers", false) && media.type == "episode" && !media.watched
                Text(if (hide) Ui.tr("Description hidden until you watch it.") else summary, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge)
            }
            full.crew.filter { it.role == "Director" }.takeIf { it.isNotEmpty() }?.let { d ->
                Text(Ui.tr("Directed by {0}").replace("{0}", d.take(2).joinToString(", ") { it.name }), color = Color(0xFFBBBBBB),
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@Composable
private fun OutlineTag(text: String) {
    Text(text, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge,
        modifier = Modifier.border(1.5.dp, Color(0xCCFFFFFF), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 2.dp))
}

/** A score with its source's mark: IMDb's yellow tag, a tomato for critics, popcorn for the audience, TMDB's teal tag. */
@Composable
fun RatingBadge(r: PlexRating) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        when (r.source) {
            "imdb" -> Text("IMDb", color = Color.Black, fontWeight = FontWeight.Black, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xFFF5C518)).padding(horizontal = 5.dp, vertical = 1.dp))
            "tmdb" -> Text("TMDB", color = Color(0xFF0D253F), fontWeight = FontWeight.Black, style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Brush.horizontalGradient(listOf(Color(0xFF90CEA1), Color(0xFF01B4E4))))
                    .padding(horizontal = 5.dp, vertical = 1.dp))
            "rt" -> Text("🍅", style = MaterialTheme.typography.titleMedium)
            "rt-audience" -> Text("🍿", style = MaterialTheme.typography.titleMedium)
            else -> Text("★", color = Color.White, style = MaterialTheme.typography.titleMedium)
        }
        val v = when (r.source) {
            "imdb" -> "%.1f".format(r.value)
            "tmdb" -> "%.1f".format(r.value / 10)
            "rt", "rt-audience" -> "${r.value.toInt()}%"
            else -> r.label.substringAfterLast(' ')
        }
        Text(v, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun RoundAction(icon: String, label: String, onClick: () -> Unit) {
    Box(Modifier.size(52.dp).focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).background(Color(0xFF26272B))
        .clickable(onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Text(icon, style = MaterialTheme.typography.titleLarge)
    }
}


/** List view (Settings > Appearance > View Mode): poster, title, facts, ratings and a bit of the description. */
@Composable
private fun ListRow(vm: PlexViewModel, m: PlexItem, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().focusRing(RoundedCornerShape(10.dp)).clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(90.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
            vm.poster(m)?.let { AsyncImage(model = it, contentDescription = m.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            Badges(m)
        }
        Column(Modifier.weight(1f)) {
            Text(m.displayTitle, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(m.contentRating, m.year.takeIf { it > 0 }?.toString(),
                m.duration.takeIf { it > 0 && m.type == "movie" }?.let { d -> val mm = d / 60000; if (mm >= 60) "${mm / 60}h ${mm % 60}min" else "${mm}min" },
                m.leafCount.takeIf { it > 0 && m.type == "show" }?.let { "$it episodes" }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = Color(0xFFBBBBBB))
            if (m.ratings.isNotEmpty()) Text(m.ratings.take(3).joinToString("  ") { it.label }, style = MaterialTheme.typography.labelSmall)
            m.summary?.let { Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = Color(0xFF999999)) }
        }
    }
}


/** Trakt menus for this library: Trending, Popular, Anticipated, Most Watched..., and your own lists. Only titles you have. */
@Composable
private fun TraktLibTab(vm: PlexViewModel, lib: PlexLibrary) {
    val tv = rememberIsTv()
    val menus = vm.libTraktMenus(lib)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            menus.forEach { (id, label) -> PillChip(label, vm.libTraktMenu == id) { vm.selectLibTrakt(id) } }
        }
        // Shows: filter by TV network (HBO, Netflix, Adult Swim...).
        if (lib.type == "show" && !vm.libTraktMenu.startsWith("my:")) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PillChip("All networks", vm.libTraktNetwork == null) { vm.selectLibNetwork(null) }
                TraktApi.NETWORKS.forEach { n -> PillChip(n, vm.libTraktNetwork == n) { vm.selectLibNetwork(n) } }
            }
        }
        // Movies: filter by studio (Marvel Studios, Pixar, A24...).
        if (lib.type == "movie" && !vm.libTraktMenu.startsWith("my:")) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PillChip("All studios", vm.libTraktStudio == null) { vm.selectLibStudio(null) }
                TraktApi.STUDIOS.forEach { n -> PillChip(n, vm.libTraktStudio == n) { vm.selectLibStudio(n) } }
            }
        }
        when {
            vm.libTraktLoading && vm.libTraktItems.isEmpty() -> Text("Loading from Trakt…", modifier = Modifier.padding(16.dp))
            vm.libTraktItems.isEmpty() -> Text("Nothing from this list is in ${lib.title}.", modifier = Modifier.padding(16.dp))
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(if (tv) 130.dp else 110.dp),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(vm.libTraktItems.size) { i ->
                    val t = vm.libTraktItems[i]
                    val item = t.item ?: return@items
                    Column {
                        MediaCard(vm, item, Modifier.fillMaxWidth()) { vm.open(item) }
                        if (vm.libTraktMenu == "my:calendar") Text(t.subtitle, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
            }
        }
    }
}
