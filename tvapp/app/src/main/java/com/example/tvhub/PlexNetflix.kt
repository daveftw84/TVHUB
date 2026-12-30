package com.example.tvhub

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay

/** Accent for labels and progress bars: plain white, like the rest of the app (no brand colours). */
private val Accent = Color(0xFFF2F2F2)
private val NfBg = Color(0xFF141414)

/**
 * The Library tab's home, laid out like Netflix: a big rotating billboard, category pills, then rows:
 * Continue Watching (wide cards), New Episodes, Top 10 with big numbers, Recently Added per library,
 * Trending, your Trakt picks, Coming Soon and genre rows. Everything opens your Plex copy; titles you
 * don't have open a Trakt card where you can add them to your watchlist or collection.
 */
@Composable
fun NetflixHome(vm: PlexViewModel) {
    if (vm.showMyFiles) { MyFilesScreen { vm.showMyFiles = false }; return }
    if (vm.showAddons) { StremioScreen(vm) { vm.showAddons = false }; return }
    if (vm.showAnime) { AnimeScreen(vm) { vm.showAnime = false }; return }
    if (vm.showChannels) { MyChannelsScreen(vm) { vm.showChannels = false }; return }
    if (vm.showMyStuff) { MyStuffScreen(vm) { vm.showMyStuff = false }; return }
    if (vm.showTaste) { TasteScreen(vm) { vm.showTaste = false }; return }
    if (vm.showAiList) AiPlaylistDialog(vm) { vm.showAiList = false }
    val tv = rememberIsTv()
    LaunchedEffect(vm.server, TraktAccount.signedIn) {
        if (vm.hubContinue.isEmpty() && vm.hubSections.isEmpty()) vm.loadHub()
        vm.loadRecentByLibrary()
        if (vm.customRowItems.isEmpty()) vm.loadCustomRowItems()
        if (vm.pinnedTitles.isEmpty()) vm.loadPinnedTitles()
        if (vm.hubAi.isEmpty()) vm.loadAiPicks(emptyList())
        vm.loadTasteRows()
        vm.loadListRows()
    }
    var traktCard by remember { mutableStateOf<HubTitle?>(null) }
    // The Movies tab only shows movies, the TV Shows tab only shows shows.
    val sec = vm.section
    val keep: (List<HubTitle>) -> List<HubTitle> = { l -> l.filter { (sec == null || vm.inSection(it)) && !vm.isHidden(it) } }
    // Sports libraries live in the Sports section.
    val libs = vm.libraries.filter { sec == null || (it.type == sec && !vm.isSportsLibrary(it)) }
    val byLib = vm.recentByLibrary.filter { sec == null || (it.first.type == sec && !vm.isSportsLibrary(it.first)) }
    var addToList by remember { mutableStateOf<TraktId?>(null) }
    val openTitle: (HubTitle) -> Unit = { t ->
        val item = t.item
        when {
            item == null -> traktCard = t
            t.resume && item.playable -> vm.play(item)
            else -> vm.open(item)
        }
    }

    // Billboard picks: trending titles you have, then recently added, with a backdrop.
    val featured = remember(vm.hubTrending, vm.hubTrendingMovies, vm.hubTrendingShows, vm.recentByLibrary, sec) {
        ((vm.hubTrending + vm.hubTrendingMovies + vm.hubTrendingShows).mapNotNull { it.item } + byLib.flatMap { it.second.take(5) })
            .filter { (it.art != null || it.thumb != null) && (it.type == "movie" || it.type == "show") && vm.inSection(it.type) }
            .distinctBy { it.ratingKey }.take(8)
    }
    var heroIndex by remember { mutableIntStateOf(0) }
    var heroFocused by remember { mutableStateOf(false) }
    // TV: the title you rest on takes over the billboard (and plays its trailer), like the big streaming apps.
    var shownPreview by remember { mutableStateOf<PlexItem?>(null) }
    // About a second on a title starts its trailer: 0.4 s to take over the billboard, 0.6 s more for the trailer.
    LaunchedEffect(Previews.focused) { delay(400); if (tv) shownPreview = Previews.focused }
    DisposableEffect(Unit) { onDispose { Previews.clear() } }
    LaunchedEffect(featured.size, heroFocused, shownPreview) {
        if (featured.size < 2) return@LaunchedEffect
        while (true) { delay(9_000); if (!heroFocused && shownPreview == null) heroIndex = (heroIndex + 1) % featured.size }
    }
    val playFocus = remember { FocusRequester() }
    LaunchedEffect(featured.isNotEmpty()) { if (tv && featured.isNotEmpty()) try { playFocus.requestFocus() } catch (_: Exception) {} }

    val cardW: Dp = if (tv) 118.dp else 108.dp   // TV: a bit smaller, so a full row fits under the billboard
    // TV: rows glide so the focused card stays at the left edge, like Netflix.
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides
        (if (tv) PivotScroll else androidx.compose.foundation.gestures.LocalBringIntoViewSpec.current)) {
    // Billboard. On a TV it stays at the top (compact) while the rows scroll below it.
    // layer: 0 everything, 1 only the picture and trailer (TV: behind the whole page), 2 only the words and buttons.
    val billboard: @Composable (Dp, Boolean, Int) -> Unit = { boardH, compact, layer ->
            Box(Modifier.fillMaxWidth().height(boardH)) {
                val hero = (if (tv) shownPreview else null) ?: featured.getOrNull(heroIndex.coerceAtMost((featured.size - 1).coerceAtLeast(0)))
                if (layer != 2) Crossfade(targetState = hero, animationSpec = tween(400), label = "hero") { h ->
                    Box(Modifier.fillMaxSize()) {
                        var fan by remember(h) { mutableStateOf<Fanart.Art?>(null) }
                        if (Fanart.anyConfigured && h != null) LaunchedEffect(h) { fan = Fanart.bestForItem(h) }
                        // Fanart.tv comes first when you have a key; Plex's own art fills in.
                        val img = h?.let { if (tv) fan?.background ?: vm.backdrop(it) else phonePoster(vm, it.type == "show", it.tmdb, it.imdb, it.ratingKey, vm.poster(it, 600)) }
                        if (img != null) AsyncImage(model = img, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                }
                // Autoplay preview: the trailer from your Plex server, muted, after a moment on the title.
                if (layer != 2 && hero != null && Previews.on) {
                    var trailer by remember(hero.ratingKey) { mutableStateOf<Previews.Trailer?>(null) }
                    LaunchedEffect(hero.ratingKey) {
                        // Only once you've stopped on a title: looking trailers up while you scroll past makes the TV slow.
                        delay(1_200)
                        trailer = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Previews.trailer(vm, hero) }
                    }
                    trailer?.let { u -> key(u.url) { PreviewVideo(u, Modifier.fillMaxSize()) } }
                }
                // Fades into the page, like Netflix. Full screen on a TV: clear at the top, dark behind the rows.
                if (layer == 1) Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color(0x55000000), 0.22f to Color.Transparent,
                    0.5f to Color(0x66141414), 0.72f to Color(0xDD141414), 1f to NfBg)))
                else if (layer == 0) Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x66000000), Color.Transparent, Color(0xAA141414), NfBg))))
                if (tv && layer != 2) Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color(0xDD141414), 0.4f to Color(0x66141414), 0.7f to Color.Transparent)))
                val pillsAlpha by androidx.compose.animation.core.animateFloatAsState(if (tv && TopBarAuto.hide) 0f else 1f, tween(250), label = "pills")
                if (layer != 1) Column(Modifier.align(Alignment.TopStart).padding(start = if (tv) 40.dp else 16.dp, top = 12.dp).graphicsLayer { alpha = pillsAlpha }) {
                    CategoryPills(vm, libs)
                }
                if (hero != null && layer != 1) Column(
                    Modifier.align(if (tv) Alignment.BottomStart else Alignment.BottomCenter)
                        .padding(start = if (tv) 40.dp else 16.dp, end = 16.dp, bottom = 18.dp)
                        .widthIn(max = if (tv) 520.dp else 600.dp),
                    horizontalAlignment = if (tv) Alignment.Start else Alignment.CenterHorizontally,
                ) {
                    Text(if (hero.type == "show") "S E R I E S" else "F I L M", color = Accent, fontWeight = FontWeight.Black, fontSize = 12.sp)
                    var fanLogo by remember(hero) { mutableStateOf<String?>(null) }
                    if (Fanart.anyConfigured) LaunchedEffect(hero) { fanLogo = Fanart.bestForItem(hero)?.logo }
                    // Title logo: Fanart.tv, then TMDB, then Plex's own.
                    var tmdbLogo by remember(hero) { mutableStateOf<String?>(null) }
                    if (fanLogo == null) LaunchedEffect(hero) { tmdbLogo = runCatching { Tmdb.forItem(hero)?.logo }.getOrNull() }
                    val logo = fanLogo ?: tmdbLogo ?: hero.clearLogo?.let { vm.image(it, 600, 240) }
                    if (logo != null) TitleLogo(logo, hero.displayTitle,
                        alignment = if (tv) Alignment.CenterStart else Alignment.Center,
                        modifier = Modifier.padding(vertical = 6.dp).height(if (compact) 64.dp else if (tv) 90.dp else 80.dp).fillMaxWidth())
                    else Text(hero.displayTitle, color = Color.White, fontWeight = FontWeight.Black, fontSize = if (compact) 32.sp else if (tv) 40.sp else 34.sp, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = TextStyle(shadow = Shadow(Color.Black, blurRadius = 12f)))
                    val meta = listOfNotNull(hero.year.takeIf { it > 0 }?.toString(), hero.contentRating,
                        hero.duration.takeIf { it > 0 && hero.type == "movie" }?.let { "${it / 3_600_000}h ${(it / 60_000) % 60}m" },
                        hero.genres.take(3).joinToString(" • ").ifEmpty { null }).joinToString("  ·  ")
                    if (meta.isNotEmpty()) Text(meta, color = Color(0xFFDDDDDD), style = MaterialTheme.typography.bodyMedium)
                    // Scores (IMDb, Rotten Tomatoes, Metacritic) when Plex or MDBList has them.
                    val scores = hero.ratings.filter { it.source == "imdb" || it.source == "rt" || it.source == "metacritic" }.distinctBy { it.source }
                        .joinToString("   ") { it.label }
                    if (scores.isNotEmpty()) Text(scores, color = Color(0xFFF5C518), fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.padding(top = 2.dp))
                    // The AI's line on why this title fits you (shows when you rest on an AI pick).
                    vm.aiWhy[hero.ratingKey]?.let { Text("✨ $it", color = Color(0xFFC9B6FF), fontSize = 13.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp)) }
                    if (tv) storyIn(when (hero.type) { "movie" -> "movies"; "show" -> "shows"; else -> null }, hero.imdb, hero.summary)?.let {
                        Text(it, color = Color(0xFFCCCCCC), maxLines = if (compact) 2 else 3, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp)) }
                    // Side by side on one line each; with very large text a button moves to the next line instead of being squeezed.
                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(Modifier.padding(top = 12.dp).onFocusChanged { heroFocused = it.hasFocus }, verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(if (tv) 10.dp else 8.dp, if (tv) Alignment.Start else Alignment.CenterHorizontally)) {
                        HeroButton("▶  Play", primary = true, modifier = Modifier.focusRequester(playFocus)) {
                            if (hero.playable) vm.play(hero) else vm.open(hero)
                        }
                        HeroButton("ⓘ  More Info") { vm.open(hero) }
                        if (TraktAccount.signedIn && !Profiles.kids && (hero.type == "movie" || hero.type == "show")) {
                            val ht = HubTitle(hero.displayTitle, "", null, hero, traktId = TraktId(hero.title, hero.imdb, hero.tmdb, hero.tvdb, hero.type == "show"))
                            HeroButton(if (vm.inMyList(ht)) "✓  " + Ui.tr("In My List") else "+  " + Ui.tr("My List")) { vm.toggleMyList(ht) }
                        }
                    }
                    if (featured.size > 1 && !compact) Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        featured.indices.forEach { i ->
                            Box(Modifier.size(if (i == heroIndex) 18.dp else 6.dp, 4.dp).clip(RoundedCornerShape(2.dp))
                                .background(if (i == heroIndex) Color.White else Color(0x66FFFFFF)))
                        }
                    }
                }
            }
    }
    val rows: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {
        // Continue Watching & New Episodes: what you're in the middle of, shows with a new episode first, then new
        // episodes of other shows you follow and this week's (on the Movies page, only movies are left).
        val cont = keep(if (sec == "movie") vm.hubContinue else vm.hubUpNext)
        // No title twice down the page: rows below skip what's already shown above (a row keeps all its titles if
        // removing repeats would leave it too short).
        val shown = HashSet<String>()
        fun idKey(t: HubTitle) = t.item?.ratingKey ?: t.traktId?.let { it.imdb ?: it.tmdb?.let { n -> "tmdb$n" } } ?: t.title.lowercase()
        fun fresh(l: List<HubTitle>): List<HubTitle> {
            val left = l.filter { idKey(it) !in shown }
            val use = if (left.size >= 3) left else l
            use.forEach { shown += idKey(it) }
            return use
        }
        cont.forEach { shown += idKey(it) }
        // Studio (Movies) and network (TV Shows) tiles right under the billboard; each opens its Brand Hub.
        if ((sec == "movie" || sec == "show") && Tmdb.configured && !Profiles.kids) item(key = "brands") {
            StudioBrandRow(if (sec == "show") Brands.networks else Brands.studios) { vm.openBrand(it) }
        }
        if (cont.isNotEmpty()) item {
            NfRow(if (sec == "movie") "Continue Watching" else "Continue Watching & New Episodes") {
                items(cont) { t -> WideCard(vm, t, tv, badge = vm.upNextBadge(t)) { openTitle(t) } }
            }
        }
        // Ask for something (like the big apps' voice prompts): your request becomes a row from your Plex.
        if (Ai.any && !Profiles.kids) {
            item(key = "ask") { AskBar(sec) { vm.ask(it) } }
            vm.askBusy?.let { q -> item(key = "askbusy") {
                Text("✨ " + Ui.tr("Finding \"{0}\" on your Plex…").replace("{0}", q), color = Color(0xFFBBBBBB), modifier = Modifier.padding(start = if (tv) 40.dp else 14.dp, top = 4.dp, bottom = 8.dp))
            } }
            vm.askRow?.let { r -> if (vm.askBusy == null) item(key = "askrow") {
                if (r.cards.isEmpty()) Text(r.reason, color = Color(0xFFBBBBBB), modifier = Modifier.padding(start = if (tv) 40.dp else 14.dp, top = 4.dp, bottom = 8.dp))
                else NfRow("✨ " + r.title, r.reason) { items(r.cards) { t -> NfPoster(t, cardW, caption = true) { openTitle(t) } } }
            } }
        }
        // ✨ Claude's picks for you.
        // Hide watched: everywhere on the menus (Continue Watching and New Episodes stay), or only in the AI rows.
        item(key = "aiwatched") {
            Row(Modifier.padding(horizontal = if (rememberIsTv()) 48.dp else 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill((if (vm.hideWatchedMenus) "✓ " else "") + Ui.tr("Hide watched")) { vm.toggleHideWatchedMenus() }
                if (!vm.hideWatchedMenus && (vm.hubAi.isNotEmpty() || vm.personalRows.isNotEmpty()))
                    Pill((if (vm.hideWatchedAi) "✓ " else "") + Ui.tr("Hide watched in AI rows")) { vm.toggleHideWatchedAi() }
            }
        }
        // While picks are being made, or when making them failed: say so, with a way to try again.
        if (vm.hubAi.isEmpty() && vm.aiStatus != null && AiPicks.on && !Profiles.kids) item(key = "aistatus") {
            Row(Modifier.padding(horizontal = if (rememberIsTv()) 48.dp else 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("✨ " + Ui.tr(vm.aiStatus ?: ""), color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp, modifier = Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(12.dp))
                Pill(Ui.tr("Try again")) { vm.loadAiPicks(emptyList(), force = true) }
            }
        }
        vm.hubAi.take(3).forEachIndexed { ri, row ->   // the rest show further down, between the endless rows
            val cards = vm.aiCards(keep(row.cards)).let { if (it.size >= 3) fresh(it) else it }
            // A mixed row on the Movies or TV Shows page keeps only its own kind: too few left and it's skipped.
            if (cards.size >= 3) item(key = "ai:$ri:" + row.title) { NfRow("✨ " + row.title, Ui.tr("AI pick") + " · " + row.reason,
                onSave = if (TraktAccount.signedIn) ({ vm.saveRowAsTraktList(row.title, cards) }) else null) { items(cards) { t -> NfPoster(t, cardW, badge = vm.aiBadge(t), caption = true) { Habits.picked(row.title, t.title); openTitle(t) } } } }
        }
        // Rows from the titles you picked ("Pick 3 you like"), or an invite to pick some.
        if (!Profiles.kids) {
            vm.personalRows.forEachIndexed { ri, row ->
                // Titles on your Plex first.
                val cards = vm.aiCards(keep(row.cards)).let { l -> if (vm.plexOnly) l.filter { it.item != null } else l }
                    .sortedByDescending { it.item != null }.let { if (it.size >= 3) fresh(it) else it }
                if (cards.size >= 3) item(key = "mine:$ri:" + row.title) { NfRow(row.title, row.reason) { items(cards) { t -> NfPoster(t, cardW, caption = true) { openTitle(t) } } } }
            }
            if (!Taste.picked) item(key = "tastecta") {
                Row(Modifier.padding(start = if (tv) 40.dp else 14.dp, top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Pill("❤  " + Ui.tr("Pick 3 you like for better picks")) { vm.showTaste = true }
                }
            }
        }
        // My List (your Trakt watchlist), this page's kind only.
        val myList = keep(vm.hubMyList).sortedByDescending { it.item != null }
        if ((sec == "movie" || sec == "show") && myList.isNotEmpty() && !Profiles.kids) item(key = "mylist") {
            NfRow("My List", Ui.tr("Trakt watchlist")) { items(myList) { t -> NfPoster(t, cardW, caption = true) { openTitle(t) } } }
        }
        myList.forEach { shown += idKey(it) }
        vm.customRows.filter { !it.rotate || it == vm.rotatingPick }.forEach { row ->
            val cards = keep(vm.customRowItems[row].orEmpty())
            if (cards.isNotEmpty()) item(key = "custom:" + row.type + row.id) {
                NfRow(row.name) { items(cards) { t -> NfPoster(t, cardW, caption = true, keep = vm.keepsWatched(row)) { openTitle(t) } } }
            }
        }
        // Streaming apps, then New & Popular on each service (titles on your Plex play here; others open the service's app).
        val pinsHere = keep(vm.pinnedTitles)
        if (pinsHere.isNotEmpty()) item(key = "pinnedtitles") { NfRow("📌 Pinned") { items(pinsHere) { t -> NfPoster(t, cardW) { openTitle(t) } } } }
        if ((sec == "movie" || sec == "show") && !Profiles.kids) item(key = "streamapps") { NfRow("Streaming Apps") { streamingAppItems() } }
        if ((sec == "movie" || sec == "show") && !Profiles.kids) vm.hubServices.forEachIndexed { ri, (service, all) ->
            val cards = keep(all)
            if (cards.isNotEmpty()) item(key = "svc:$ri:$service") {
                NfRow("New & Popular on $service") { items(cards) { t -> NfPoster(t, cardW) { openTitle(t) } } }
            }
        }
        // Your shows on Live TV (tonight, on now and starting soon), with their artwork.
        if (sec == "show") item(key = "liveshows") {
            val live: LiveViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
            LiveShowRows(live, vm.traktFollowed) { t, n ->
                Row(Modifier.padding(start = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
                    Text(t, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    if (n.isNotEmpty()) Text("  $n", style = MaterialTheme.typography.labelSmall, color = Color(0xFFAAAAAA), maxLines = 1, softWrap = false, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                }
            }
        }
        // New episodes not already up top (usually the ones not on your Plex yet).
        val newEps = vm.hubNewEpisodes.filter { idKey(it) !in shown && (it.item == null || cont.none { c -> c.item?.ratingKey == it.item.ratingKey }) }
        if (sec != "movie" && newEps.isNotEmpty()) item {
            NfRow("New Episodes", "of shows you watch") {
                items(newEps) { t -> NfPoster(t, cardW, keep = true, badge = if (t.resume) "NEW EPISODE" else null) { openTitle(t) } }
            }
        }
        val top = keep(vm.hubTrending + vm.hubTrendingMovies + vm.hubTrendingShows).filter { it.item != null }.distinctBy { it.item?.ratingKey }.take(10)
        if (top.size >= 3) item {
            NfRow(when (sec) { "movie" -> "Top 10 Movies on Your Server Today"; "show" -> "Top 10 Shows on Your Server Today"; else -> "Top 10 on Your Server Today" }) {
                itemsIndexed(top) { i, t -> TopTenCard(i + 1, t, cardW) { openTitle(t) } }
            }
        }
        // No Recently Added row here: new episodes have their own row, and new titles carry a "Recently Added" label.
        // The season's rows and today's rotating picks (new every visit).
        vm.hubDynamic.forEachIndexed { ri, (title, all) ->
            val cards = keep(all)
            if (cards.isNotEmpty()) item(key = "dyn:$ri:$title") { NfRow(title.removePrefix("🎲 "), if (title.startsWith("🎲")) "changes every visit" else "this season") { items(cards) { t -> NfPoster(t, cardW, caption = true) { openTitle(t) } } } }
        }
        // Trending (MDBList's most watched this week, TMDB's chart if MDBList can't answer): what's on Plex plays,
        // the rest can be added or requested. Then Top Rated, New to Streaming & Digital, In Theaters / Airing Today.
        if (sec != "show" && vm.hubTrendingMovies.isNotEmpty()) item(key = "trendm") {
            NfRow("Trending Movies", if (vm.trendingNote == "MDBList") Ui.tr("this week on MDBList") else Ui.tr("today on TMDB")) { items(keep(vm.hubTrendingMovies)) { t -> NfPoster(t, cardW) { openTitle(t) } } }
        }
        if (sec != "movie" && vm.hubTrendingShows.isNotEmpty()) item(key = "trends") {
            NfRow("Trending TV Shows", if (vm.trendingNote == "MDBList") Ui.tr("this week on MDBList") else Ui.tr("today on TMDB")) { items(keep(vm.hubTrendingShows)) { t -> NfPoster(t, cardW) { openTitle(t) } } }
        }
        vm.hubCharts.filter { sec == null || it.kind == sec }.forEachIndexed { ri, row ->
            val cards = keep(row.cards)
            if (cards.size >= 4) item(key = "chart:$ri:${row.kind}:${row.title}") {
                NfRow(row.title + (if (sec == null) " · " + Ui.tr(if (row.kind == "show") "TV Shows" else "Movies") else ""), row.note) {
                    items(cards) { t -> NfPoster(t, cardW) { openTitle(t) } }
                }
            }
        }
        val trendMore = keep(vm.hubTrending.drop(10))
        if (trendMore.isNotEmpty()) item {
            NfRow("Trending Now") { items(trendMore) { t -> NfPoster(t, cardW) { openTitle(t) } } }
        }
        if (sec != "movie" && vm.hubUpcoming.isNotEmpty()) item {
            NfRow("Coming Up on Your Shows", Ui.tr("next 14 days · your Watchlist and Collection")) { items(vm.hubUpcoming) { t -> NfPoster(t, cardW, keep = true, badge = t.subtitle.substringBefore(" ·")) { traktCard = t } } }
        }
        val soon = keep(vm.hubComingSoon)
        if (sec != "show" && soon.isNotEmpty()) item {
            NfRow("Coming Soon to Theaters", Ui.tr("TMDB · add to your collection")) { items(soon) { t -> NfPoster(t, cardW, badge = "SOON") { traktCard = t } } }
        }
        vm.hubSections.forEachIndexed { gi, group ->
            group.rows.map { it.copy(cards = keep(it.cards)) }.filter { it.cards.isNotEmpty() }.forEachIndexed { ri, row ->
                item(key = "sec:$gi:$ri:" + group.title + row.title) {
                    NfRow(if (row.title.contains(group.title, true)) row.title else "${row.title} · ${group.title}") {
                        items(row.cards) { t -> NfPoster(t, cardW, keep = row.keepWatched) { openTitle(t) } }
                    }
                }
            }
        }
        // Endless: more rows (TMDB, Trakt, MDBList, streaming services, genres, decades) load as you reach the bottom.
        if (sec == "movie" || sec == "show") {
            vm.endless(sec).forEachIndexed { i, row ->
                val cards = keep(row.cards).let { l -> l.filter { idKey(it) !in shown }.takeIf { it.size >= 6 } ?: l }
                if (cards.size >= 6) item(key = "endless:$i") {
                    NfRow(row.title, row.note, onSave = if (row.title.startsWith("✨ ") && TraktAccount.signedIn) ({ vm.saveRowAsTraktList(row.title, cards) }) else null) {
                        items(cards) { t -> NfPoster(t, cardW, caption = true) { openTitle(t) } }
                    }
                }
            }
            val loaded = vm.endless(sec).size
            if (!vm.endlessDone(sec)) item(key = "endless:more") {
                LaunchedEffect(sec, loaded) { vm.loadMoreEndless(sec) }
                Box(Modifier.fillMaxWidth().height(80.dp), contentAlignment = Alignment.Center) {
                    androidx.compose.material3.CircularProgressIndicator(Modifier.size(28.dp), color = Color(0xFF888888), strokeWidth = 3.dp)
                }
            }
        }
    }
    // "See All", or "More like this" from the title menu: the whole list as a grid.
    val seeAll = SeeAll.open
    val brand = vm.brandOpen
    if (brand != null) {
        androidx.activity.compose.BackHandler { vm.closeBrand() }
        BrandHubScreen(vm, brand, cardW) { openTitle(it) }
    } else if (seeAll != null) {
        androidx.activity.compose.BackHandler { SeeAll.open = null }
        Column(Modifier.fillMaxSize().background(NfBg).padding(top = if (tv) 24.dp else 8.dp)) {
            Text(seeAll.first, color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 20.dp, bottom = 14.dp))
            androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                androidx.compose.foundation.lazy.grid.GridCells.Adaptive(cardW + 4.dp),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
            ) { items(seeAll.second.size) { i -> val t = seeAll.second[i]; NfPoster(t, cardW, caption = true) { openTitle(t) } } }
        }
    } else if (tv) BoxWithConstraints(Modifier.fillMaxSize().background(NfBg)) {
        val boardH = maxHeight * 0.52f
        // The artwork (and its trailer) fills the whole screen; the words and the rows sit on top of it.
        billboard(maxHeight, true, 1)
        Column(Modifier.fillMaxSize()) {
            billboard(boardH, true, 2)
            // Rows keep their title in view (the focused card sits below it), and the top bar and pills hide while
            // you're in them, like the big streaming apps. Up to the billboard brings them back.
            val titleRoom = with(androidx.compose.ui.platform.LocalDensity.current) { 64.dp.toPx() }
            DisposableEffect(Unit) { onDispose { TopBarAuto.hide = false } }
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides remember(titleRoom) { rowPivot(titleRoom) }) {
                val rowsState = androidx.compose.foundation.lazy.rememberLazyListState()
                LazyColumn(Modifier.fillMaxWidth().weight(1f).onFocusChanged { TopBarAuto.hide = it.hasFocus }
                    // Once scrolled, the row above fades out at the top edge instead of leaving a cut-off strip (as on Home).
                    // Up to 19 dp of it shows (the focused poster grows, which moves its row down); a title with a note starts at 30 dp.
                    .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.run { if (rowsState.canScrollBackward) Offscreen else Auto } }
                    .drawWithContent {
                        drawContent()
                        if (rowsState.canScrollBackward) drawRect(Brush.verticalGradient(
                            0f to Color.Transparent, (20.dp.toPx() / size.height).coerceIn(0f, 1f) to Color.Transparent,
                            (28.dp.toPx() / size.height).coerceIn(0f, 1f) to Color.Black), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
                    },
                    state = rowsState, contentPadding = PaddingValues(bottom = 32.dp), content = rows)
            }
        }
    } else LazyColumn(Modifier.fillMaxSize().background(NfBg), contentPadding = PaddingValues(bottom = 32.dp)) {
        item { billboard(470.dp, false, 0) }
        rows()
    }
    }

    traktCard?.let { t ->
        val entry = TraktEntry(t.title, t.subtitle, t.traktId ?: TraktId(t.title, null, null, null, t.item?.type == "show"), t.poster, t.overview)
        TraktTitleSheet(vm, entry, t.item, onClose = { traktCard = null }, onAddToList = { addToList = entry.id; traktCard = null })
    }
    addToList?.let { id -> AddToTraktListDialog(vm, id) { addToList = null } }
}

@Composable
private fun CategoryPills(vm: PlexViewModel, libs: List<PlexLibrary>) {
    // Like Netflix: the section's name and a few pills. The extras sit behind "More".
    var more by remember { mutableStateOf(false) }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        item { Text(when (vm.section) { "movie" -> "Movies"; "show" -> "TV Shows"; else -> "Library" }, color = Accent, fontWeight = FontWeight.Black, fontSize = 22.sp, modifier = Modifier.padding(end = 10.dp)) }
        if (libs.size > 1) items(libs) { lib -> Pill(lib.title) { vm.openLibrary(lib) } }
        if (libs.size == 1) item { Pill(if (vm.section == "show") "All shows" else if (vm.section == "movie") "All movies" else libs[0].title) { vm.openLibrary(libs[0]) } }
        item { Pill("My Stuff") { vm.showMyStuff = true } }
        if (!Profiles.kids && Taste.picked) item { Pill("❤ " + Ui.tr("Your picks")) { vm.showTaste = true } }
        if (!Profiles.kids && TraktAccount.signedIn && Ai.any) item { Pill("✨ " + Ui.tr("New list with AI")) { vm.showAiList = true } }
        if (!Profiles.kids && (Taste.picked || vm.listRows.isNotEmpty()))
            item { Pill(if (vm.plexOnly) "✓ " + Ui.tr("Only on my Plex") else Ui.tr("Only on my Plex")) { vm.togglePlexOnly() } }
        // Genres sit up here as a menu (like the big streaming apps), not as a row of tiles further down.
        item {
            var open by remember { mutableStateOf(false) }
            Box {
                Pill("Genres ▾") { open = true }
                androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    TraktApi.GENRES.forEach { (id, label) ->
                        androidx.compose.material3.DropdownMenuItem(text = { Text(label, color = Color.White) }, onClick = {
                            open = false; vm.openTrakt(); vm.selectTraktTab(TraktTab.GENRES); vm.setTraktGenre(genre = id)
                        })
                    }
                }
            }
        }
        item { Pill("Search") { vm.openSearch() } }
        item { Pill(if (more) "Less ‹" else "More ›") { more = !more } }
        if (more) {
            item { Pill("Trakt") { vm.openTrakt() } }
            item { Pill("My files") { vm.showMyFiles = true } }
            item { Pill("My Channels") { vm.showChannels = true } }
            if (!Profiles.kids) item { Pill("Anime") { vm.showAnime = true } }
            if (!Profiles.kids) item { Pill("Add-ons") { vm.showAddons = true } }
        }
    }
}

