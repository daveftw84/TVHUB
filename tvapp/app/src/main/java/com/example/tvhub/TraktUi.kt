package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val TraktRed = Color(0xFFED1C24)
private val OnPlexGreen = Color(0xFF2ECC71)

/**
 * The Trakt hub: new and upcoming episodes of your shows, movies coming soon, your watchlist, collection
 * and lists, genres and decades, list discovery and search. Everything shows with its poster; titles on
 * your Plex server are marked and open there, the rest can be added to your watchlist, collection or a list,
 * or requested with Seerr.
 */
@Composable
fun TraktHub(vm: PlexViewModel, onBack: () -> Unit, onSearchPlex: () -> Unit) {
    val ctx = LocalContext.current
    remember { TraktAccount.load(ctx); true }
    val tv = rememberIsTv()
    var sheet by remember { mutableStateOf<Pair<TraktEntry, PlexItem?>?>(null) }
    var addToList by remember { mutableStateOf<TraktId?>(null) }
    var signIn by remember { mutableStateOf(false) }
    if (signIn) TraktSignInDialog { signIn = false; vm.selectTraktTab(vm.traktTab) }
    val tabs = TraktTab.values().filter { (TraktAccount.signedIn || !it.needsSignIn) && (it != TraktTab.MDBLIST || MdbList.key.isNotEmpty()) }
    val pinnable = vm.traktListOpen != null || vm.traktTab in setOf(TraktTab.GENRES, TraktTab.WATCHLIST, TraktTab.RECOMMENDED,
        TraktTab.COLLECTION, TraktTab.FAVORITES, TraktTab.COMING_SOON, TraktTab.NEW_SHOWS)

    Column(Modifier.fillMaxSize().background(Color(0xFF0B0B0F))) {
        // Header
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBack, modifier = Modifier.focusRing(ButtonShape)) { Text("←", style = MaterialTheme.typography.headlineSmall, color = Color.White) }
            Box(Modifier.size(28.dp).clip(RoundedCornerShape(50)).background(TraktRed), contentAlignment = Alignment.Center) {
                Text("T", color = Color.White, fontWeight = FontWeight.Black)
            }
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                Text("Trakt", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
                Text(if (TraktAccount.signedIn) "Signed in as ${TraktAccount.username}" else "Sign in to see your shows, new episodes and lists.",
                    style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!TraktAccount.signedIn) {
                Button(onClick = { signIn = true }, colors = ButtonDefaults.buttonColors(containerColor = TraktRed),
                    modifier = Modifier.focusRing(ButtonShape)) { Text("Sign in", color = Color.White) }
                Spacer(Modifier.width(6.dp))
            }
            FilterChip(selected = vm.traktOnlyPlex, onClick = { vm.toggleTraktOnlyPlex() }, label = { Text("Only on Plex") },
                modifier = Modifier.focusRing(RoundedCornerShape(8.dp)))
            Spacer(Modifier.width(6.dp))
            if (pinnable) TextButton(onClick = { vm.pinCurrentTraktView() }, modifier = Modifier.focusRing(ButtonShape)) { Text("📌 Pin to Home", color = Color.White) }
            // A parent can give an MDBList list to a child's profile (only titles that child may watch show there).
            val openList = vm.traktListOpen
            val kidProfiles = Profiles.all.filter { it.kids }
            if (!Profiles.kids && openList?.owner == "mdblist" && kidProfiles.isNotEmpty()) Box {
                var open by remember { mutableStateOf(false) }
                TextButton(onClick = { open = true }, modifier = Modifier.focusRing(ButtonShape)) { Text("🧸 " + Ui.tr("Pin for kids"), color = Color.White) }
                androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    kidProfiles.forEach { p ->
                        val on = vm.kidsPins(p.id).any { it.first == openList.id }
                        androidx.compose.material3.DropdownMenuItem(text = { Text((if (on) "✓ " else "") + p.name, color = Color.White) },
                            onClick = { open = false; vm.toggleKidsPin(p.id, openList.id, openList.name) })
                    }
                }
            }
            TextButton(onClick = onSearchPlex, modifier = Modifier.focusRing(ButtonShape)) { Text("🔍", color = Color.White) }
            TextButton(onClick = { android.widget.Toast.makeText(ctx, Ui.tr(Shortcuts.pin(ctx, "trakt", "Trakt")), android.widget.Toast.LENGTH_LONG).show() },
                modifier = Modifier.focusRing(ButtonShape)) { Text("⌂", color = Color.White) }
        }
        // Tabs
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(tabs.size) { i ->
                val t = tabs[i]
                val sel = vm.traktTab == t
                Text(t.label, color = if (sel) Color.Black else Color.White, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium,
                    modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
                        .background(if (sel) Color.White else Color(0x22FFFFFF)).clickable { vm.selectTraktTab(t) }
                        .padding(horizontal = 14.dp, vertical = 8.dp))
            }
        }
        // Tab controls
        when (vm.traktTab) {
            TraktTab.GENRES -> GenrePicker(vm)
            TraktTab.SEARCH, TraktTab.POPULAR_LISTS, TraktTab.TRENDING_LISTS ->
                if (vm.traktListOpen == null) SearchBox(vm, if (vm.traktTab == TraktTab.SEARCH) "Search movies and shows" else "Search all Trakt lists")
            else -> {}
        }
        vm.traktListOpen?.let { l ->
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(l.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color.White)
                    Text(listOfNotNull("${l.count} titles", l.owner?.takeIf { it != "me" }?.let { "by $it" }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
                }
                OutlinedButton(onClick = { MyChannels.make(l.name, MyChannels.Source("trakt_list", l.id, "Trakt list: ${l.name}")) },
                    modifier = Modifier.padding(end = 8.dp).focusRing(ButtonShape)) { Text("📺 Make a TV channel") }
                OutlinedButton(onClick = { vm.openTraktList(null) }, modifier = Modifier.focusRing(ButtonShape)) { Text("All lists") }
            }
        }
        vm.notice?.let { Text(it, color = Color(0xFFFFB4AB), modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        if (vm.traktLoading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp), color = TraktRed)

        LazyVerticalGrid(
            columns = GridCells.Adaptive(if (tv) 132.dp else 108.dp),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (vm.traktListOpen == null && vm.traktLists.isNotEmpty()) {
                items(vm.traktLists.size, span = { GridItemSpan(2) }) { i ->
                    val l = vm.traktLists[i]
                    ListTile(l) { vm.openTraktList(l) }
                }
            }
            items(vm.traktEntries.size) { i ->
                val e = vm.traktEntries[i]
                PosterTile(vm, e.first, e.second, tv) {
                    val item = e.second
                    if (item != null) vm.open(item) else sheet = e
                }
            }
        }
    }

    sheet?.let { (entry, item) ->
        TraktTitleSheet(vm, entry, item, onClose = { sheet = null }, onAddToList = { addToList = entry.id; sheet = null })
    }
    addToList?.let { id -> AddToTraktListDialog(vm, id) { addToList = null } }
}

