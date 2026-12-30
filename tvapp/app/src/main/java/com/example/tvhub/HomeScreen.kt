package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.Brush
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.focus.focusRequester
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

/**
 * The app's Home tab: Continue Watching (Trakt when signed in, otherwise Plex), recently watched
 * Live TV channels, recently played games, what's trending today, and your Trakt recommendations.
 */
@Composable
fun HomeScreen(
    live: LiveViewModel,
    plex: PlexViewModel,
    games: GamesViewModel,
    onWatchChannel: (Channel) -> Unit,
    onPlayPlex: (PlexItem) -> Unit,
    onOpenPlex: (PlexItem) -> Unit,
    onOpenGame: (Game) -> Unit,
    extraRows: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {},
    tube: YouTubeViewModel? = null,
    onOpenTube: (TubeVideo, Boolean) -> Unit = { _, _ -> },
    onGoTab: (String) -> Unit = {},
    onSearchLive: (String) -> Unit = {},
    onCatchup: (Channel, Programme) -> Unit = { _, _ -> },
) {
    val tv = rememberIsTv()
    plex.addonTitle?.let { m -> StremioTitle(plex, m) { plex.addonTitle = null }; return }
    var info by remember { mutableStateOf<HubTitle?>(null) }
    // Your Trakt shows and watchlist on Live TV: on now, in the next 4 hours, or aired today with catch-up.
    val tonight by androidx.compose.runtime.produceState(emptyList<Pair<Channel, Programme>>(), plex.traktFollowed, live.guideUpdatedAt) {
        value = if (plex.traktFollowed.isEmpty() || Profiles.kids) emptyList()
            else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { live.onTonight(plex.traktFollowed) }.getOrDefault(emptyList()) }
    }
    // Hold OK (or long-press) on Continue Watching: remove it, drop the show, or open it.
    var cwMenu by remember { mutableStateOf<HubTitle?>(null) }
    // "Catch me up": the spoiler-free recap of the episodes before this one (cached per episode).
    var recap by remember { mutableStateOf<Pair<String, String>?>(null) }
    val recapScope = androidx.compose.runtime.rememberCoroutineScope()
    recap?.let { (title, text) ->
        AlertDialog(onDismissRequest = { recap = null }, title = { Text("📝 " + title) },
            text = { Text(text, modifier = Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = { recap = null }, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") } })
    }
    cwMenu?.let { t ->
        AlertDialog(
            onDismissRequest = { cwMenu = null },
            title = { Text(t.title) },
            text = {
                Column {
                    Text(t.subtitle, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    @Composable fun CwOpt(label: String, go: () -> Unit) {
                        OutlinedButton(onClick = { cwMenu = null; go() }, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp).focusRing(ButtonShape)) { Text(label) }
                    }
                    t.item?.let { item -> CwOpt("▶  Play") { onPlayPlex(item) }; CwOpt("ⓘ  Open page") { onOpenPlex(item) } }
                    t.item?.takeIf { it.type == "episode" && it.showKey != null && (it.season > 1 || it.index > 1) && Ai.any && !Profiles.kids }?.let { ep ->
                        CwOpt("📝  " + Ui.tr("Catch me up (no spoilers)")) {
                            val name = ep.showTitle ?: t.title
                            recap = name to Ui.tr("Catching you up…")
                            recapScope.launch {
                                val out = runCatching { Recap.make(plex, ep.showKey!!, ep) }.getOrElse { Ui.tr("Couldn't make the recap: {0}", it.message ?: "error") }
                                recap = name to out
                            }
                        }
                    }
                    CwOpt("✕  Remove from Continue Watching") { plex.clearContinueWatching(t) }
                    t.traktId?.let { id -> if (id.isShow && TraktAccount.signedIn) CwOpt("⊘  Drop show (stop showing it)") { plex.traktDrop(id) } }
                }
            },
            confirmButton = { TextButton(onClick = { cwMenu = null }, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") } },
        )
    }
    var searching by remember { mutableStateOf(false) }
    var categories by remember { mutableStateOf(false) }
    var whoIs by remember { mutableStateOf(false) }
    // Section chips (All Sections / V.O.D / Live TV / Sports) and the rows you chose to show.
    var section by remember { mutableStateOf(0) }
    val hidden = Opt.set(Opt.HOME_HIDDEN)
    // Home is a landing page: what's going on right now (continue watching, new episodes, live TV and games on now,
    // YouTube, games, music). Every other row comes back with "Show every row" in the Home rows menu.
    val full = Opt.bool(HOME_ALL, false)
    fun show(c: HomeCategory) = c.name !in hidden && (full || c in LANDING)
    // Movies & TV need Plex; Live TV and Sports need a playlist. What isn't set up stays off Home.
    val hasVod = plex.hasAccount || SetupUi.showAll
    val hasLive = SetupUi.hasLive
    fun chipOn(i: Int) = when (i) { 1 -> hasVod; 2, 3 -> hasLive; else -> true }
    val vod = (section == 0 || section == 1) && hasVod
    val liveOn = (section == 0 || section == 2) && hasLive
    val sportsOn = (section == 0 || section == 3) && hasLive

    // Reload when Home is shown, when Plex comes online, and after signing in or out of Trakt.
    LaunchedEffect(plex.server, TraktAccount.signedIn, plex.libraries) { plex.loadHub(); plex.loadCustomRowItems(); plex.loadPinnedTitles(); if (plex.server != null) { plex.loadTasteRows(); plex.loadListRows() } }
    LaunchedEffect(plex.server, plex.hubContinue.size) {
        if (plex.server != null) plex.loadAiPicks(live.showMinutes.entries.sortedByDescending { it.value }.map { it.key })
    }
    LaunchedEffect(tube) { if (tube != null && tube.subscriptions.isNotEmpty() && tube.feed.isEmpty()) tube.loadFeed() }

    // TV: about five and a half posters across the screen, big enough to read from the sofa.
    val posterW: Dp = if (tv) 140.dp else 110.dp
    // TV: the Netflix-style spotlight (the focused title's backdrop, logo and story fill the top; rows glide).
    val spot = tv && Spotlight.on && hasVod
    // With the spotlight, Home runs under the TV's top bar (App.kt); its own pages start below it.
    val barPad = if (spot) TopBarHeight else 0.dp
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val launcherOn = remember { AppLauncher.enabled(ctx) } || Opt.bool(AppLauncher.SHOW_ROW, false)
    var apps by remember { mutableStateOf<List<AppLauncher.App>>(emptyList()) }
    LaunchedEffect(launcherOn, AppLauncher.changed, Opt.bool(AppLauncher.SHOW_ROW, false)) { if (launcherOn) apps = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { AppLauncher.apps(ctx) } }
    // Refreshes the learned rows every few minutes.
    var minuteTick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(5 * 60_000L); minuteTick++ } }
    // Off the main thread: both walk every channel's guide (thousands on big playlists).
    val homeOnNow by produceState(emptyList<Pair<Channel, Programme>>(), minuteTick, live.guideUpdatedAt, liveOn) {
        value = if (!liveOn) emptyList() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { live.yourShowsOnNow() }.getOrDefault(emptyList()) }
    }
    val homeUsual by produceState(emptyList<Channel>(), minuteTick, live.guideUpdatedAt, liveOn) {
        value = if (!liveOn) emptyList() else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { live.usuallyNow() }.getOrDefault(emptyList()) }
    }
    // Shows you follow (Trakt / Plex) so Live TV can spot them in the guide.
    LaunchedEffect(plex.hubContinue, plex.hubNewEpisodes, plex.hubUpcoming) {
        live.followTitles = (plex.hubContinue + plex.hubNewEpisodes + plex.hubUpcoming)
            .filter { it.traktId?.isShow == true || it.item?.type == "episode" || it.item?.type == "show" }.map { it.title }.toSet()
    }
    // Titles not known to be on Plex: ask the server when picked. On it: its page (or play); not on it: the info
    // page (where to watch, Trakt, add-ons, request).
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var looking by remember { mutableStateOf<String?>(null) }
    val resolve: (HubTitle, Boolean) -> Unit = { t, play ->
        val known = t.item
        if (known != null) { if (play) onPlayPlex(known) else onOpenPlex(known) }
        else if (looking == null) {
            looking = t.title
            scope.launch {
                val found = runCatching { plex.findOnServer(t.title, t.subtitle.take(4).toIntOrNull() ?: 0, t.traktId) }.getOrNull()
                looking = null
                when {
                    found == null -> info = t
                    play -> onPlayPlex(found)
                    else -> onOpenPlex(found)
                }
            }
        }
    }
    val onTitle: (HubTitle) -> Unit = { t ->
        val item = t.item
        when {
            item == null -> resolve(t, false)
            t.resume && Opt.str("continue_action", "play") == "play" -> onPlayPlex(item)
            else -> onOpenPlex(item)
        }
    }

    LaunchedEffect(Buttons.searchRequested) { if (Buttons.searchRequested) { searching = true; Buttons.searchRequested = false } }
    // A title card picked on the TV's own home screen: its page here.
    LaunchedEffect(HomeOpen.title) { HomeOpen.title?.let { HomeOpen.title = null; resolve(it, false) } }
    LaunchedEffect(Buttons.homeRowsRequested) { if (Buttons.homeRowsRequested) { categories = true; Buttons.homeRowsRequested = false } }
    if (searching) {
        androidx.activity.compose.BackHandler { searching = false }
        Box(Modifier.padding(top = barPad)) {
            UniversalSearch(live, plex, games, posterW, onClose = { searching = false },
                onWatchChannel = onWatchChannel, onOpenPlex = onOpenPlex, onOpenGame = onOpenGame, tube = tube, onOpenTube = onOpenTube)
        }
        return
    }
    // "See All" on a row: the whole row as a grid of posters with their names.
    SeeAll.open?.let { (title, list) ->
        androidx.activity.compose.BackHandler { SeeAll.open = null }
        Column(Modifier.fillMaxSize().padding(top = barPad)) {
            Text(plainTitle(title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 14.dp))
            androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                androidx.compose.foundation.lazy.grid.GridCells.Adaptive(posterW + 4.dp),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(list.size) { i -> val t = list[i]; PosterCard(t, posterW, caption = true) { onTitle(t) } }
            }
        }
        info?.let { t -> TitleInfoDialog(t, plex, live, onWatchChannel, onOpenPlex) { info = null } }
        return
    }

    // First run: nothing set up yet.
    var setup by remember { mutableStateOf(false) }
    if (setup) {
        androidx.activity.compose.BackHandler { setup = false }
        Column(Modifier.fillMaxSize().padding(top = barPad).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("←", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.focusRing(RoundedCornerShape(50))
                    .clip(RoundedCornerShape(50)).clickable { setup = false }.padding(8.dp))
                Text("Manage Playlists", style = MaterialTheme.typography.headlineSmall)
            }
            PlaylistsManager(live)
        }
        return
    }
    // Nothing set up: the welcome page, unless there's already something to show (trending titles need no sign-in).
    val notSetUp = !hasLive && !hasVod
    if (notSetUp) {
        Box(Modifier.padding(top = barPad)) { Welcome(onAdd = { setup = true }, onPlex = { SetupUi.open(SetupStep.PLEX) }, onGames = { onGoTab("GAMES") }) }
        return
    }

    val recentGames = games.recentGames
    val channels = live.recentChannels
    val favs = live.favoriteChannels
    val nothing = plex.hubContinue.isEmpty() && channels.isEmpty() && recentGames.isEmpty() && plex.hubSections.isEmpty()

    // The big picture at the top starts on what you were watching, else what's trending (no sign-in needed).
    if (spot) LaunchedEffect(plex.hubContinue, plex.hubTrending, plex.hubTrendingMovies, plex.hubDynamic) {
        if (Spotlight.title == null) Spotlight.title = (plex.hubContinue + plex.hubTrending + plex.hubDynamic.flatMap { it.second } +
            plex.hubTrendingMovies + plex.hubTrendingShows).firstOrNull()
    }
    // Read through derivedStateOf: every focus move changes the title, which redrew all of Home on each press.
    val hasSpot by androidx.compose.runtime.remember { derivedStateOf { Spotlight.title != null } }
    Box(Modifier.fillMaxSize()) {
    if (spot) SpotlightBackdrop(plex)
    Column(Modifier.fillMaxSize()) {
    // The billboard: the focused title's logo, details, story, and Play / More info (search, language and Home rows are in the top bar).
    if (spot) Box(Modifier.fillMaxWidth()) {
        if (hasSpot) SpotlightInfo(plex, Modifier.padding(start = 40.dp, top = barPad + 6.dp, end = 24.dp).height(206.dp),
            onPlay = { t -> resolve(t, true) },
            onInfo = { t -> resolve(t, false) })
    }
    // TV: the row you move to sits low enough that its title is clear of the faded top edge.
    val homeRowPivot = with(androidx.compose.ui.platform.LocalDensity.current) { remember { rowPivot(84.dp.toPx()) } }
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides
        (if (spot) homeRowPivot else androidx.compose.foundation.gestures.LocalBringIntoViewSpec.current)) {
    LazyColumn(
        // Under the billboard, the row above the one you're on fades out at the top edge instead of being cut in half.
        (if (spot) Modifier.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0f to Color.Transparent, (8.dp.toPx() / size.height).coerceIn(0f, 1f) to Color.Transparent,
                    (40.dp.toPx() / size.height).coerceIn(0f, 1f) to Color.Black),
                    blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
            } else Modifier).fillMaxSize(),
        contentPadding = PaddingValues(vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        // Phones: a slim top bar (name, search, language, settings) and plain text tabs, like the big streaming apps.
        if (!tv) item {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("TV HUB", fontWeight = FontWeight.Black, letterSpacing = 2.sp, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                @Composable fun Ico(go: () -> Unit, content: @Composable () -> Unit) {
                    Box(Modifier.clip(RoundedCornerShape(50)).clickable(onClick = go).padding(10.dp), contentAlignment = Alignment.Center) { content() }
                }
                Ico({ searching = true }) { androidx.compose.material3.Icon(HubIcons.Search, contentDescription = "Search", modifier = Modifier.size(22.dp)) }
                Ico({ scope.launch { plex.surprise()?.let { onOpenPlex(it) } } }) { Text("🎲", style = MaterialTheme.typography.titleMedium) }
                Ico({ LangQuick.open = true }) { Text(LangQuick.current().substringBefore(' '), style = MaterialTheme.typography.titleMedium) }
                Ico({ categories = true }) { androidx.compose.material3.Icon(HubIcons.Settings, contentDescription = "Home rows", modifier = Modifier.size(22.dp)) }
                Profiles.active?.takeIf { Profiles.all.size > 1 }?.let { p ->
                    Box(Modifier.padding(start = 4.dp).clip(RoundedCornerShape(50)).clickable { whoIs = true }) { ProfileAvatar(p, 30) }
                }
            }
        }
        if (!tv) item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                listOf("All", "Movies & TV", "Live TV", "Sports").forEachIndexed { i, name ->
                    if (chipOn(i)) Text(name, color = if (section == i) Color.White else Color(0xFFA3A3A8),
                        fontWeight = if (section == i) FontWeight.Bold else FontWeight.Normal, style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { section = i }.padding(horizontal = 8.dp, vertical = 6.dp))
                }
            }
        }
        if (!spot && tv) item {   // TV with the spotlight: search, language and settings sit at the top right instead
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column {
                    if (!tv) Text("Home", style = MaterialTheme.typography.headlineMedium)   // TV: the side menu already says where you are
                    if (Playlists.all.size > 1) {
                        var pick by remember { mutableStateOf(false) }
                        Text((Playlists.active?.name ?: "Playlist") + "  ⌄", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.focusRing(RoundedCornerShape(6.dp)).clip(RoundedCornerShape(6.dp)).clickable { pick = true }.padding(vertical = 2.dp))
                        androidx.compose.material3.DropdownMenu(expanded = pick, onDismissRequest = { pick = false }) {
                            Playlists.all.forEach { p ->
                                androidx.compose.material3.DropdownMenuItem(text = { Text(p.name + if (p.id == Playlists.active?.id) "  ✓" else "") },
                                    onClick = { pick = false; live.usePlaylist(p.id) })
                            }
                        }
                    }
                }
                Box(
                    Modifier.weight(1f).height(44.dp)
                        .focusRing(RoundedCornerShape(50))
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { searching = true }
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Icon(HubIcons.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(12.dp))
                        Text("Search movies, shows, Live TV and games", color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (plex.hubLoading && !tv) {
                    Text("Updating…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // 🎲 Surprise me: a well-rated movie or show from your Plex you haven't watched yet.
                Text("🎲", style = MaterialTheme.typography.titleMedium, modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
                    .clickable { scope.launch { plex.surprise()?.let { onOpenPlex(it) } } }.padding(10.dp))
                // One tap language switch (Español, Hindi, Korean...): no digging through settings.
                Text(LangQuick.current(), style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = Modifier.focusRing(RoundedCornerShape(50))
                    .clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.surfaceVariant).clickable { LangQuick.open = true }
                    .padding(horizontal = 12.dp, vertical = 8.dp))
                Box(Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).clickable { categories = true }.padding(10.dp)) {
                    androidx.compose.material3.Icon(HubIcons.Settings, contentDescription = "Home rows", modifier = Modifier.size(22.dp))
                }
                // Profile: tap to switch (Who's watching?).
                Profiles.active?.takeIf { Profiles.all.size > 1 }?.let { p ->
                    Box(Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).clickable { whoIs = true }) { ProfileAvatar(p, 36) }
                }
            }
        }
        if (!spot && tv) item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(horizontal = 20.dp)) {
                val names = listOf("All", "Movies & TV", "Live TV", "Sports")
                items(names.indices.filter(::chipOn)) { i -> PillChip(names[i], section == i) { section = i } }
            }
        }

        // Phones: a big poster at the top with My List, Play and Info (what you were watching, else what's trending).
        val billboard = if (tv) null else (plex.hubContinue + plex.hubTrending + plex.hubDynamic.flatMap { it.second } +
            plex.hubTrendingMovies + plex.hubTrendingShows).firstOrNull { it.poster != null }
        // A championship (Super Bowl, Finals, World Cup final) live or later today takes the top spot.
        if (!Profiles.kids && live.channels.isNotEmpty()) item(key = "tentpole") { TentpoleSpot(live, onWatchChannel) }
        if (billboard != null && vod) item(key = "billboard") {
            PhoneBillboard(billboard, plex,
                onPlay = { t -> resolve(t, true) },
                onInfo = { t -> resolve(t, false) })
        }
        // ✨ Claude's picks for you (with your own Anthropic key): personal rows, each with its reason.
        // The best of "Pick 3 you like": one row on Home.
        if (vod && show(HomeCategory.AI_PICKS)) plex.personalRows.firstOrNull()?.let { row ->
            item(key = "taste:" + row.title) { HubRow(row.title, row.reason, row.cards.size, all = row.cards) { items(row.cards) { t -> PosterCard(t, posterW) { onTitle(t) } } } }
        }
        if (vod && show(HomeCategory.AI_PICKS)) plex.hubAi.forEachIndexed { ri, row ->
            val cards = plex.aiCards(row.cards)
            if (cards.isNotEmpty()) item(key = "ai:$ri:" + row.title) { HubRow("✨ " + row.title, Ui.tr("AI pick") + " · " + row.reason, cards.size, all = cards,
                onSave = if (TraktAccount.signedIn) ({ plex.saveRowAsTraktList(row.title, cards) }) else null) { items(cards) { t -> PosterCard(t, posterW, badge = plex.aiBadge(t)) { Habits.picked(row.title, t.title); onTitle(t) } } } }
        }
        // The season's rows (Holiday in December...) and today's rotating picks: new every visit.
        if (vod && show(HomeCategory.TRENDING_ROWS)) plex.hubDynamic.forEachIndexed { ri, (title, cards) ->
            item(key = "dyn:$ri:$title") { HubRow(title, if (title.startsWith("🎲")) "changes every visit" else "this season", cards.size, all = cards) { items(cards) { t -> PosterCard(t, posterW) { onTitle(t) } } } }
        }
        // Trending right now on Trakt: movies and TV shows ("ON PLEX" ones play; the rest can be added or requested).
        if (vod && show(HomeCategory.TRENDING_ROWS)) {
            // TV: today's top 10 movies with big numbers beside the posters.
            if (tv && plex.hubTrendingMovies.size >= 5) item {
                HubRow("Top 10 Movies Today", all = plex.hubTrendingMovies.take(10)) {
                    items(plex.hubTrendingMovies.take(10).size) { i -> val t = plex.hubTrendingMovies[i]; Top10Card(i + 1, t, posterW) { onTitle(t) } }
                }
            }
            if (plex.hubTrendingMovies.isNotEmpty()) item {
                HubRow("Trending Movies", if (plex.trendingNote == "MDBList") "this week on MDBList" else "on TMDB today", plex.hubTrendingMovies.size, all = plex.hubTrendingMovies) { items(plex.hubTrendingMovies) { t -> PosterCard(t, posterW) { onTitle(t) } } }
            }
            if (plex.hubTrendingShows.isNotEmpty()) item {
                HubRow("Trending TV Shows", if (plex.trendingNote == "MDBList") "this week on MDBList" else "on TMDB today", plex.hubTrendingShows.size, all = plex.hubTrendingShows) { items(plex.hubTrendingShows) { t -> PosterCard(t, posterW) { onTitle(t) } } }
            }
        }

        // Not set up yet, but trending rows are showing (posters first, like the big apps): one line on how to get your own things here.
        if (notSetUp) item(key = "setup") {
            val msg = "Add your playlist for Live TV, or sign in to Plex for your movies and shows."
            val box = Modifier.fillMaxWidth().padding(horizontal = 20.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF18181B))
                .padding(horizontal = 16.dp, vertical = 12.dp)
            @Composable fun SetupButtons() {
                androidx.compose.material3.Button(onClick = { setup = true }, modifier = Modifier.focusRing(ButtonShape)) { Text("Add a playlist") }
                OutlinedButton(onClick = { SetupUi.open(SetupStep.PLEX) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Sign in to Plex") }
            }
            if (tv) Row(box, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(msg, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                SetupButtons()
            } else Column(box) {
                Text(msg, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { SetupButtons() }
            }
        }

        // Hero carousel: what's trending (Trakt), swipe or scroll through.
        // Trending movies and shows, taking turns.
        val trending = plex.hubTrending
        if (vod && show(HomeCategory.TRENDING) && Opt.bool("show_hero", true) && !spot && trending.isNotEmpty()) item {
            val pager = androidx.compose.foundation.pager.rememberPagerState { trending.size }
            Column {
                SectionTitle("Trending V.O.D", note = "Trakt")
                Spacer(Modifier.height(10.dp))
                androidx.compose.foundation.pager.HorizontalPager(pager, contentPadding = PaddingValues(horizontal = 20.dp),
                    pageSpacing = 12.dp) { i ->
                    val t = trending[i]
                    Box(Modifier.fillMaxWidth().height(if (tv) 260.dp else 200.dp).focusRing(RoundedCornerShape(18.dp))
                        .clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant).clickable { onTitle(t) }) {
                        AsyncImage(model = t.item?.let { plex.backdrop(it) } ?: t.poster, contentDescription = null,
                            contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(Color.Transparent, Color(0xDD000000)))))
                        Column(Modifier.align(Alignment.BottomStart).padding(16.dp)) {
                            Text(if (t.item?.type == "movie") "MOVIE" else "SERIES", style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFBDBDBD), letterSpacing = 1.5.sp)
                            Text(t.title, style = MaterialTheme.typography.headlineSmall, color = Color.White, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            Text(t.subtitle + if (t.item != null) " · In your library" else "", color = Color(0xFFCCCCCC),
                                style = MaterialTheme.typography.bodySmall, maxLines = 1)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.Center) {
                    repeat(trending.size) { i ->
                        Box(Modifier.padding(3.dp).size(if (i == pager.currentPage) 8.dp else 6.dp).clip(RoundedCornerShape(50))
                            .background(if (i == pager.currentPage) Color.White else Color(0xFF666666)))
                    }
                }
            }
        }

        // My Channels: the user's own channels with what's on now.
        if (full && MyChannels.mine.isNotEmpty()) item {
            HubRow("My Channels") {
                items(MyChannels.mine.distinctBy { "mc:" + it.id }, key = { "mc:" + it.id }) { d ->
                    var now by remember(d.id) { mutableStateOf<MyChannels.Slot?>(null) }
                    LaunchedEffect(d.id) { now = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { MyChannels.slots(ctx, plex, MyChannels.liveSource(), d).let { l -> l.getOrNull(MyChannels.now(d, l).first) } }.getOrNull() } }
                    Column(Modifier.width(if (tv) 220.dp else 170.dp).focusRing(CardShape, 1.06f).clip(CardShape).background(Color(0xFF1E1F24))
                        .clickable { MyChannels.pendingWatch = d; plex.showChannels = true; onGoTab("LIBRARY") }) {
                        AsyncImage(model = now?.thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                        Text("📺 " + d.name, maxLines = 1, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                        Text(now?.let { it.title + " · " + it.sub } ?: "…", maxLines = 1, style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFAAAAAA), modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 4.dp))
                    }
                }
            }
        }
        // Live on Twitch (with the user's Twitch app keys).
        if (show(HomeCategory.STREAMING) && !Profiles.kids && Twitch.configured) item {
            var lives by remember { mutableStateOf<List<Twitch.Live>>(emptyList()) }
            LaunchedEffect(Unit) { lives = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Twitch.top(null, 20) }.getOrDefault(emptyList()) } }
            if (lives.isNotEmpty()) HubRow("Live on Twitch") {
                items(lives.distinctBy { "tw:" + it.login }, key = { "tw:" + it.login }) { l ->
                    Column(Modifier.width(if (tv) 220.dp else 170.dp).focusRing(CardShape, 1.06f).clip(CardShape).clickable { Twitch.open(ctx, l.login) }) {
                        AsyncImage(model = l.thumb, contentDescription = l.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                        Text(l.name + " · " + l.game, maxLines = 1, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(4.dp))
                    }
                }
            }
        }
        // Netflix, Hulu, Prime Video, Crunchyroll...: one press away (also on Movies and TV Shows).
        if (show(HomeCategory.STREAMING) && !Profiles.kids) item {
            HubRow("Streaming Apps") {
                items(StreamingApps.forMode.distinctBy { "sa:" + it.name }, key = { "sa:" + it.name }) { a ->
                    val have = remember(a.name) { StreamingApps.installed(ctx, a) != null }
                    Box(Modifier.width(if (tv) 170.dp else 130.dp).aspectRatio(16f / 9f).focusRing(CardShape, 1.06f).clip(CardShape)
                        .background(Color(a.color)).clickable { StreamingApps.open(ctx, a)?.let { m -> android.widget.Toast.makeText(ctx, Ui.tr(m), android.widget.Toast.LENGTH_SHORT).show() } },
                        contentAlignment = Alignment.Center) {
                        Text(a.name, color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
                        if (!have) Text("Get", color = Color.White, style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color(0x66000000)).padding(horizontal = 6.dp))
                    }
                }
            }
        }
        // New & Popular on each service: on your Plex it plays here, otherwise it opens in that service's own app.
        if (vod && show(HomeCategory.SERVICE_ROWS) && !Profiles.kids) plex.hubServices.forEachIndexed { ri, (service, cards) ->
            item(key = "svc:$ri:$service") {
                HubRow("New & Popular on $service", "opens in the $service app", all = cards) {
                    items(cards) { t ->
                        PosterCard(t, posterW) {
                            val item = t.item
                            if (item != null) onOpenPlex(item) else resolve(t, false)   // on Plex after all? Else watch on the service, or add it on Trakt
                        }
                    }
                }
            }
        }
        // Launcher mode: your other apps.
        if (show(HomeCategory.APPS) && launcherOn) item {
            HubRow("Apps", count = apps.size) {
                item(key = "app:all") {
                    Column(Modifier.width(if (tv) 180.dp else 140.dp)) {
                        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).focusRing(CardShape, 1.06f).clip(CardShape).background(Color(0xFF3A3A48))
                            .clickable { AppsUi.open = "all" }, contentAlignment = Alignment.Center) { Text("All apps ›", style = MaterialTheme.typography.titleMedium) }
                        Text("Search, games, hide, uninstall", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                }
                items(apps.distinctBy { "app:" + it.pkg }, key = { "app:" + it.pkg }) { a ->
                    Column(Modifier.width(if (tv) 180.dp else 140.dp)) {
                        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).focusRing(CardShape, 1.06f).clip(CardShape).background(Color(0xFF2A2A30))
                            .clickable { AppLauncher.open(ctx, a.pkg) }, contentAlignment = Alignment.Center) {
                            a.icon?.let { androidx.compose.foundation.Image(it, contentDescription = a.label, modifier = Modifier.fillMaxSize().padding(8.dp)) }
                                ?: Text(a.label, textAlign = TextAlign.Center)
                        }
                        Text(a.label, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        // Titles you pinned from the title menu.
        val pins = plex.pinnedTitles.filterNot { plex.isHidden(it) }
        if (full && vod && pins.isNotEmpty()) item(key = "pinnedtitles") {
            HubRow("📌 Pinned", null, pins.size, all = pins) { items(pins) { t -> PosterCard(t, posterW) { onTitle(t) } } }
        }
        // Rows you pinned from the Trakt page (any Trakt or MDBList list, genre, watchlist...).
        plex.customRows.filter { !it.rotate || it == plex.rotatingPick }.forEach { row ->
            val cards = plex.customRowItems[row].orEmpty()
            if (full && vod && cards.isNotEmpty()) item(key = "custom:" + row.type + row.id) {
                HubRow(row.name, "pinned", cards.size, all = cards) { items(cards) { t -> PosterCard(t, posterW, keep = plex.keepsWatched(row)) { onTitle(t) } } }
            }
        }
        // Your own MDBList lists (with your own MDBList key). Public MDBList lists never show on Home.
        val pinnedNames = plex.customRows.map { it.name }.toSet()
        plex.ownMdbRows.filter { it.title !in pinnedNames }.take(3).forEachIndexed { ri, row ->
            val cards = row.cards.filterNot { plex.isHidden(it) }
            if (full && vod && cards.size >= 3) item(key = "ownmdb:$ri:" + row.title) {
                HubRow(row.title, "MDBList", cards.size, all = cards) { items(cards) { t -> PosterCard(t, posterW) { onTitle(t) } } }
            }
        }
        val contMovies = plex.hubContinue.filter { it.item?.type == "movie" }
        val contShows = plex.hubContinue.filter { it.item?.type != "movie" }
        val empties = section != 0      // a chosen section shows its empty rows too, with a way to fill them
        val goVod = listOf("Go to Movies" to { onGoTab("MOVIES") }, "Go to TV Shows" to { onGoTab("SHOWS") })
        // Landing page: one Continue Watching row (movies and episodes together), first.
        // Up Next: what you're in the middle of, shows with a NEW EPISODE first, then this week's episodes ("Airs …").
        val upNext = plex.hubUpNext
        if (!full && vod && (show(HomeCategory.CONTINUE_MOVIES) || show(HomeCategory.CONTINUE_SHOWS)) && upNext.isNotEmpty()) item(key = "cont") {
            HubRow("Continue Watching & New Episodes", "from ${plex.hubContinueFrom}", upNext.size, all = upNext) {
                // 16:9 cards with the episode's own still (S·E and name under it), like a streaming app's Continue Watching.
                items(upNext) { t -> PosterCard(t, posterW * 1.9f, keep = true, onLongClick = { if (t in plex.hubContinue || t.item?.type == "episode") cwMenu = t },
                    badge = plex.upNextBadge(t), caption = true, wide = t.item?.let { plex.landscape(it) }, forceWide = true) { onTitle(t) } }
            }
        }
        // My List (your Trakt watchlist) and your own Trakt lists.
        if (vod && show(HomeCategory.MY_LIST) && plex.hubMyList.isNotEmpty()) item(key = "mylist") {
            HubRow("My List", "Trakt watchlist", plex.hubMyList.size, all = plex.hubMyList) {
                items(plex.hubMyList) { t -> PosterCard(t, posterW) { onTitle(t) } }
            }
        }
        if (vod && show(HomeCategory.MY_LISTS)) plex.hubUserLists.forEachIndexed { ri, row ->
            item(key = "ul:$ri:" + row.title) { HubRow(row.title, row.reason, row.cards.size, all = row.cards) { items(row.cards) { t -> PosterCard(t, posterW) { onTitle(t) } } } }
        }
        // New episodes of your shows: ready-to-play ones lead. (On the landing page they're in Up Next above.)
        if (full && vod && show(HomeCategory.NEW_EPISODES) && plex.hubNewEpisodes.isNotEmpty()) item {
            HubRow("New Episodes", "your shows · last 10 days", plex.hubNewEpisodes.size, all = plex.hubNewEpisodes) {
                items(plex.hubNewEpisodes) { t -> PosterCard(t, posterW, keep = true) { onTitle(t) } }
            }
        }
        if (full && vod && show(HomeCategory.CONTINUE_MOVIES) && (contMovies.isNotEmpty() || empties)) item {
            if (contMovies.isEmpty()) EmptyRow("Continue Watching Movies", "Watch your first movie to populate this category", goVod)
            else HubRow("Continue Watching Movies", "from ${plex.hubContinueFrom}", contMovies.size, all = contMovies) {
                items(contMovies) { t -> PosterCard(t, posterW, keep = true, onLongClick = { cwMenu = t }) { onTitle(t) } }
            }
        }
        if (full && vod && show(HomeCategory.CONTINUE_SHOWS) && (contShows.isNotEmpty() || empties)) item {
            if (contShows.isEmpty()) EmptyRow("Continue Watching TV Shows", "Watch your first episode to populate this category", goVod)
            else HubRow("Continue Watching TV Shows", "from ${plex.hubContinueFrom}", contShows.size, all = contShows) {
                items(contShows) { t -> PosterCard(t, posterW, keep = true, onLongClick = { cwMenu = t }) { onTitle(t) } }
            }
        }

        if (vod && show(HomeCategory.UPCOMING_EPISODES) && plex.hubUpcoming.isNotEmpty()) item {
            HubRow("Coming Up on Your Shows", "next 14 days", plex.hubUpcoming.size, all = plex.hubUpcoming) {
                items(plex.hubUpcoming) { t -> PosterCard(t, posterW, keep = true) { info = t } }
            }
        }
        if (vod && show(HomeCategory.COMING_SOON) && plex.hubComingSoon.isNotEmpty()) item {
            HubRow("Coming Soon to Theaters", "TMDB", plex.hubComingSoon.size, all = plex.hubComingSoon) {
                items(plex.hubComingSoon) { t -> PosterCard(t, posterW) { info = t } }
            }
        }
        if (show(HomeCategory.UP_NEXT) && tonight.isNotEmpty()) item {
            HubRow("On Live TV Tonight", "your Trakt shows and watchlist") {
                items(tonight) { (ch, p) -> LiveShowCard(live, ch, p, onWatch = { onWatchChannel(ch) }, onReplay = { onCatchup(ch, p) }) }
            }
        }
        if (vod && show(HomeCategory.UP_NEXT) && plex.hubCalendar.isNotEmpty()) item {
            HubRow("On TV This Week", "your shows on Trakt", all = plex.hubCalendar) {
                items(plex.hubCalendar) { t -> PosterCard(t, posterW, keep = true) { onTitle(t) } }
            }
        }

        val goLive = listOf("Go to Live TV" to { onGoTab("LIVE") })
        // Learned from what you watch: shows you like that are on now, and channels you usually watch at this hour.
        if (liveOn && show(HomeCategory.SHOWS_ON_NOW)) {
            val onNow = homeOnNow
            if (onNow.isNotEmpty()) item {
                HubRow("Your Shows on Live TV", "on now and starting soon", onNow.size) {
                    items(onNow) { (ch, p) -> LiveShowCard(live, ch, p, onWatch = { onWatchChannel(ch) }, onReplay = { onCatchup(ch, p) }) }
                }
            }
        }
        if (liveOn && show(HomeCategory.USUAL_NOW)) {
            val usual = homeUsual
            if (usual.isNotEmpty()) item {
                HubRow("Usually Watched Around Now", "learned from your viewing", usual.size) {
                    items(usual.distinctBy { "usual:" + it.key }, key = { "usual:" + it.key }) { ch -> ChannelCard(ch, live.nowNext(ch).first?.title, tv) { onWatchChannel(ch) } }
                }
            }
        }
        if (liveOn && show(HomeCategory.LAST_CHANNELS) && channels.isEmpty() && empties) item {
            EmptyRow("Last Watched Channels", "Watch your first channel to populate this category", goLive)
        }
        // Landing page: your favorite and last watched channels together, each with what's on now.
        // Event channels only show while their event is on (not hours before, with just a name and a time).
        val liveRow = minuteTick.let { (if (full) channels else favs + channels).distinctBy { it.key }.filter { EventEpg.onNow(it) != false } }
        if (liveOn && show(HomeCategory.LAST_CHANNELS) && liveRow.isNotEmpty()) item {
            HubRow(if (full) "Last Watched Channels" else "On Live TV Now", count = liveRow.size) {
                items(liveRow.distinctBy { "ch:" + it.key }, key = { "ch:" + it.key }) { ch ->
                    val game = EventEpg.gameOn(ch)
                    if (game != null) GameNowCard(ch, game, tv) { onWatchChannel(ch) }
                    else ChannelCard(ch, live.nowNext(ch).first?.title, tv) { onWatchChannel(ch) }   // the channel logo
                }
            }
        }

        val top = live.topWatched
        if (liveOn && show(HomeCategory.TOP10_CHANNELS) && top.isEmpty() && empties) item {
            EmptyRow("Top 10 Watched Channels", "Watch Live TV to populate this category", goLive)
        }
        if (liveOn && show(HomeCategory.TOP10_CHANNELS) && top.isNotEmpty()) item {
            HubRow("Top 10 Watched Channels", count = top.size) {
                items(top.distinctBy { it.first.key }, key = { "top:" + it.first.key }) { (ch, ms) ->
                    Box {
                        ChannelCard(ch, live.nowNext(ch).first?.title, tv) { onWatchChannel(ch) }
                        Text(watched(ms), style = MaterialTheme.typography.labelSmall, color = Color.White,
                            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(RoundedCornerShape(8.dp))
                                .background(Color(0xCC3D7BFF)).padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                }
            }
        }
        if (liveOn && show(HomeCategory.FAVORITE_CHANNELS) && favs.isNotEmpty()) item {
            HubRow("Favorite Channels") {
                items(favs.distinctBy { it.key }, key = { "fav:" + it.key }) { ch ->
                    ChannelCard(ch, live.nowNext(ch).first?.title, tv) { onWatchChannel(ch) }
                }
            }
        }

        val added = live.recentlyAdded
        if (liveOn && show(HomeCategory.RECENT_LIVE) && added.isNotEmpty()) item {
            HubRow("Recently Added Live TV", "new in your playlist", added.size) {
                items(added.distinctBy { it.key }, key = { "new:" + it.key }) { ch -> ChannelCard(ch, live.nowNext(ch).first?.title, tv) { onWatchChannel(ch) } }
            }
        }

        if (sportsOn && show(HomeCategory.FOLLOWED_TEAMS)) item {
            FollowedTeams(onSearchLive)
        }

        // Today's games (ESPN, like the Sports tab) for the leagues you follow.
        if (sportsOn && show(HomeCategory.SPORTS_NOW)) homeSportsRows(live, tv, onWatchChannel, onSearchLive)
        val teams = live.sportsEvents.filter { !it.live && it.channels.isNotEmpty() && Sports.isFavorite(it, live.sportsFavorites) }
        if (sportsOn && show(HomeCategory.FOLLOWED_TEAMS) && teams.isNotEmpty()) item {
            HubRow("Your Teams on TV") {
                items(teams) { e -> SportsCard(e, tv) { onWatchChannel(e.channels.first()) } }
            }
        }
        if (full && section == 0) extraRows()

        // YouTube: what you were watching, and new videos from your subscriptions.
        if (tube != null && !full && (section == 0 || section == 1) && (tube.continueWatching.isNotEmpty() || tube.feed.isNotEmpty())) item {
            // Landing page: one YouTube row, what you were watching first, then new videos from your subscriptions.
            val w = if (tv) 240.dp else 190.dp
            HubRow("YouTube", "continue watching and your subscriptions") {
                items(tube.continueWatching) { h ->
                    val p = if (h.durationMs > 0) (h.positionMs.toFloat() / h.durationMs).coerceIn(0f, 1f) else 0f
                    TubeCard(h.video, w, p) { onOpenTube(h.video, true) }
                }
                items(tube.feed.take(20)) { v -> TubeCard(v, w) { onOpenTube(v, false) } }
            }
        }
        if (tube != null && full && (section == 0 || section == 1)) {
            val cont = tube.continueWatching
            if (cont.isNotEmpty()) item {
                val w = if (tv) 240.dp else 190.dp
                HubRow("Continue Watching on YouTube") {
                    items(cont) { h ->
                        val p = if (h.durationMs > 0) (h.positionMs.toFloat() / h.durationMs).coerceIn(0f, 1f) else 0f
                        TubeCard(h.video, w, p) { onOpenTube(h.video, true) }
                    }
                }
            }
            if (tube.feed.isNotEmpty()) item {
                val w = if (tv) 240.dp else 190.dp
                HubRow("New on YouTube", "your subscriptions") {
                    items(tube.feed.take(30)) { v -> TubeCard(v, w) { onOpenTube(v, false) } }
                }
            }
        }

        if (section == 0 && show(HomeCategory.GAMES) && recentGames.isNotEmpty()) item {
            HubRow("Recently Played Games") {
                items(recentGames.distinctBy { it.game.key }, key = { "g:" + it.game.key }) { r ->
                    GameCard(r, games.consoleName(r.game.console), posterW) { onOpenGame(r.game) }
                }
            }
        }

        // Music: what you played lately, one press to play it again.
        if (section == 0 && MusicPlayer.recent.isNotEmpty()) item(key = "music") { SongTiles("Music", MusicPlayer.recent.take(20)) }

        if (nothing && !plex.hubLoading) item {
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Nothing here yet", style = MaterialTheme.typography.titleLarge)
                Text("• Add a playlist or Xtream Codes login in Settings to watch Live TV.")
                Text("• Sign in to Plex on the Library tab for your movies and shows.")
                Text("• Connect your RomM server on the Games tab.")
                Text("• Sign in to Trakt in Settings for your recommendations, watchlist and calendar.")
            }
        }
    }
    }
    }
    }

    info?.let { t -> TitleInfoDialog(t, plex, live, onWatchChannel, onOpenPlex) { info = null } }
    // While the server is asked whether it has the picked title (a second or two).
    looking?.let { name ->
        androidx.compose.ui.window.Popup(alignment = Alignment.BottomCenter) {
            Row(Modifier.padding(bottom = 36.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xE6202022)).padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.CircularProgressIndicator(Modifier.size(18.dp), color = Color.White, strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text(Ui.tr("Checking your Plex for {0}…").replace("{0}", name), color = Color.White, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (categories) HomeCategoriesDialog { categories = false }
    if (whoIs) androidx.compose.ui.window.Dialog(onDismissRequest = { whoIs = false },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) { ProfilePicker { whoIs = false } }
}

/** A row heading like iMPlayer's: bold title, count, a short blue underline. */
@Composable
private fun SectionTitle(title: String, count: Int? = null, note: String? = null, action: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Bottom) {
                // Plain titles: no emoji, counts or underlines (the posters carry the colour).
                // Phones: a bit smaller, and a long one may take a second line instead of being cut off.
                val tv = rememberIsTv()
                Text(plainTitle(title), style = if (tv) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleLarge.copy(fontSize = 18.sp),
                    fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = if (tv) 1 else 2, overflow = TextOverflow.Ellipsis)
                // The note gets whatever room the title leaves, on one line (never a narrow column of letters).
                if (note != null) Text("   $note", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            }
        }
        action?.invoke()
    }
}

@Composable
private fun SeeAllLink(label: String = "See All  ›", onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Text(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
        color = if (focused) Color(0xFF0A0A0A) else Color(0xFFB3B3B3),
        modifier = Modifier.onFocusChanged { focused = it.isFocused }.clip(RoundedCornerShape(50))
            .background(if (focused) Color.White else Color.Transparent).clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp))
}