@Composable
private fun Pill(label: String, onClick: () -> Unit) {
    Text(label, color = Color.White, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.focusRing(RoundedCornerShape(50), 1.05f).clip(RoundedCornerShape(50))
            .background(Color(0x33FFFFFF)).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp))
}

@Composable
private fun HeroButton(label: String, primary: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Text(label, color = if (primary) Color.Black else Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.focusRing(RoundedCornerShape(6.dp), 1.06f).clip(RoundedCornerShape(6.dp))
            .background(if (primary) Color.White else Color(0x99606060)).clickable(onClick = onClick)
            .padding(horizontal = if (rememberIsTv()) 22.dp else 10.dp, vertical = 10.dp))
}

/** A phone banner's picture: the poster without lettering when there is one ([usual] otherwise); null while it's being looked up. */
@Composable
internal fun phonePoster(vm: PlexViewModel, isShow: Boolean, tmdb: String?, imdb: String?, ratingKey: String?, usual: String?): String? {
    val shown by produceState(if (Tmdb.configured) null else usual, isShow, tmdb, imdb, ratingKey, Tmdb.configured) {
        value = vm.plainPoster(isShow, tmdb, imdb, ratingKey) ?: usual
    }
    return shown
}

@Composable
private fun NfRow(title: String, note: String? = null, onSeeAll: (() -> Unit)? = null, onSave: (() -> Unit)? = null, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    val tv = rememberIsTv()
    Column(Modifier.padding(top = 14.dp)) {
        // The note goes under the title (beside a long title it was squeezed into a tall, empty-looking column).
        Row(Modifier.padding(horizontal = if (tv) 40.dp else 14.dp), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text(title, color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                note?.let { Text(it, color = Color(0xFF8C8C8C), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            onSave?.let { Text("＋ " + Ui.tr("Save as Trakt list"), color = Color(0xFFBBBBBB), style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.focusRing(RoundedCornerShape(6.dp)).clickable(onClick = it).padding(4.dp)) }
            onSeeAll?.let { Text("See all ›", color = Color(0xFFBBBBBB), style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.focusRing(RoundedCornerShape(6.dp)).clickable(onClick = it).padding(4.dp)) }
        }
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides
            (if (tv) PivotScroll else androidx.compose.foundation.gestures.LocalBringIntoViewSpec.current)) {
            LazyRow(contentPadding = PaddingValues(horizontal = if (tv) 40.dp else 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
        }
    }
}

/** My Stuff: Continue Watching, your Trakt watchlist, favourites, recently watched and collection, and your lists, in one place. */
@Composable
fun MyStuffScreen(vm: PlexViewModel, onClose: () -> Unit) {
    val tv = rememberIsTv()
    androidx.activity.compose.BackHandler(onBack = onClose)
    LaunchedEffect(TraktAccount.signedIn) { vm.loadMyStuff() }
    var traktCard by remember { mutableStateOf<HubTitle?>(null) }
    var addToList by remember { mutableStateOf<TraktId?>(null) }
    val open: (HubTitle) -> Unit = { t ->
        val item = t.item
        when {
            item == null -> traktCard = t
            t.resume && item.playable -> vm.play(item)
            else -> vm.open(item)
        }
    }
    val cardW: Dp = if (tv) 118.dp else 108.dp
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides
        (if (tv) PivotScroll else androidx.compose.foundation.gestures.LocalBringIntoViewSpec.current)) {
    LazyColumn(Modifier.fillMaxSize().background(NfBg), contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp)) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = if (tv) 40.dp else 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(Ui.tr("My Stuff"), color = Color.White, fontWeight = FontWeight.Black, fontSize = 30.sp, modifier = Modifier.weight(1f))
                HeroButton("✕  " + Ui.tr("Close"), onClick = onClose)
            }
            // Shortcuts to everything else you keep.
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(horizontal = if (tv) 40.dp else 16.dp, vertical = 6.dp)) {
                if (TraktAccount.signedIn) {
                    item { Pill(Ui.tr("My Lists")) { onClose(); vm.openTrakt(); vm.selectTraktTab(TraktTab.LISTS) } }
                    item { Pill(Ui.tr("Top Rated by me")) { onClose(); vm.openTrakt(); vm.selectTraktTab(TraktTab.RATED) } }
                }
                item { Pill(Ui.tr("My Channels")) { onClose(); vm.showChannels = true } }
            }
        }
        val cont = vm.hubContinue
        if (cont.isNotEmpty()) item { NfRow("Continue Watching") { items(cont) { t -> WideCard(vm, t, tv) { open(t) } } } }
        vm.myStuff.forEachIndexed { ri, (name, cards) ->
            item(key = "ms:$ri:$name") { NfRow(name, "${cards.size}") { items(cards) { t -> NfPoster(t, cardW, caption = true, keep = true, badge = if (t.item == null) Ui.tr("NOT ON PLEX") else null) { open(t) } } } }
        }
        if (vm.myStuffLoading && vm.myStuff.isEmpty()) item { Text(Ui.tr("Loading…"), color = Color(0xFFBBBBBB), modifier = Modifier.padding(if (rememberIsTv()) 40.dp else 14.dp)) }
        if (!TraktAccount.signedIn) item {
            Text(Ui.tr("Sign in to Trakt (Settings › Accounts) to keep a watchlist, favourites and lists here, synced with your phone and other apps."),
                color = Color(0xFFBBBBBB), modifier = Modifier.padding(horizontal = if (rememberIsTv()) 40.dp else 14.dp, vertical = 16.dp))
        }
    }
    }
    traktCard?.let { t ->
        val entry = TraktEntry(t.title, t.subtitle, t.traktId ?: TraktId(t.title, null, null, null, t.item?.type == "show"), t.poster, t.overview)
        TraktTitleSheet(vm, entry, t.item, onClose = { traktCard = null }, onAddToList = { addToList = entry.id; traktCard = null })
    }
    addToList?.let { id -> AddToTraktListDialog(vm, id) { addToList = null } }
}