@Composable
private fun GenrePicker(vm: PlexViewModel) {
    Column(Modifier.padding(vertical = 2.dp)) {
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { SmallChip("Movies", vm.traktGenreKind == "movies") { vm.setTraktGenre(kind = "movies") } }
            item { SmallChip("Shows", vm.traktGenreKind == "shows") { vm.setTraktGenre(kind = "shows") } }
            item { Spacer(Modifier.width(10.dp)) }
            item { SmallChip("Any decade", vm.traktDecade == null) { vm.setTraktGenre(decade = null) } }
            items(TraktApi.DECADES.size) { i -> val (v, l) = TraktApi.DECADES[i]; SmallChip(l, vm.traktDecade == v) { vm.setTraktGenre(decade = v) } }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { SmallChip("All genres", vm.traktGenre == null) { vm.setTraktGenre(genre = null) } }
            items(TraktApi.GENRES.size) { i -> val (v, l) = TraktApi.GENRES[i]; SmallChip(l, vm.traktGenre == v) { vm.setTraktGenre(genre = v) } }
        }
    }
}

@Composable
private fun SmallChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(label, color = if (selected) Color.White else Color(0xFFCCCCCC), fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        fontSize = 13.sp,
        modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
            .background(if (selected) TraktRed else Color(0x1AFFFFFF)).clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp))
}

@Composable
private fun SearchBox(vm: PlexViewModel, hint: String) {
    var q by remember(vm.traktTab) { mutableStateOf(vm.traktQuery) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text(hint) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { vm.searchTrakt(q) }),
            modifier = Modifier.weight(1f).focusRing(RoundedCornerShape(8.dp)))
        Spacer(Modifier.width(8.dp))
        Button(onClick = { vm.searchTrakt(q) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Search") }
        if (vm.traktQuery.isNotEmpty()) {
            Spacer(Modifier.width(6.dp))
            TextButton(onClick = { q = ""; vm.searchTrakt("") }, modifier = Modifier.focusRing(ButtonShape)) { Text("Clear") }
        }
    }
}