/** An empty row: what fills it, and where to go to fill it. */
@Composable
private fun EmptyRow(title: String, text: String, links: List<Pair<String, () -> Unit>>) {
    Column {
        SectionTitle(title, 0)
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, start = 20.dp, end = 20.dp))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.Center) {
            links.forEach { (label, go) ->
                Text(label, color = MaterialTheme.colorScheme.onBackground, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                    modifier = Modifier.focusRing(RoundedCornerShape(6.dp)).clip(RoundedCornerShape(6.dp)).clickable(onClick = go)
                        .padding(horizontal = 10.dp, vertical = 6.dp))
            }
        }
    }
}

/** Nothing set up yet: add a playlist, or sign in to Plex. */
@Composable
private fun Welcome(onAdd: () -> Unit, onPlex: () -> Unit, onGames: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Spacer(Modifier.height(40.dp))
        Text("Welcome to TV Hub", style = MaterialTheme.typography.headlineSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        Button(onClick = { SetupUi.open() }, modifier = Modifier.focusRing(ButtonShape)) { Text("Run the setup wizard") }
        Spacer(Modifier.height(16.dp))
        Text("Before using the app, add a playlist for Live TV", textAlign = TextAlign.Center)
        Text("Add a Playlist", color = Color(0xFF4D8DFF), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            modifier = Modifier.focusRing(RoundedCornerShape(6.dp)).clickable(onClick = onAdd).padding(8.dp))
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).height(1.dp).background(Color(0xFF444444)))
            Text("  or  ", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Box(Modifier.weight(1f).height(1.dp).background(Color(0xFF444444)))
        }
        Text("Sign in to Plex for your movies and shows, or connect your RomM server for games.", textAlign = TextAlign.Center)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onPlex, modifier = Modifier.focusRing(ButtonShape)) { Text("Sign in to Plex") }
            androidx.compose.material3.OutlinedButton(onClick = onGames, modifier = Modifier.focusRing(ButtonShape)) { Text("Games") }
        }
        Spacer(Modifier.height(24.dp))
        Text("TV Hub is just a player: it doesn't provide any channels or videos. Use your own playlist, Plex server and game library.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onAdd, modifier = Modifier.focusRing(ButtonShape)) { Text("+  Add Playlist") }
    }
}