@Composable
private fun NfPoster(t: HubTitle, width: Dp, badge: String? = null, caption: Boolean = false, keep: Boolean = false, onClick: () -> Unit) {
    if (TitleMenu.isGone(t, keep)) return
    val shape = RoundedCornerShape(6.dp)
    // Picked-for-you rows (lectures, documentaries, odd artwork): the name under the picture, so you know what it is.
    if (caption) Column(Modifier.width(width)) {
        NfPoster(t, width, badge, false, keep, onClick)
        Text(t.title, color = Color(0xFFDDDDDD), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp))
    } else Box(Modifier.width(width).aspectRatio(2f / 3f).onFocusChanged { if (it.isFocused) Previews.focus(t.item) }.focusRing(shape, 1.1f).clip(shape).background(Color(0xFF2A2A2A)).titleMenuKey(t)
        .combinedClickable(onClick = onClick, onLongClick = { TitleMenu.open = t })) {
        Text(t.title, color = Color.White, style = MaterialTheme.typography.bodySmall, modifier = Modifier.align(Alignment.Center).padding(6.dp))
        t.poster?.let { AsyncImage(model = it, contentDescription = t.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        badge?.let {
            Text(shortScore(it), color = Color(0xFF0A0A0A), fontSize = 9.sp, fontWeight = FontWeight.Black, maxLines = 1,
                // Top left: many Plex posters carry their own rating strip along the bottom (Kometa overlays).
                modifier = Modifier.align(Alignment.TopStart).padding(5.dp).clip(RoundedCornerShape(3.dp)).background(Accent)
                    .padding(horizontal = 6.dp, vertical = 2.dp))
        } ?: if (t.progress <= 0f) CardBadges.of(t)?.let { CardLabel(it) } else Unit
        if (t.item != null && CardBadges.isTop(t)) TopTenTag(bottom = isScoreBadge(badge))
        if (t.item == null) Text("NOT ON PLEX", color = Color(0xFFDDDDDD), fontSize = 8.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).clip(RoundedCornerShape(3.dp)).background(Color(0xAA000000)).padding(horizontal = 4.dp, vertical = 1.dp))
        if (t.progress > 0f && t.progress < 0.97f) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(3.dp).background(Color(0x88000000))) {
            Box(Modifier.fillMaxWidth(t.progress).fillMaxHeight().background(Accent))
        }
    }
}