@Composable
private fun ListTile(l: TraktApi.UserList, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().height(86.dp).focusRing(shape, 1.04f).clip(shape)
        .background(Brush.linearGradient(listOf(Color(0xFF3A1C71), Color(0xFFD76D77))))
        .clickable(onClick = onClick).padding(12.dp), verticalArrangement = Arrangement.SpaceBetween) {
        Text(l.name, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull("${l.count} titles", l.owner?.takeIf { it != "me" }?.let { "by $it" }).joinToString(" · "),
            color = Color(0xDDFFFFFF), style = MaterialTheme.typography.bodySmall, maxLines = 1)
    }
}

@Composable
private fun PosterTile(vm: PlexViewModel, e: TraktEntry, item: PlexItem?, tv: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Column(Modifier.focusRing(shape, if (tv) 1.08f else 1f).clip(shape).clickable(onClick = onClick).padding(3.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(8.dp)).background(Color(0xFF1E1E24))) {
            val img = item?.let { vm.poster(it) } ?: e.poster
            if (img != null) AsyncImage(model = img, contentDescription = e.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Text(e.title, color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center).padding(8.dp))
            e.badge?.let {
                Text(it, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Black, maxLines = 1,
                    modifier = Modifier.align(Alignment.TopStart).padding(5.dp).clip(RoundedCornerShape(4.dp))
                        .background(if (it == "NEW" || it.startsWith("NEW ")) TraktRed else Color(0xCC000000)).padding(horizontal = 5.dp, vertical = 2.dp))
            }
            if (item != null) {
                Text("ON PLEX", color = Color.Black, fontSize = 9.sp, fontWeight = FontWeight.Black,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp).clip(RoundedCornerShape(4.dp))
                        .background(OnPlexGreen).padding(horizontal = 5.dp, vertical = 2.dp))
            }
        }
        Text(e.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 5.dp))
        Text(e.subtitle, color = Color(0xFF9A9AA5), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
    }
}