/** Followed Sport Teams: each team's next game (ESPN); tap to find it on your channels. */
@Composable
private fun FollowedTeams(onSearchLive: (String) -> Unit) {
    val teams = Opt.set("followed_teams").mapNotNull { Espn.TeamInfo.decode(it) }.sortedBy { it.name }
    var adding by remember { mutableStateOf(false) }
    var games by remember { mutableStateOf<Map<String, Espn.Match?>>(emptyMap()) }
    LaunchedEffect(teams.map { it.id + it.path }) {
        games = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            teams.associate { t -> (t.path + t.id) to runCatching { Espn.nextGame(t) }.getOrNull() }
        }
    }
    val fmt = remember { java.text.SimpleDateFormat("EEE d MMM, h:mm a", java.util.Locale.getDefault()) }
    Column {
        SectionTitle("Followed Sport Teams", teams.size) {
            Button(onClick = { adding = true }, modifier = Modifier.focusRing(ButtonShape)) { Text("Add") }
        }
        if (teams.isEmpty()) {
            Text("Follow your first team to stay on top of their fixtures", color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Text("Add a Team", color = Color(0xFF4D8DFF), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().focusRing().clickable { adding = true }.padding(8.dp))
        } else {
            Spacer(Modifier.height(10.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(teams.distinctBy { it.path + it.id }, key = { it.path + it.id }) { t ->
                    val g = games[t.path + t.id]
                    Column(Modifier.width(220.dp).focusRing(RoundedCornerShape(16.dp)).clip(RoundedCornerShape(16.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .clickable { onSearchLive(t.name.split(" ").last()) }.padding(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AsyncImage(model = t.logo, contentDescription = null, modifier = Modifier.size(36.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(t.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                                Text(t.league, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        when {
                            g == null -> Text("No upcoming game", style = MaterialTheme.typography.bodySmall)
                            else -> {
                                Text(g.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                                Text(if (g.live) "🔴 Live · ${g.status}" else fmt.format(java.util.Date(g.start)),
                                    style = MaterialTheme.typography.labelMedium, color = if (g.live) Color(0xFFFF5A5A) else Color(0xFF7FA6FF))
                                if (g.channels.isNotEmpty()) Text("📺 " + g.channels.joinToString(", "), style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
    if (adding) TeamPickerSheet(null) { adding = false }
}

@Composable
private fun FollowTeamSheet(onClose: () -> Unit) {
    var sport by remember { mutableStateOf(Espn.SPORTS.first()) }
    var league by remember { mutableStateOf(Espn.SPORTS.first().leagues.first()) }
    var list by remember { mutableStateOf<List<Espn.TeamInfo>?>(null) }
    var q by remember { mutableStateOf("") }
    var followed by remember { mutableStateOf(Opt.set("followed_teams")) }
    LaunchedEffect(league) {
        list = null
        list = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Espn.teams(league) }.getOrDefault(emptyList()) }
    }
    HubSheet(onDismissRequest = onClose) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp).heightIn(max = 640.dp)) {
            Text("Follow a Team", style = MaterialTheme.typography.headlineSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Text("Select a team you would like to follow and show up in your home section", textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(Espn.SPORTS.filter { it.name !in setOf("Motorsport", "Golf", "Tennis", "Fighting") }) { s ->
                    PillChip("${s.emoji} ${s.name}", s == sport) { sport = s; league = s.leagues.first() }
                }
            }
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(sport.leagues) { l -> PillChip(l.name, l == league) { league = l } }
            }
            androidx.compose.material3.OutlinedTextField(value = q, onValueChange = { q = it }, singleLine = true,
                placeholder = { Text("Search teams") }, modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            val shown = list?.filter { q.isBlank() || it.name.contains(q.trim(), true) }
            if (shown == null) Text("Loading teams…", modifier = Modifier.padding(12.dp))
            else LazyColumn {
                items(shown.distinctBy { it.path + it.id }, key = { it.path + it.id }) { t ->
                    val on = followed.any { it.startsWith("${t.league}|${t.path}|${t.id}|") }
                    Row(Modifier.fillMaxWidth().focusRing().clickable {
                        followed = if (on) followed.filterNot { it.startsWith("${t.league}|${t.path}|${t.id}|") }.toSet() else followed + t.encode()
                        Opt.set("followed_teams", followed)
                    }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(model = t.logo, contentDescription = null, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(t.name, modifier = Modifier.weight(1f))
                        Text(if (on) "✓ Following" else "+ Follow", color = if (on) Color(0xFF4CAF50) else Color(0xFF4D8DFF))
                    }
                }
            }
        }
    }
}

private fun watched(ms: Long): String {
    val m = ms / 60_000
    return if (m >= 60) "${m / 60}h ${m % 60}m" else "${m}m"
}

/** One search for everything: your Plex libraries, Live TV channels and guide, and your games. */
@Composable
private fun UniversalSearch(
    live: LiveViewModel,
    plex: PlexViewModel,
    games: GamesViewModel,
    posterW: Dp,
    onClose: () -> Unit,
    onWatchChannel: (Channel) -> Unit,
    onOpenPlex: (PlexItem) -> Unit,
    onOpenGame: (Game) -> Unit,
    tube: YouTubeViewModel? = null,
    onOpenTube: (TubeVideo, Boolean) -> Unit = { _, _ -> },
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { AppPrefs(ctx) }
    var q by remember { mutableStateOf("") }
    var recents by remember { mutableStateOf(prefs.recentSearches("all")) }
    var plexHits by remember { mutableStateOf<List<PlexItem>>(emptyList()) }
    var liveHits by remember { mutableStateOf<Pair<List<Channel>, List<LiveViewModel.ProgrammeHit>>>(emptyList<Channel>() to emptyList()) }
    var gameHits by remember { mutableStateOf<List<Game>>(emptyList()) }
    var tubeHits by remember { mutableStateOf<List<TubeVideo>>(emptyList()) }
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { try { focus.requestFocus() } catch (_: Throwable) {} }
    LaunchedEffect(VoiceControl.searchText) { VoiceControl.searchText?.let { q = it; VoiceControl.searchText = null } }   // "Hey Google, search for …"
    LaunchedEffect(q) {
        kotlinx.coroutines.delay(300)
        if (q.trim().length < 2) {
            plexHits = emptyList(); liveHits = emptyList<Channel>() to emptyList(); gameHits = emptyList(); tubeHits = emptyList()
            return@LaunchedEffect
        }
        plexHits = plex.quickSearch(q)
        liveHits = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { live.searchLive(q) }   // the whole guide: off the main thread
        gameHits = games.searchAll(q)
        tubeHits = tube?.quickSearch(q).orEmpty()
    }
    fun saveTerm(term: String) {
        prefs.addRecentSearch("all", term)
        recents = prefs.recentSearches("all")
    }
    val fmt = remember { java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault()) }
    val voice = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { r ->
        r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { q = it }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            // Back, the search box (with clear) and voice search.
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("←", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.focusRing(RoundedCornerShape(50))
                    .clip(RoundedCornerShape(50)).clickable(onClick = onClose).padding(8.dp))
                androidx.compose.material3.TextField(
                    value = q, onValueChange = { q = it }, singleLine = true,
                    placeholder = { Text("Search everything") },
                    shape = RoundedCornerShape(50),
                    colors = androidx.compose.material3.TextFieldDefaults.colors(
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                    trailingIcon = { if (q.isNotEmpty()) Text("✕", modifier = Modifier.clickable { q = "" }.padding(8.dp)) },
                    modifier = Modifier.weight(1f).focusRequester(focus),
                )
                Text("🎙", style = MaterialTheme.typography.titleLarge, modifier = Modifier.focusRing(RoundedCornerShape(50))
                    .clip(RoundedCornerShape(50)).clickable {
                        try { voice.launch(android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Search TV Hub"))
                        } catch (_: Exception) {
                            android.widget.Toast.makeText(ctx, Ui.tr("Voice search isn't available on this device."), android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }.padding(8.dp))
            }
        }
        if (q.trim().length < 2 && recents.isNotEmpty()) item {
            Column(Modifier.padding(horizontal = 20.dp)) {
                Text("Recent searches", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(recents) { r -> SmallChip(r) { q = r } }
                    item { SmallChip("Clear") { prefs.clearRecentSearches("all"); recents = emptyList() } }
                }
            }
        }
        if (plexHits.isNotEmpty()) item {
            HubRow("Movies & Shows", "Plex") {
                items(plexHits) { it ->
                    val t = HubTitle(it.displayTitle, it.displaySubtitle.orEmpty(), plex.poster(it), it)
                    PosterCard(t, posterW, keep = true) { saveTerm(q); onOpenPlex(it) }
                }
            }
        }
        if (liveHits.first.isNotEmpty()) item {
            HubRow("Live TV Results", count = liveHits.first.size) {
                items(liveHits.first) { ch -> WatchCard(live, ch) { saveTerm(q); onWatchChannel(ch) } }
            }
        }
        if (liveHits.second.isNotEmpty()) {
            item { Text("On Live TV", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp)) }
            items(liveHits.second.size) { i ->
                val h = liveHits.second[i]
                val onNow = h.programme.start <= System.currentTimeMillis()
                ListRow(
                    title = h.programme.title + (h.programme.subTitle.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""),
                    subtitle = (if (onNow) "On now" else fmt.format(java.util.Date(h.programme.start))) + " · " + h.channel.name,
                    onClick = { saveTerm(q); onWatchChannel(h.channel) },
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }
        if (gameHits.isNotEmpty()) item {
            HubRow("Games", "RomM") {
                items(gameHits) { g ->
                    GameCard(GamesViewModel.RecentGame(g, 0), games.consoleName(g.console), posterW) { saveTerm(q); onOpenGame(g) }
                }
            }
        }
        if (tubeHits.isNotEmpty()) item {
            HubRow("YouTube") {
                items(tubeHits) { v -> TubeCard(v, posterW * 1.8f) { saveTerm(q); onOpenTube(v, false) } }
            }
        }
        if (q.trim().length >= 2 && tubeHits.isEmpty() && plexHits.isEmpty() && liveHits.first.isEmpty() && liveHits.second.isEmpty() && gameHits.isEmpty()) item {
            Text("No results for \"${q.trim()}\".", modifier = Modifier.padding(horizontal = 20.dp))
        }
    }
}

/** A followed show or movie on a live channel: Watch (on now), Remind me (later today), or Replay (catch-up). */
@Composable
private fun TonightCard(live: LiveViewModel, ch: Channel, p: Programme, onWatch: () -> Unit, onReplay: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val t = remember { System.currentTimeMillis() }
    val fmt = remember { java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()) }
    val onNow = p.start <= t && p.end > t
    val past = p.end <= t
    var reminded by remember { mutableStateOf(false) }
    Column(Modifier.width(240.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xFF232325))
        .border(1.dp, Color(0xFF3A3A3D), RoundedCornerShape(20.dp)).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp, 36.dp), contentAlignment = Alignment.Center) {
                if (ch.logo != null) AsyncImage(model = ch.logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
                else Text("📺")
            }
            Spacer(Modifier.width(10.dp))
            Text(live.nameOf(ch), style = MaterialTheme.typography.labelLarge, color = Color(0xFFBBBBBB), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(8.dp))
        Text(p.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(when {
            onNow -> Ui.tr("Live now · until {0}").replace("{0}", fmt.format(p.end))
            past -> Ui.tr("Aired at {0}").replace("{0}", fmt.format(p.start))
            else -> fmt.format(p.start)
        } + (p.takeIf { it.season > 0 }?.let { "  ·  S${it.season} E${it.episode}" } ?: ""),
            style = MaterialTheme.typography.bodySmall, color = if (onNow) Color(0xFFFF6B6B) else Color(0xFFAAAAAA), maxLines = 1)
        Spacer(Modifier.height(12.dp))
        val label = when { onNow -> "▶  Watch"; past -> "↺  Replay"; reminded -> "✓  Reminder set"; else -> "⏰  Remind me" }
        androidx.compose.material3.Button(onClick = {
            when {
                onNow -> onWatch()
                past -> onReplay()
                else -> { Reminders.set(ctx, "air-" + ch.key + "-" + p.start, p.title, "Starting now on " + live.nameOf(ch), p.start); reminded = true }
            }
        }, modifier = Modifier.focusRing(ButtonShape),
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) {
            Text(label, fontWeight = FontWeight.Bold)
        }
    }
}

/** A search result channel: logo, name, what's on with progress, and a Watch button (⋯ adds it to favorites). */
@Composable
private fun WatchCard(live: LiveViewModel, ch: Channel, onWatch: () -> Unit) {
    val now = live.nowNext(ch).first
    val t = System.currentTimeMillis()
    Column(Modifier.width(220.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xFF232325))
        .border(1.dp, Color(0xFF3A3A3D), RoundedCornerShape(20.dp)).padding(16.dp)) {
        Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.Center) {
            if (ch.logo != null) AsyncImage(model = ch.logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            else Text("📺", style = MaterialTheme.typography.headlineMedium)
        }
        Spacer(Modifier.height(10.dp))
        Text(live.nameOf(ch), style = MaterialTheme.typography.labelLarge, color = Color(0xFFBBBBBB), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(now?.title ?: " ", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(10.dp))
        val p = now?.let { ((t - it.start).toFloat() / (it.end - it.start).coerceAtLeast(1)).coerceIn(0f, 1f) } ?: 0f
        Box(Modifier.fillMaxWidth().height(3.dp).background(Color(0xFF444444))) {
            Box(Modifier.fillMaxWidth(p).fillMaxHeight().background(Color.White))
        }
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.material3.Button(onClick = onWatch, modifier = Modifier.focusRing(ButtonShape),
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black)) {
                Text("▶  Watch", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            }
            Spacer(Modifier.weight(1f))
            val fav = ch.key in live.favorites
            Text(if (fav) "♥" else "⋯", color = if (fav) Color(0xFFFF5A7A) else Color.White, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).background(Color(0xFF444446))
                    .clickable { live.toggleFavorite(ch) }.padding(horizontal = 12.dp, vertical = 6.dp))
        }
    }
}

@Composable
private fun SmallChip(label: String, onClick: () -> Unit) {
    Text(
        label,
        modifier = Modifier.focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

private fun androidx.compose.foundation.lazy.LazyListScope.hubTitles(
    title: String,
    list: List<HubTitle>,
    posterW: Dp,
    onTitle: (HubTitle) -> Unit,
    note: String? = null,
) {
    if (list.isEmpty()) return
    item {
        HubRow(title, note, all = list) {
            items(list) { t -> PosterCard(t, posterW) { onTitle(t) } }
        }
    }
}

/** A title to show on Home (asked for from outside, like a card on the TV's home screen). */
object HomeOpen { var title by mutableStateOf<HubTitle?>(null) }

/** Home's "See All" page: the row's name and every title in it (HomeScreen shows it). */
object SeeAll { var open by mutableStateOf<Pair<String, List<HubTitle>>?>(null) }

@Composable
private fun HubRow(
    title: String,
    note: String? = null,
    count: Int? = null,
    all: List<HubTitle>? = null,   // rows of titles: "See All ›" opens them as a grid
    onSave: (() -> Unit)? = null,  // AI rows: save as a Trakt list
    content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
) {
    val hasAll = all != null && all.size > 6
    val seeAll: (@Composable () -> Unit)? = if (hasAll || onSave != null) { {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            onSave?.let { SeeAllLink(Ui.tr("Save as Trakt list"), it) }
            if (hasAll) SeeAllLink { SeeAll.open = title to all!! }
        }
    } } else null
    Column {
        SectionTitle(title, count, note, action = seeAll)
        Spacer(Modifier.height(10.dp))
        CardRows {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(if (rememberIsTv()) 10.dp else 12.dp),
                content = content,
            )
        }
    }
}

internal val CardShape = RoundedCornerShape(6.dp)

/** A row title without the emoji in front ("🎄 Holiday Movies" -> "Holiday Movies"). */
fun plainTitle(s: String): String = s.trimStart { !it.isLetterOrDigit() && it != '(' && it != '"' && it != '\'' }.ifEmpty { s }

@Composable
private fun PosterCard(t: HubTitle, width: Dp, onLongClick: (() -> Unit)? = null, caption: Boolean? = null, badge: String? = null,
                       wide: String? = null, forceWide: Boolean = false, keep: Boolean = false, onClick: () -> Unit) {
    if (TitleMenu.isGone(t, keep)) return
    val tv = rememberIsTv()
    // Wide (16:9) cards: the episode's still from Plex, else TMDB's backdrop for titles not on your Plex.
    val isWide = wide != null || forceWide
    val poster by produceState(wide ?: t.poster, t, wide) {
        if (wide == null && isWide && Tmdb.configured && t.traktId != null)
            Tmdb.art(t.isShow(), t.traktId.imdb, t.traktId.tmdb)?.backdrop?.let { value = it }
        else if (Tmdb.configured && LangMode.storyLang != null && t.item == null && t.traktId != null)
            Tmdb.art(t.isShow(), t.traktId.imdb, t.traktId.tmdb)?.poster?.let { value = it }
    }
    Column(Modifier.width(width)) {
        Box(
            Modifier
                .width(width)
                .height(if (isWide) width * 0.5625f else width * 1.5f)
                .onFocusChanged { if (it.isFocused) Spotlight.title = t }
                // TV: a crisp white outline on the poster the remote is on (no zoom); phones keep the gentle lift.
                .focusRing(CardShape, if (tv) 1f else 1.08f)
                .clip(CardShape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .titleMenuKey(t)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick ?: { TitleMenu.open = t }),
            contentAlignment = Alignment.Center,
        ) {
            Text(t.title, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(6.dp))
            if (poster != null) {
                AsyncImage(model = poster, contentDescription = t.title, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize())
            }
            if (badge != null) CardLabel(badge, muted = t.subtitle.startsWith(Ui.tr("Airs")))
            else if (!t.resume) CardBadges.of(t)?.let { CardLabel(it) }
            val scored = isScoreBadge(badge)   // the badge already carries a score: no second one on top of it
            if (CardBadges.isTop(t)) TopTenTag(bottom = scored)
            // The score in the corner (your library's, else Trakt's).
            t.score().takeIf { it > 0 && !scored }?.let { r ->
                Text("★ " + String.format(java.util.Locale.US, "%.1f", r), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                    color = Color.White, modifier = Modifier.align(Alignment.TopStart).padding(6.dp)
                        .clip(RoundedCornerShape(3.dp)).background(Color(0xCC000000)).padding(horizontal = 5.dp, vertical = 1.dp))
            }
            if (t.item != null && !t.resume && !CardBadges.isTop(t)) {
                Text(
                    "✓",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.align(if (scored) Alignment.BottomEnd else Alignment.TopEnd).padding(5.dp)
                        .clip(RoundedCornerShape(50)).background(Color(0xB3000000)).padding(horizontal = 6.dp, vertical = 1.dp),
                )
            }
            if (t.progress > 0f) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0x88000000))) {
                    Box(Modifier.fillMaxWidth(t.progress).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
                }
            }
        }
        // TV with the spotlight: just the posters (the spotlight above shows the focused one's name and story).
        if (!(caption ?: !(tv && Spotlight.on))) return@Column
        Spacer(Modifier.height(4.dp))
        Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        if (t.subtitle.isNotEmpty()) {
            Text(t.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The phone billboard: a tall poster fading into the page, its name, and My List · Play · Info. */
@Composable
private fun PhoneBillboard(t: HubTitle, plex: PlexViewModel, onPlay: (HubTitle) -> Unit, onInfo: (HubTitle) -> Unit) {
    val bg = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth().aspectRatio(0.72f)) {
        // The title is written below, so the poster is the one without it. (An episode's own numbers aren't its show's.)
        val own = t.item?.takeIf { it.type == "movie" || it.type == "show" }
        AsyncImage(model = phonePoster(plex, t.isShow(), t.traktId?.tmdb ?: own?.tmdb, t.traktId?.imdb ?: own?.imdb, own?.ratingKey ?: t.item?.showKey, t.poster),
            contentDescription = t.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(
            0f to Color(0x66000000), 0.18f to Color.Transparent, 0.6f to Color.Transparent, 0.86f to bg.copy(alpha = 0.92f), 1f to bg)))
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(t.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Black, color = Color.White,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 24.dp))
            t.subtitle.takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = Color(0xFFCCCCCC), maxLines = 1) }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                val canList = (t.traktId != null && TraktAccount.signedIn) || t.item != null
                @Composable fun Side(icon: String, label: String, go: () -> Unit) {
                    Column(Modifier.width(76.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = go).padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(icon, color = Color.White, style = MaterialTheme.typography.titleLarge)
                        Text(label, color = Color.White, style = MaterialTheme.typography.labelMedium)
                    }
                }
                val inList = plex.inMyList(t)
                if (canList) Side(if (inList) "✓" else "+", if (inList) "In My List" else "My List") {
                    val id = t.traktId
                    if (id != null && TraktAccount.signedIn) plex.toggleMyList(t) else t.item?.let { plex.togglePlexWatchlist(it) }
                } else Spacer(Modifier.width(76.dp))
                Row(Modifier.clip(RoundedCornerShape(4.dp)).background(Color.White).clickable { onPlay(t) }
                    .padding(horizontal = 26.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("▶  Play", color = Color(0xFF0A0A0A), fontWeight = FontWeight.SemiBold)
                }
                Side("ⓘ", "Info") { onInfo(t) }
            }
        }
    }
}

/** A Top 10 card: a big outlined number with the poster tucked against it. */
@Composable
private fun Top10Card(rank: Int, t: HubTitle, width: Dp, onClick: () -> Unit) {
    Box(Modifier.width(width * if (rank >= 10) 1.9f else 1.5f).height(width * 1.5f)) {
        Text("$rank", color = Color(0xFF9A9A9E), maxLines = 1, softWrap = false,
            style = MaterialTheme.typography.displayLarge.copy(fontSize = (width.value * 1.2f).sp, lineHeight = (width.value * 1.2f).sp,
                fontWeight = FontWeight.Black, letterSpacing = (-6).sp, drawStyle = androidx.compose.ui.graphics.drawscope.Stroke(width = 5f)),
            modifier = Modifier.align(Alignment.BottomStart).offset(y = width * 0.16f))
        Box(Modifier.align(Alignment.BottomEnd)) { PosterCard(t, width, onClick = onClick) }
    }
}

/** An event channel showing a game: both teams' logos, the score or time, and the channel underneath. */
@Composable
private fun GameNowCard(ch: Channel, g: Espn.Match, tv: Boolean, onClick: () -> Unit) {
    val w = if (tv) 200.dp else 160.dp
    Column(Modifier.width(w)) {
        Box(Modifier.width(w).height(w * 9 / 16).focusRing(CardShape, 1.06f).clip(CardShape)
            .background(Brush.linearGradient(listOf(Color(0xFF1F2A44), Color(0xFF101318)))).clickable(onClick = onClick)) {
            Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(g.away, g.home).forEachIndexed { i, t ->
                    if (i == 1) Text(listOfNotNull(g.away?.score, g.home?.score).takeIf { it.size == 2 }?.joinToString(" – ") ?: "vs",
                        color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    if (t?.logo != null) AsyncImage(model = t.logo, contentDescription = t.name, contentScale = ContentScale.Fit, modifier = Modifier.size(if (tv) 52.dp else 44.dp))
                    else Text(t?.short?.ifEmpty { null } ?: t?.name?.take(3) ?: "?", color = Color.White, fontWeight = FontWeight.Black)
                }
            }
            Text(if (g.state == "in") "LIVE" else g.status, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Black,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(3.dp))
                    .background(if (g.state == "in") Color(0xFFE50914) else Color(0x99000000)).padding(horizontal = 5.dp, vertical = 1.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(g.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        Text(listOfNotNull(g.league.ifEmpty { null }, g.status.takeIf { g.state == "in" && it.isNotBlank() }).joinToString(" · ").ifEmpty { ch.name },
            maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ChannelCard(ch: Channel, now: String?, tv: Boolean, art: String? = null, onClick: () -> Unit) {
    val w = if (tv) 200.dp else 160.dp
    var logoFailed by remember(ch.logo) { mutableStateOf(false) }
    // No logo (or it won't load): the picture of what's on now, with the channel's name on it.
    val showArt = if (art == null && (ch.logo == null || logoFailed) && now != null) rememberShowArt(now) else null
    Column(Modifier.width(w)) {
        Box(
            Modifier
                .width(w)
                .height(w * 9 / 16)
                .focusRing(CardShape, 1.06f)
                .clip(CardShape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Text(ch.name, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(8.dp))
            if (art != null) {
                // What's on now (artwork from the guide or Trakt), with the channel's logo in the corner.
                AsyncImage(model = art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (ch.logo != null) {
                    AsyncImage(model = ch.logo, contentDescription = ch.name, contentScale = ContentScale.Fit,
                        modifier = Modifier.align(Alignment.TopStart).padding(6.dp).size(40.dp, 28.dp)
                            .clip(RoundedCornerShape(4.dp)).background(Color(0xAA000000)).padding(2.dp))
                }
            } else if (showArt != null) {
                AsyncImage(model = showArt, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))))
                Text(ch.name, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium, modifier = Modifier.align(Alignment.BottomStart).padding(8.dp))
            } else if (ch.logo != null && !logoFailed) {
                // A logo that doesn't load leaves the channel's name showing instead of a blank card.
                AsyncImage(model = ch.logo, contentDescription = ch.name, contentScale = ContentScale.Fit,
                    onError = { logoFailed = true },
                    modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant).padding(14.dp))
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(ch.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        Text(now ?: ch.group, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun GameCard(r: GamesViewModel.RecentGame, console: String, width: Dp, onClick: () -> Unit) {
    Column(Modifier.width(width)) {
        Box(
            Modifier
                .width(width)
                .height(width * 1.35f)
                .focusRing(CardShape, 1.06f)
                .clip(CardShape)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Text(r.game.title, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(6.dp))
            if (r.game.art != null) {
                AsyncImage(model = r.game.art, contentDescription = r.game.title, contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize())
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(r.game.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        Text(listOf(console, ago(r.playedAt)).filter { it.isNotEmpty() }.joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SportsCard(e: SportsEvent, tv: Boolean, onClick: () -> Unit) {
    val w = if (tv) 220.dp else 180.dp
    val fmt = remember { java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()) }
    Column(Modifier.width(w)) {
        Box(
            Modifier.width(w).height(w * 9 / 16).focusRing(CardShape, 1.06f).clip(CardShape)
                .background(Color(0xFF1E3A2A)).clickable(onClick = onClick).padding(10.dp),
        ) {
            if (e.image != null) {
                AsyncImage(model = e.image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Text(e.title, style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            Text(
                if (e.live) "● LIVE" else fmt.format(java.util.Date(e.start)),
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.BottomStart).clip(RoundedCornerShape(50))
                    .background(if (e.live) Color(0xCCB71C1C) else Color(0xAA000000)).padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(e.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        Text(e.channels.joinToString(", ") { it.name }, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Xbox Game Pass, GeForce NOW and Moonlight: opens each one's app (or its store page / web player). */
@Composable
fun CloudGamingRow(modifier: Modifier) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val tv = rememberIsTv()
    val w = if (tv) 220.dp else 170.dp
    LazyRow(modifier, contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(CloudGaming.services) { s ->
            val installed = remember(s.name) { CloudGaming.installed(ctx, s) != null }
            Column(Modifier.width(w)) {
                Box(
                    Modifier.width(w).height(w * 9 / 16).focusRing(CardShape, 1.06f).clip(CardShape)
                        .background(Color(s.color)).clickable {
                            CloudGaming.open(ctx, s)?.let { msg -> android.widget.Toast.makeText(ctx, Ui.tr(msg), android.widget.Toast.LENGTH_SHORT).show() }
                        }.padding(12.dp),
                    contentAlignment = Alignment.BottomStart,
                ) {
                    Text(s.name, style = MaterialTheme.typography.titleMedium, color = Color.White)
                }
                Spacer(Modifier.height(4.dp))
                Text(s.blurb, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                val status = when (s.name) {
                    "Xbox Game Pass" -> if (Opt.str("xcloud_mode", "tvhub") == "tvhub" || !installed) "Plays in TV Hub with Better xCloud" else "Opens the Xbox app"
                    "GeForce NOW" -> if (installed) "Opens the GeForce NOW app" else "Plays in TV Hub's built-in player"
                    "Moonlight" -> if (installed) "Installed: press to play" else "Separate free app: press to download and install it"
                    else -> if (installed) "Installed" else "Not installed yet: opens its download"
                }
                Text(status, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                if (s.name == "Xbox Game Pass" && installed) {
                    var mode by remember { mutableStateOf(Opt.str("xcloud_mode", "tvhub")) }
                    Text(if (mode == "tvhub") "Use the Xbox app instead" else "Use TV Hub + Better xCloud", style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.focusRing().clickable { mode = if (mode == "tvhub") "app" else "tvhub"; Opt.set("xcloud_mode", mode) }.padding(vertical = 4.dp))
                }
                if (s.name == "Moonlight") {
                    var pcs by remember { mutableStateOf<List<String>?>(null) }
                    LaunchedEffect(Unit) { pcs = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { CloudGaming.findGamingPcs(ctx) } }
                    Text(when { pcs == null -> "Looking for gaming PCs…"; pcs!!.isEmpty() -> "Your PC also needs a streaming host: TV Hub for Windows › Servers › Apollo sets it up (none found on this Wi-Fi yet)"
                        else -> "Found: " + pcs!!.joinToString(", ") }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun ago(ms: Long): String {
    val min = (System.currentTimeMillis() - ms) / 60_000
    return when {
        ms <= 0 -> ""
        min < 1 -> "just now"
        min < 60 -> "${min}m ago"
        min < 24 * 60 -> "${min / 60}h ago"
        min < 14 * 24 * 60 -> "${min / (24 * 60)}d ago"
        else -> java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms))
    }
}

/** For titles that aren't in your Plex library: poster, year and overview. */
@Composable
private fun TitleInfoDialog(t0: HubTitle, plex: PlexViewModel, live: LiveViewModel, onWatchChannel: (Channel) -> Unit,
                            onOpen: (PlexItem) -> Unit, onClose: () -> Unit) {
    // A full page for a title, like the Plex pages: picture, logo, details, story and what you can do with it.
    // Not matched yet: the Plex server is asked again (it may have been added since).
    var t by remember(t0) { mutableStateOf(t0) }
    if (t0.item == null) LaunchedEffect(t0) {
        plex.findOnServer(t0.title, t0.subtitle.take(4).toIntOrNull() ?: 0, t0.traktId)?.let { t = t0.copy(item = it) }
    }
    val tv = rememberIsTv()
    val c4 = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val art = rememberSpotArt(plex, t0)
    val tid = t.traktId
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        val bg = Color(0xFF0B0B0C)
        Box(Modifier.fillMaxSize().background(bg)) {
            val pic = art.first ?: t.poster
            if (pic != null) AsyncImage(model = pic, contentDescription = null, contentScale = ContentScale.Crop,
                modifier = Modifier.align(Alignment.TopEnd).fillMaxWidth(if (tv) 0.72f else 1f).fillMaxHeight(if (tv) 1f else 0.45f))
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to bg, 0.38f to bg.copy(alpha = 0.85f), 0.7f to Color.Transparent)))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Transparent, 0.55f to bg.copy(alpha = 0.6f), 1f to bg)))
            Column(Modifier.fillMaxHeight().fillMaxWidth(if (tv) 0.62f else 1f).verticalScroll(rememberScrollState())
                .padding(start = if (tv) 56.dp else 20.dp, top = if (tv) 56.dp else 120.dp, end = 20.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // The logo, or the name in big letters until (and unless) it loads.
                var logoShown by remember(art.second) { mutableStateOf(false) }
                Box(Modifier.height(if (tv) 110.dp else 80.dp), contentAlignment = Alignment.CenterStart) {
                    if (!logoShown) Text(t.title, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = Color.White,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    art.second?.let { AsyncImage(model = it, contentDescription = t.title, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart,
                        onSuccess = { logoShown = true }, modifier = Modifier.fillMaxSize()) }
                }
                // Year, running time, genres, age rating, score.
                val meta = listOfNotNull(
                    t.subtitle.takeIf { it.isNotBlank() },
                    t.minutes().takeIf { it > 0 }?.let { if (it >= 60) "${it / 60}h ${it % 60}m" else "${it}m" },
                    t.genreList().take(3).joinToString(", ").ifEmpty { null },
                    t.facts.cert,
                    t.score().takeIf { it > 0 }?.let { "★ " + String.format(java.util.Locale.US, "%.1f", it) },
                )
                if (meta.isNotEmpty()) Text(meta.joinToString("   ·   "), color = Color(0xFFDDDDDD), style = MaterialTheme.typography.titleSmall)
                Text(if (t.item != null) "On your Plex server." else "Not on your Plex server yet.",
                    color = if (t.item != null) Color(0xFF8BD17C) else Color(0xFFAAAAAA), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                val kind = tid?.let { if (it.isShow) "shows" else "movies" }
                Text(storyIn(kind, tid?.imdb, t.overview) ?: Ui.tr("No description."), color = Color.White,
                    style = MaterialTheme.typography.bodyLarge, maxLines = 6, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                // What you can do: open or play it on Plex, watch it on its app, add-ons, request it.
                // Not on Plex: where else it can be watched now, in order: on a live channel now, your provider's
                // movies & series, then a reminder when a channel shows it later.
                val year = t.subtitle.take(4).toIntOrNull() ?: 0
                val isShow = tid?.isShow ?: false
                val airings = remember(t.title, live.epg) { if (t.item != null) emptyList() else live.findAirings(t.title, 10) }
                val nowMs = remember { System.currentTimeMillis() }
                val liveNow = airings.firstOrNull { it.second.start <= nowMs && it.second.end > nowMs }
                val later = if (liveNow == null) airings.firstOrNull { it.second.start > nowMs && it.second.start < nowMs + 24 * 3_600_000L } else null
                val fromProvider by androidx.compose.runtime.produceState<Any?>(null, t.title, t.item) {
                    if (t.item != null || !XtreamVod.available || Profiles.kids) return@produceState
                    value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching { if (isShow) XtreamVod.findSeries(t.title, year, tid?.tmdb) else XtreamVod.findMovie(t.title, year, tid?.tmdb) }.getOrNull()
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    t.item?.let { item -> HeroButton("▶   Open on Plex", Color.White, Color(0xFF0A0A0A)) { onClose(); onOpen(item) } }
                    liveNow?.let { (ch, _) ->
                        HeroButton("🔴   " + Ui.tr("Live now on {0}").replace("{0}", live.nameOf(ch)), Color.White, Color(0xFF0A0A0A)) { onClose(); onWatchChannel(ch) }
                    }
                    when (val f = fromProvider) {
                        is XtreamVod.Movie -> HeroButton("▶   Play from your provider", if (liveNow == null) Color.White else Color(0x996D6D6E),
                            if (liveNow == null) Color(0xFF0A0A0A) else Color.White) {
                            XtreamVod.url("movie", f.id, f.ext)?.let { u ->
                                VideoActivity.play(c4, u, t.title, trakt = TraktMedia(false, t.title, year, tid?.tmdb ?: f.tmdb, tid?.imdb))
                            }
                        }
                        is XtreamVod.Series -> HeroButton("▶   Episodes from your provider", if (liveNow == null) Color.White else Color(0x996D6D6E),
                            if (liveNow == null) Color(0xFF0A0A0A) else Color.White) {
                            XtreamVod.pendingSeries = f.copy(tmdb = f.tmdb ?: tid?.tmdb); XtreamVod.open = true; onClose()
                        }
                    }
                    later?.let { (ch, p) ->
                        var set by remember { mutableStateOf(false) }
                        val at = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()).format(java.util.Date(p.start))
                        HeroButton((if (set) "✓   " else "⏰   ") + Ui.tr("{0} at {1} · Remind me").replace("{0}", live.nameOf(ch)).replace("{1}", at),
                            Color(0x996D6D6E), Color.White) {
                            Reminders.set(c4, "air-" + ch.key + "-" + p.start, p.title, "Starting now on " + live.nameOf(ch), p.start); set = true
                        }
                    }
                    StreamingApps.all.firstOrNull { it.name == t.subtitle }?.let { app ->
                        HeroButton("▶   Watch on ${app.name}", if (t.item == null) Color.White else Color(0x996D6D6E), if (t.item == null) Color(0xFF0A0A0A) else Color.White) {
                            StreamingApps.search(c4, app, t.title)?.let { m -> android.widget.Toast.makeText(c4, Ui.tr(m), android.widget.Toast.LENGTH_LONG).show() }; onClose()
                        }
                    }
                    if (t.item == null && tid?.imdb != null && !Profiles.kids && Stremio.urls().size > 1)
                        HeroButton("🧩   Streams from add-ons", Color(0x996D6D6E), Color.White) {
                            onClose(); plex.addonTitle = Stremio.Meta(tid.imdb, if (tid.isShow) "series" else "movie", t.title, t.poster)
                        }
                    // Seerr (Settings > Services), or the PC hub's Radarr / Sonarr: ask your server to get it.
                    if ((Seerr.configured && Seerr.signedInToPlex) || (t.item == null && PcHub.canRequest)) {
                        var state by remember { mutableStateOf("Request") }
                        HeroButton("＋   " + Ui.tr(state), Color(0x996D6D6E), Color.White) {
                            if (state != "Request") return@HeroButton
                            state = "Requesting…"
                            scope.launch {
                                state = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    runCatching {
                                        if (!(Seerr.configured && Seerr.signedInToPlex)) return@runCatching PcHub.request(t.title, t.subtitle.take(4).toIntOrNull() ?: 0,
                                            t.traktId?.isShow != true, t.traktId?.imdb, t.traktId?.tmdb?.toIntOrNull(), t.traktId?.tvdb?.toIntOrNull()) + " ✓"
                                        val r = Seerr.find(t.title, t.subtitle.take(4).toIntOrNull() ?: 0, null) ?: return@runCatching "Not found on Seerr"
                                        r.statusLabel ?: run { Seerr.request(r); "Requested ✓" }
                                    }.getOrElse { it.message ?: "Couldn't request" }
                                }
                            }
                        }
                    }
                    HeroButton("Close", Color(0x996D6D6E), Color.White, onClose)
                }
                // Trakt: keep track of it (calendar, collection, watchlist).
                if (tid != null && TraktAccount.signedIn) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    HeroButton("✓   Mark watched on Trakt", Color(0x66404044), Color.White) {
                        plex.traktDo(tid, "Marked as watched on Trakt.") { k, tk, i -> TraktApi.markWatched(k, tk, i) }; onClose()
                    }
                    HeroButton("▦   Add to Trakt Collection", Color(0x66404044), Color.White) { plex.traktSetCollection(tid, true); onClose() }
                    HeroButton("＋   Add to Trakt Watchlist", Color(0x66404044), Color.White) { plex.traktSetWatchlist(tid, true); onClose() }
                }
            }
        }
    }
}

/** Home shows every row instead of the short landing page (the Home rows menu). */
const val HOME_ALL = "home_all_rows"
/** The rows the landing page keeps. */
val LANDING = setOf(HomeCategory.CONTINUE_MOVIES, HomeCategory.CONTINUE_SHOWS, HomeCategory.NEW_EPISODES, HomeCategory.MY_LIST,
    HomeCategory.LAST_CHANNELS, HomeCategory.SPORTS_NOW, HomeCategory.GAMES)


/** Starts a channel or a catch-up from any section (set by the app). */
object LiveNav {
    var watch: ((Channel) -> Unit)? = null
    var catchup: ((Channel, Programme) -> Unit)? = null
}

/** A wide picture for a TV show title from the guide (TMDB backdrop, else poster); null while looking or when none. */
@Composable
fun rememberShowArt(title: String): String? {
    val clean = title.substringAfter("24/7:").trim()
    return produceState<String?>(null, clean) {
        if (clean.length < 2) return@produceState
        val p = Programme("", clean, "", 0L, 0L)
        val info = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { GuideMeta.cachedInfo(p) ?: GuideMeta.lookup(p) }.getOrNull()
        }
        value = info?.backdrop ?: info?.poster
    }.value
}

/**
 * A show on Live TV: its artwork with the channel's logo (or name) on it, the title, when it's on,
 * and Watch / Replay / Remind me. Used on Home, Live TV and TV Shows.
 */
@Composable
fun LiveShowCard(live: LiveViewModel, ch: Channel, p: Programme, onWatch: () -> Unit, onReplay: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val tv = rememberIsTv()
    val w = if (tv) 260.dp else 220.dp
    val t = remember { System.currentTimeMillis() }
    val fmt = remember { java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault()) }
    val onNow = p.start <= t && p.end > t
    val past = p.end <= t
    var reminded by remember { mutableStateOf(false) }
    val art = p.icon ?: rememberShowArt(p.title)
    var logoFailed by remember(ch.logo) { mutableStateOf(false) }
    Column(Modifier.width(w)) {
        Box(Modifier.width(w).height(w * 9 / 16).focusRing(CardShape, 1.06f).clip(CardShape)
            .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF2B2D42), Color(0xFF1B1B1F))))
            .combinedClickable(onLongClick = { LiveMenu.open = ch to p }) {
                when {
                    onNow -> onWatch()
                    past -> onReplay()
                    else -> { Reminders.set(ctx, "air-" + ch.key + "-" + p.start, p.title, "Starting now on " + live.nameOf(ch), p.start); reminded = true }
                }
            }) {
            if (art != null) AsyncImage(model = art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            else Text(p.title, color = Color.White, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.Center).padding(12.dp))
            Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0x66000000), Color.Transparent, Color(0xCC000000)))))
            // The channel: its logo, else its name.
            Box(Modifier.align(Alignment.TopStart).padding(8.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xAA000000)).padding(horizontal = 6.dp, vertical = 3.dp)) {
                if (ch.logo != null && !logoFailed) AsyncImage(model = ch.logo, contentDescription = ch.name, contentScale = ContentScale.Fit,
                    onError = { logoFailed = true }, modifier = Modifier.size(44.dp, 26.dp))
                else Text(live.nameOf(ch), color = Color.White, style = MaterialTheme.typography.labelSmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = w * 0.6f))
            }
            Text(when { onNow -> "● " + Ui.tr("LIVE"); past -> "↺"; reminded -> "✓"; else -> "⏰" }, color = if (onNow) Color(0xFFFF5252) else Color.White,
                style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xAA000000)).padding(horizontal = 6.dp, vertical = 3.dp))
            if (onNow && p.end > p.start) {
                val f = ((t - p.start).toFloat() / (p.end - p.start)).coerceIn(0f, 1f)
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x55FFFFFF)))
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(f).height(3.dp).background(Color(0xFFE50914)))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(p.title, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        Text(when {
            onNow -> Ui.tr("Live now · until {0}").replace("{0}", fmt.format(p.end))
            past -> Ui.tr("Aired at {0}").replace("{0}", fmt.format(p.start))
            else -> fmt.format(p.start)
        } + (p.takeIf { it.season > 0 }?.let { "  ·  S${it.season} E${it.episode}" } ?: ""),
            style = MaterialTheme.typography.labelSmall, color = if (onNow) Color(0xFFFF6B6B) else Color(0xFFAAAAAA), maxLines = 1)
    }
}

/** Your shows on Live TV: tonight (Trakt shows and watchlist) and on now / starting soon. For Live TV and TV Shows. */
@Composable
fun LiveShowRows(live: LiveViewModel, followed: List<String>, title: @Composable (String, String) -> Unit) {
    if (Profiles.kids) return
    val tick by produceState(0L) { while (true) { value = System.currentTimeMillis() / 60_000; kotlinx.coroutines.delay(60_000) } }
    val tonight by produceState(emptyList<Pair<Channel, Programme>>(), followed, live.guideUpdatedAt, tick / 10) {
        value = if (followed.isEmpty()) emptyList()
            else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { live.onTonight(followed) }.getOrDefault(emptyList()) }
    }
    // Off the main thread: it walks every channel's guide (thousands on big playlists).
    val onNow by produceState(emptyList<Pair<Channel, Programme>>(), tick, live.guideUpdatedAt) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { runCatching { live.yourShowsOnNow() }.getOrDefault(emptyList()) }
    }
    val pad = if (rememberIsTv()) 10.dp else 12.dp
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (tonight.isNotEmpty()) Column {
            title(Ui.tr("On Live TV Tonight"), Ui.tr("your Trakt shows and watchlist"))
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(pad)) {
                items(tonight.distinctBy { "tn:" + it.first.key + it.second.start }, key = { "tn:" + it.first.key + it.second.start }) { (ch, p) ->
                    LiveShowCard(live, ch, p, onWatch = { LiveNav.watch?.invoke(ch) }, onReplay = { LiveNav.catchup?.invoke(ch, p) })
                }
            }
        }
        val more = onNow.filter { o -> tonight.none { it.first.key == o.first.key && it.second.start == o.second.start } }
        if (more.isNotEmpty()) Column {
            title(Ui.tr("Your Shows on Live TV"), Ui.tr("on now and starting soon"))
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(pad)) {
                items(more.distinctBy { "yo:" + it.first.key + it.second.start }, key = { "yo:" + it.first.key + it.second.start }) { (ch, p) ->
                    LiveShowCard(live, ch, p, onWatch = { LiveNav.watch?.invoke(ch) }, onReplay = { LiveNav.catchup?.invoke(ch, p) })
                }
            }
        }
    }
}

/** Last watched and most watched channels, with logos (or what's on now), for the Live TV list. */
@Composable
fun LiveChannelRows(live: LiveViewModel, title: @Composable (String, String) -> Unit) {
    val tv = rememberIsTv()
    val recent = live.recentChannels.distinctBy { it.key }.filter { EventEpg.onNow(it) != false }.take(20)
    val top = live.topWatched.distinctBy { it.first.key }
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (recent.isNotEmpty()) Column {
            title(Ui.tr("Last Watched Channels"), "")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(recent.distinctBy { "lw:" + it.key }, key = { "lw:" + it.key }) { ch -> ChannelCard(ch, live.nowNext(ch).first?.title, tv) { LiveNav.watch?.invoke(ch) } }
            }
        }
        if (top.isNotEmpty()) Column {
            title(Ui.tr("Top 10 Watched Channels"), "")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(top.distinctBy { "tw:" + it.first.key }, key = { "tw:" + it.first.key }) { (ch, _) -> ChannelCard(ch, live.nowNext(ch).first?.title, tv) { LiveNav.watch?.invoke(ch) } }
            }
        }
    }
}


/** Netflix, Hulu, Prime Video, Crunchyroll...: one press away ("Get" when the app isn't installed). Items for a row. */
fun androidx.compose.foundation.lazy.LazyListScope.streamingAppItems() {
    if (Profiles.kids) return
    items(StreamingApps.forMode.distinctBy { "sa:" + it.name }, key = { "sa:" + it.name }) { a -> StreamingAppTile(a) }
}

@Composable
fun StreamingAppTile(a: StreamingApps.App) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val tv = rememberIsTv()
    val have = remember(a.name) { StreamingApps.installed(ctx, a) != null }
    Box(Modifier.width(if (tv) 170.dp else 130.dp).aspectRatio(16f / 9f).focusRing(CardShape, 1.06f).clip(CardShape)
        .background(Color(a.color)).clickable { StreamingApps.open(ctx, a)?.let { m -> android.widget.Toast.makeText(ctx, Ui.tr(m), android.widget.Toast.LENGTH_SHORT).show() } },
        contentAlignment = Alignment.Center) {
        Text(a.name, color = Color.White, fontWeight = FontWeight.Black, style = MaterialTheme.typography.titleMedium)
        if (!have) Text("Get", color = Color.White, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).clip(RoundedCornerShape(4.dp)).background(Color(0x66000000)).padding(horizontal = 6.dp))
    }
}