/** Continue Watching: a wide picture with the episode and a red progress bar, like Netflix. */
@Composable
private fun WideCard(vm: PlexViewModel, t: HubTitle, tv: Boolean, badge: String? = null, onClick: () -> Unit) {
    val w = if (tv) 240.dp else 200.dp
    val shape = RoundedCornerShape(6.dp)
    Column(Modifier.width(w)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).onFocusChanged { if (it.isFocused) Previews.focus(t.item) }.focusRing(shape, 1.06f).clip(shape).background(Color(0xFF2A2A2A)).titleMenuKey(t)
            .combinedClickable(onClick = onClick, onLongClick = { TitleMenu.open = t })) {
            val img = t.item?.let { vm.landscape(it) } ?: t.poster
            img?.let { AsyncImage(model = it, contentDescription = t.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA000000)))))
            Text("▶", color = Color.White, fontSize = 22.sp, modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(50))
                .background(Color(0x66000000)).padding(horizontal = 12.dp, vertical = 4.dp))
            // "NEW EPISODE" (aired in the last 10 days) or "Airs Tue 9 PM" (this week, nothing to play yet).
            badge?.let { Text(it, color = Color(0xFF0A0A0A), fontSize = 10.sp, fontWeight = FontWeight.Black, maxLines = 1,
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(3.dp)).background(Accent).padding(horizontal = 6.dp, vertical = 2.dp)) }
            if (t.progress > 0f) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(4.dp).background(Color(0x66FFFFFF))) {
                Box(Modifier.fillMaxWidth(t.progress.coerceIn(0.02f, 1f)).fillMaxHeight().background(Accent))
            }
        }
        Text(t.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
        Text(t.subtitle, color = Color(0xFF9A9A9A), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
    }
}