/** A title from Trakt: poster, details, and what you can do with it. */
@Composable
fun TraktTitleSheet(vm: PlexViewModel, e: TraktEntry, item: PlexItem?, onClose: () -> Unit, onAddToList: () -> Unit) {
    val scope = rememberCoroutineScope()
    val signed = TraktAccount.signedIn
    val list = vm.traktListOpen
    var request by remember { mutableStateOf("Request with Seerr") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(e.title, fontWeight = FontWeight.Bold) },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                (item?.let { vm.poster(it) } ?: e.poster)?.let {
                    AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.size(110.dp, 165.dp).clip(RoundedCornerShape(8.dp)))
                }
                Column(Modifier.heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    Text(e.subtitle, style = MaterialTheme.typography.bodySmall)
                    Text(if (item != null) "On your Plex server" else "Not on your Plex server",
                        color = if (item != null) OnPlexGreen else Color(0xFFAAAAAA), style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 4.dp))
                    Text(e.overview ?: "No description.", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(10.dp))
                    @Composable fun Action(label: String, go: () -> Unit) {
                        OutlinedButton(onClick = go, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).focusRing(ButtonShape)) { Text(label) }
                    }
                    if (item != null) Action("▶  Open on Plex") { onClose(); vm.open(item) }
                    if (signed) {
                        Action("＋  Add to Watchlist") { vm.traktSetWatchlist(e.id, true); onClose() }
                        Action("▦  Add to Collection") { vm.traktSetCollection(e.id, true); onClose() }
                        Action("☰  Add to a list…") { onAddToList() }
                        Action("♥  Favorite") { vm.traktSetFavorite(e.id, true); onClose() }
                        when (vm.traktTab) {
                            TraktTab.WATCHLIST -> Action("✕  Remove from Watchlist") { vm.traktSetWatchlist(e.id, false); onClose() }
                            TraktTab.COLLECTION -> Action("✕  Remove from Collection") { vm.traktSetCollection(e.id, false); onClose() }
                            TraktTab.FAVORITES -> Action("✕  Remove from Favorites") { vm.traktSetFavorite(e.id, false); onClose() }
                            TraktTab.HISTORY -> Action("↺  Remove from History") { vm.traktUnwatch(e.id); onClose() }
                            else -> {}
                        }
                        if (list != null && list.owner == "me") Action("✕  Remove from \"${list.name}\"") { vm.traktRemoveFromList(e.id, list); onClose() }
                        if (e.id.isShow) Action("⊘  Drop show (hide from Up Next)") { vm.traktDrop(e.id); onClose() }
                    }
                    if (item == null) {
                        val c2 = LocalContext.current
                        // Which services include it (TMDB's where-to-watch, with your TMDB key): those first, marked ✓.
                        var has by remember(e.id) { mutableStateOf<List<StreamingApps.App>>(emptyList()) }
                        LaunchedEffect(e.id) {
                            has = withContext(Dispatchers.IO) {
                                runCatching { Tmdb.streamingOn(e.id.isShow, e.id.imdb, e.id.tmdb).mapNotNull { StreamingApps.forProvider(it) }.distinct() }.getOrDefault(emptyList())
                            }
                        }
                        if (has.isNotEmpty()) Text(Ui.tr("Streaming on {0}").replace("{0}", has.joinToString(", ") { it.name }), color = OnPlexGreen,
                            style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 4.dp))
                        (has + StreamingApps.all.filter { StreamingApps.installed(c2, it) != null && it !in has }).forEach { app ->
                            Action("▶  Watch on ${app.name}" + if (app in has) "  ✓" else "") {
                                // Movies: when you come back, TV Hub asks whether you finished it (to mark it watched on Trakt).
                                if (!e.id.isShow && signed) StreamingApps.away = StreamingApps.Away(e.id, e.title, app.name, System.currentTimeMillis())
                                StreamingApps.search(c2, app, e.title)?.let { m -> android.widget.Toast.makeText(c2, Ui.tr(m), android.widget.Toast.LENGTH_LONG).show() }
                            }
                        }
                        Action("🔎  Where to watch (streaming & stores)") {
                            val q = java.net.URLEncoder.encode(e.title, "UTF-8")
                            try { c2.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.justwatch.com/us/search?q=$q"))
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
                        }
                    }
                    if (item == null && Seerr.configured && !Seerr.signedInToPlex) Text("Sign in to Plex to request titles.", style = MaterialTheme.typography.bodySmall)
                    if (item == null && ((Seerr.configured && Seerr.signedInToPlex) || PcHub.canRequest)) {
                        Action(request) {
                            request = "Requesting…"
                            scope.launch {
                                request = withContext(Dispatchers.IO) {
                                    runCatching {
                                        if (!(Seerr.configured && Seerr.signedInToPlex)) return@runCatching PcHub.request(e.title, e.year, !e.id.isShow,
                                            e.id.imdb, e.id.tmdb?.toIntOrNull(), e.id.tvdb?.toIntOrNull()) + " ✓"
                                        val r = Seerr.find(e.title, e.year, !e.id.isShow) ?: return@runCatching "Not found on Seerr"
                                        r.statusLabel ?: run { Seerr.request(r); "Requested ✓" }
                                    }.getOrElse { it.message ?: "Couldn't request" }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") } },
    )
}

/** "✨ Generate with AI": describe a list ("90s nostalgic action movies") and AI fills a new Trakt list with it. */
@Composable
fun AiPlaylistBox(vm: PlexViewModel) {
    var ask by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("✨ " + Ui.tr("Make a whole list with AI"), style = MaterialTheme.typography.labelLarge)
        OutlinedTextField(ask, { ask = it }, singleLine = true, placeholder = { Text(Ui.tr("e.g. 90s nostalgic action movies, Halloween binge")) },
            modifier = Modifier.fillMaxWidth().focusRing(RoundedCornerShape(8.dp)))
        Button(enabled = ask.isNotBlank() && !vm.aiListBusy, onClick = { vm.aiPlaylist(ask) }, modifier = Modifier.focusRing(ButtonShape)) {
            Text(if (vm.aiListBusy) Ui.tr("Making…") else Ui.tr("Generate with AI"))
        }
        vm.aiListStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color(0xFF9FD3FF)) }
    }
}

@Composable
fun AiPlaylistDialog(vm: PlexViewModel, onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, title = { Text(Ui.tr("New list with AI")) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { AiPlaylistBox(vm) } },
        confirmButton = { TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") } })
}

/** Pick one of your Trakt lists (or make a new one) to add a title to. */
@Composable
fun AddToTraktListDialog(vm: PlexViewModel, id: TraktId, onClose: () -> Unit) {
    LaunchedEffect(Unit) { vm.loadOwnTraktLists() }
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Add ${id.title} to…") },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                val lists = vm.ownTraktLists
                if (lists == null) Text("Loading your lists…")
                else if (lists.isEmpty()) Text("You don't have any lists yet. Make one below.", style = MaterialTheme.typography.bodySmall)
                lists?.forEach { l ->
                    Row(Modifier.fillMaxWidth().focusRing(RoundedCornerShape(8.dp)).clip(RoundedCornerShape(8.dp))
                        .clickable { vm.traktAddToList(id, l); onClose() }.padding(12.dp)) {
                        Text("☰", modifier = Modifier.width(28.dp)); Text(l.name, modifier = Modifier.weight(1f)); Text("${l.count}", color = Color(0xFF999999))
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(newName, { newName = it }, singleLine = true, placeholder = { Text("New list name") },
                        modifier = Modifier.weight(1f).focusRing(RoundedCornerShape(8.dp)))
                    Spacer(Modifier.width(6.dp))
                    Button(enabled = newName.isNotBlank(), onClick = { vm.traktCreateListAndAdd(id, newName.trim()); onClose() },
                        modifier = Modifier.focusRing(ButtonShape)) { Text("Make") }
                }
                if (Ai.any) {
                    Spacer(Modifier.height(14.dp))
                    AiPlaylistBox(vm)
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("Cancel") } },
    )
}

/**
 * One-tap Trakt sign-in, usable anywhere: a big code, a QR code to scan with your phone (opens
 * trakt.tv/activate), and on phones a button that copies the code and opens the page. Closes by itself
 * once Trakt says yes.
 */
@Composable
fun TraktSignInDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val tv = rememberIsTv()
    LaunchedEffect(Unit) { TraktAccount.load(ctx); if (!TraktAccount.signedIn && TraktAccount.pending == null) TraktAccount.startSignIn(ctx) }
    LaunchedEffect(TraktAccount.signedIn) { if (TraktAccount.signedIn) { kotlinx.coroutines.delay(1200); onClose() } }
    val code = TraktAccount.pending
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (TraktAccount.signedIn) "You're in ✓" else "Sign in to Trakt") },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
                when {
                    TraktAccount.signedIn -> Text("Signed in" + (TraktAccount.username?.let { " as $it" } ?: "") + ". Your shows, lists and recommendations are loading.")
                    code == null -> {
                        CircularProgressIndicator(color = TraktRed)
                        Text(TraktAccount.message ?: "Getting a code…", modifier = Modifier.padding(top = 10.dp))
                    }
                    else -> {
                        Text("1. Scan with your phone, or go to", style = MaterialTheme.typography.bodyMedium)
                        Text(code.url.removePrefix("https://"), fontWeight = FontWeight.Bold, color = TraktRed, style = MaterialTheme.typography.titleMedium)
                        val qr = remember(code.url) { SetupServer.qr(code.url) }
                        androidx.compose.foundation.Image(qr, contentDescription = "QR code", modifier = Modifier.padding(8.dp).size(if (tv) 190.dp else 160.dp).clip(RoundedCornerShape(8.dp)))
                        Text("2. Enter this code", style = MaterialTheme.typography.bodyMedium)
                        Text(code.userCode.chunked(4).joinToString(" "), fontWeight = FontWeight.Black, letterSpacing = 4.sp,
                            style = MaterialTheme.typography.displaySmall, modifier = Modifier.padding(vertical = 6.dp)
                                .border(2.dp, Color(0x55FFFFFF), RoundedCornerShape(10.dp)).padding(horizontal = 16.dp, vertical = 6.dp))
                        Text("3. Tap Yes on Trakt. This window closes by itself.", style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
                        TraktAccount.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp)) }
                        if (!tv) {
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = {
                                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                cm.setPrimaryClip(android.content.ClipData.newPlainText("Trakt code", code.userCode))
                                try { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(code.url))) } catch (_: Exception) {}
                            }, modifier = Modifier.focusRing(ButtonShape)) { Text("Copy code & open Trakt") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (!TraktAccount.signedIn) TraktAccount.cancelSignIn(); onClose() }, modifier = Modifier.focusRing(ButtonShape)) {
                Text(if (TraktAccount.signedIn) "Done" else "Cancel")
            }
        },
    )
}