/** Top 10: a huge outlined number next to the poster. */
@Composable
private fun TopTenCard(n: Int, t: HubTitle, width: Dp, onClick: () -> Unit) {
    val shape = RoundedCornerShape(6.dp)
    Row(Modifier.onFocusChanged { if (it.isFocused) Previews.focus(t.item) }.focusRing(shape, 1.06f).clip(shape).clickable(onClick = onClick), verticalAlignment = Alignment.Bottom) {
        Text("$n", color = Color(0xFF141414), fontWeight = FontWeight.Black, fontSize = (width.value * 0.9f).sp,
            style = TextStyle(shadow = Shadow(Color(0xFFBBBBBB), blurRadius = 3f)), modifier = Modifier.padding(end = 0.dp).offset(x = 6.dp))
        Box(Modifier.width(width).aspectRatio(2f / 3f).clip(shape).background(Color(0xFF2A2A2A))) {
            t.poster?.let { AsyncImage(model = it, contentDescription = t.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        }
    }
}


private val GENRE_COLORS = listOf(Color(0xFFE53935), Color(0xFF8E24AA), Color(0xFF3949AB), Color(0xFF00897B), Color(0xFFF4511E),
    Color(0xFF6D4C41), Color(0xFF1E88E5), Color(0xFFD81B60), Color(0xFF43A047), Color(0xFFFFB300))

/** A colourful genre tile. */
@Composable
private fun GenreTile(label: String, color: Color, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.size(150.dp, 84.dp).focusRing(shape, 1.08f).clip(shape)
        .background(Brush.linearGradient(listOf(color, color.copy(alpha = 0.55f), Color(0xFF141414)))).clickable(onClick = onClick).padding(12.dp),
        contentAlignment = Alignment.BottomStart) {
        Text(label, color = Color.White, fontWeight = FontWeight.Black, fontSize = 18.sp)
    }
}

/** A library as a big picture tile (art from its newest title). */
@Composable
private fun LibraryTile(title: String, kind: String, art: String?, tv: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Box(Modifier.width(if (tv) 260.dp else 210.dp).aspectRatio(16f / 9f).focusRing(shape, 1.06f).clip(shape).background(Color(0xFF2A2A2A)).clickable(onClick = onClick)) {
        art?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x22000000), Color(0xDD000000)))))
        Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
            Text(title, color = Color.White, fontWeight = FontWeight.Black, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(kind, color = Color(0xFFCCCCCC), style = MaterialTheme.typography.bodySmall)
        }
    }
}

/**
 * A library's own home (Movies, TV, 4K...), Netflix-style: a rotating billboard from this library, our rows
 * first (Continue Watching, then Trakt's trending / popular in this library), then Plex's rows, with shortcut
 * tiles for Genres, Collections, Trakt and A–Z.
 */
@Composable
fun LibraryNetflix(vm: PlexViewModel, lib: PlexLibrary) {
    val tv = rememberIsTv()
    val rows = vm.libOurRows
    val featured = remember(rows) { rows.filter { it.style != "wide" }.flatMap { it.items.take(3) }.filter { it.art != null && (it.type == "movie" || it.type == "show") }.distinctBy { it.ratingKey }.take(8) }
    var heroIndex by remember { mutableIntStateOf(0) }
    LaunchedEffect(featured.size) { if (featured.size > 1) while (true) { delay(9_000); heroIndex = (heroIndex + 1) % featured.size } }
    val cardW: Dp = if (tv) 132.dp else 108.dp
    LazyColumn(Modifier.fillMaxSize().background(NfBg), contentPadding = PaddingValues(bottom = 32.dp)) {
        featured.getOrNull(heroIndex.coerceAtMost((featured.size - 1).coerceAtLeast(0)))?.let { hero ->
            item {
                Box(Modifier.fillMaxWidth().height(if (tv) 360.dp else 420.dp)) {
                    Crossfade(targetState = hero, animationSpec = tween(700), label = "libhero") { h ->
                        AsyncImage(model = if (tv) vm.backdrop(h) else vm.poster(h, 600), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x55000000), Color.Transparent, Color(0xAA141414), NfBg))))
                    Column(Modifier.align(if (tv) Alignment.BottomStart else Alignment.BottomCenter).padding(start = if (tv) 40.dp else 16.dp, end = 16.dp, bottom = 16.dp),
                        horizontalAlignment = if (tv) Alignment.Start else Alignment.CenterHorizontally) {
                        Text(lib.title.uppercase(), color = Accent, fontWeight = FontWeight.Black, fontSize = 12.sp, letterSpacing = 3.sp)
                        val logo = hero.clearLogo?.let { vm.image(it, 600, 240) }
                        if (logo != null) AsyncImage(model = logo, contentDescription = hero.displayTitle, contentScale = ContentScale.Fit,
                            modifier = Modifier.padding(vertical = 6.dp).height(76.dp).fillMaxWidth(if (tv) 0.4f else 0.8f))
                        else Text(hero.displayTitle, color = Color.White, fontWeight = FontWeight.Black, fontSize = 32.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = TextStyle(shadow = Shadow(Color.Black, blurRadius = 12f)))
                        Text(listOfNotNull(hero.year.takeIf { it > 0 }?.toString(), hero.contentRating, hero.genres.take(3).joinToString(" • ").ifEmpty { null }).joinToString("  ·  "),
                            color = Color(0xFFDDDDDD), style = MaterialTheme.typography.bodyMedium)
                        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            HeroButton("▶  Play", primary = true) { if (hero.playable) vm.play(hero) else vm.open(hero) }
                            HeroButton("ⓘ  More Info") { vm.open(hero) }
                        }
                    }
                }
            }
        }
        // Shortcuts: genres, collections, Trakt lists, everything A to Z.
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = if (tv) 40.dp else 14.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { GenreTile("Genres", Color(0xFFE53935)) { vm.selectLibTab(LibTab.CATEGORIES) } }
                item { GenreTile("Collections", Color(0xFF8E24AA)) { vm.selectLibTab(LibTab.COLLECTIONS) } }
                if (lib.type == "movie" || lib.type == "show") item { GenreTile("Trakt", Color(0xFFED1C24)) { vm.selectLibTab(LibTab.TRAKT) } }
                item { GenreTile("A – Z", Color(0xFF1E88E5)) { vm.selectLibTab(LibTab.BROWSE) } }
            }
        }
        if (rows.isEmpty()) item { Text("Building your rows…", color = Color.White, modifier = Modifier.padding(horizontal = if (rememberIsTv()) 40.dp else 14.dp, vertical = 16.dp)) }
        rows.forEachIndexed { ri, r ->
            item(key = "lib:$ri:" + r.title) {
                NfRow(r.title, note = r.note, onSeeAll = r.seeAll?.let { path -> { vm.openGrid(r.title, path) } }) {
                    if (r.style == "top10") itemsIndexed(r.items) { i, m ->
                        TopTenCard(i + 1, HubTitle(m.displayTitle, "", vm.poster(m), m), cardW) { vm.open(m) }
                    } else items(r.items) { m ->
                        val t = HubTitle(m.displayTitle, m.displaySubtitle.orEmpty(), vm.poster(m), m, m.progress, m.summary)
                        if (r.style == "wide") WideCard(vm, t, tv) { if (m.playable) vm.play(m) else vm.open(m) } else NfPoster(t, cardW) { vm.open(m) }
                    }
                }
            }
        }
    }
}


/** A row of studio / network tiles (TMDB logos drawn in white on a dark card). */
@Composable
private fun StudioBrandRow(brands: List<Brands.Brand>, onOpen: (Brands.Brand) -> Unit) {
    val tv = rememberIsTv()
    val w = if (tv) 150.dp else 128.dp
    CardRows {
        LazyRow(contentPadding = PaddingValues(horizontal = if (tv) 40.dp else 14.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(brands.distinctBy { (if (it.network) "n" else "c") + it.id }, key = { (if (it.network) "n" else "c") + it.id }) { b -> BrandTile(b, w) { onOpen(b) } }
        }
    }
}

@Composable
private fun BrandTile(b: Brands.Brand, width: Dp, onClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    val logo by produceState<String?>(null, b) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Brands.logo(b) } }
    Box(
        Modifier.width(width).aspectRatio(16f / 9f).focusRing(shape, 1.05f).clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFF1B1E26), Color(0xFF252A35))))
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (logo != null) AsyncImage(model = logo, contentDescription = b.name, contentScale = ContentScale.Fit,
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Color.White), modifier = Modifier.fillMaxSize())
        else Text(b.name, color = Color.White, fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 2)
    }
}

/** A studio's or network's page: banner with its logo, "Only on My Plex", and shelves from TMDB. */
@Composable
private fun BrandHubScreen(vm: PlexViewModel, b: Brands.Brand, cardW: Dp, open: (HubTitle) -> Unit) {
    val tv = rememberIsTv()
    val logo by produceState<String?>(null, b) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { Brands.logo(b) } }
    val first = remember { FocusRequester() }
    LaunchedEffect(b) { if (tv) runCatching { kotlinx.coroutines.delay(150); first.requestFocus() } }
    LazyColumn(Modifier.fillMaxSize().background(NfBg), contentPadding = PaddingValues(bottom = 32.dp)) {
        item(key = "banner") {
            Box(Modifier.fillMaxWidth().height(if (tv) 260.dp else 220.dp)) {
                vm.brandBackdrop?.let { AsyncImage(model = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x88000000), Color(0x55000000), NfBg))))
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (logo != null) AsyncImage(model = logo, contentDescription = b.name, contentScale = ContentScale.Fit,
                        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Color.White), modifier = Modifier.height(if (tv) 80.dp else 64.dp).width(280.dp))
                    else Text(b.name, color = Color.White, fontWeight = FontWeight.Black, fontSize = 34.sp)
                    Spacer(Modifier.height(14.dp))
                    Box(Modifier.focusRequester(first)) {
                        Pill((if (vm.brandPlexOnly) "✓ " else "") + Ui.tr("Only on My Plex")) { vm.brandPlexOnly = !vm.brandPlexOnly }
                    }
                }
            }
        }
        val shelves = vm.brandShelves.map { (t, l) -> t to (if (vm.brandPlexOnly) l.filter { it.item != null } else l) }.filter { it.second.isNotEmpty() }
        shelves.forEachIndexed { i, (title, cards) ->
            item(key = "bshelf:$i:$title") {
                NfRow(title) { items(cards) { t -> NfPoster(t, cardW, badge = vm.brandBadge(t), caption = true) { open(t) } } }
            }
        }
        if (vm.brandLoading) item(key = "bload") {
            Box(Modifier.fillMaxWidth().height(80.dp), contentAlignment = Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator(Modifier.size(28.dp), color = Color(0xFF888888), strokeWidth = 3.dp)
            }
        } else if (shelves.isEmpty()) item(key = "bnone") {
            Text(Ui.tr(if (vm.brandPlexOnly) "Nothing from here is on your Plex yet." else "Nothing found."), color = Color(0xFFBBBBBB), modifier = Modifier.padding(if (rememberIsTv()) 40.dp else 14.dp))
        }
    }
}
