package com.example.tvhub

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.lifecycle.viewmodel.compose.viewModel

/** Each section's colour in the menus. */
private fun tabColor(name: String): androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color(when (name) {
    "HOME" -> 0xFF4D8DFF; "LIVE" -> 0xFFFF5A5F; "GUIDE" -> 0xFF26C6DA; "LIBRARY", "MOVIES", "SHOWS" -> 0xFFFFB300; "YOUTUBE" -> 0xFFFF3D3D
    "MUSIC" -> 0xFFEC407A; "SPORTS" -> 0xFF43A047; "GAMES" -> 0xFF8E5CF7; "RECORDINGS" -> 0xFFFF7043; "FILES" -> 0xFF8D6E63; "WEB" -> 0xFF29B6F6; else -> 0xFF90A4AE
})

private enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Home", HubIcons.Home),
    LIVE("Live TV", HubIcons.LiveTv),
    GUIDE("Guide", HubIcons.Guide),
    LIBRARY("Library", HubIcons.Library),
    MOVIES("Movies", HubIcons.Movies),
    SHOWS("TV Shows", HubIcons.Shows),
    YOUTUBE("YouTube", HubIcons.YouTube),
    MUSIC("Music", HubIcons.Music),
    SPORTS("Sports", HubIcons.Sports),
    GAMES("Games", HubIcons.Games),
    RECORDINGS("Recordings", HubIcons.Recordings),
    FILES("Files", HubIcons.Files),
    WEB("Web", HubIcons.Web),
    SETTINGS("Settings", HubIcons.Settings);
    /** The Plex browser: Movies, TV Shows, or (kids, links from elsewhere) the whole Library. */
    val plex: Boolean get() = this == LIBRARY || this == MOVIES || this == SHOWS
}

@Composable
fun App() {
    // On a TV the remote's focus must be obvious from the sofa: every Material button, switch, menu item and plain
    // clickable gets a stronger focus tint than Material's default (about 10%, hard to see on a TV).
    val ripple = if (rememberIsTv()) RippleConfiguration(rippleAlpha = TV_RIPPLE) else LocalRippleConfiguration.current
    androidx.compose.runtime.CompositionLocalProvider(LocalRippleConfiguration provides ripple) { AppContent() }
}

private val TV_RIPPLE = androidx.compose.material.ripple.RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0.32f, hoveredAlpha = 0.08f, pressedAlpha = 0.16f)

@Composable
private fun AppContent() {
    // Settings > Appearance > Theme: OLED is pure black.
    val oled = Opt.str("theme", "dark") == "oled"
    val black = androidx.compose.ui.graphics.Color.Black
    val scheme = if (Profiles.kids) darkColorScheme() else HubColors
    MaterialTheme(colorScheme = if (oled) scheme.copy(background = black, surface = black, surfaceContainerLowest = black) else scheme) {
        Surface(Modifier.fillMaxSize().then(if (oled) Modifier else Modifier.hubBackground()), color = if (oled) MaterialTheme.colorScheme.background else androidx.compose.ui.graphics.Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onBackground) {
            val ctx = LocalContext.current
            val vm: LiveViewModel = viewModel()
            val plex: PlexViewModel = viewModel()
            val games: GamesViewModel = viewModel()
            val tube: YouTubeViewModel = viewModel()
            val music: MusicViewModel = viewModel()
            val appScope = androidx.compose.runtime.rememberCoroutineScope()
            val sports: SportsViewModel = viewModel()
            // Phones: Live TV shows the channel list first; picking a channel opens the player.
            var phonePlayer by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }   // survives turning the phone
            var more by remember { mutableStateOf(false) }
            var kidSwitch by remember { mutableStateOf(false) }
            var tvControl by remember { mutableStateOf(false) }
            val tv = rememberIsTv()
            remember { Opt.init(ctx); Playlists.load(ctx); true }
            // Sections that need an account stay hidden until it's added: Live TV, the Guide and Sports need a playlist,
            // Library (movies and TV shows) needs Plex. Kids profiles also hide what a grown-up turned off.
            fun hidden(t: Tab) = Profiles.blocks(t.name) ||
                (!SetupUi.hasLive && (t == Tab.LIVE || t == Tab.GUIDE || t == Tab.SPORTS)) ||
                (!SetupUi.showAll && !plex.hasAccount && t.plex)
            var tab by remember {
                // Settings > App Behavior > "On app load open" (or where you left off).
                Opt.init(ctx)
                val start = Opt.str(Opt.START_TAB, "HOME").let { if (it == "LAST") Opt.str("last_tab", "HOME") else it }.let { if (it == "LIBRARY" && !Profiles.kids) "MOVIES" else it }
                mutableStateOf(Tab.values().firstOrNull { it.name == start && it != Tab.SETTINGS && !hidden(it) } ?: Tab.HOME)
            }
            // Straight to storage: a tab change shouldn't wake every screen watching the options.
            LaunchedEffect(tab) { Opt.prefs()?.edit()?.putString("last_tab", tab.name)?.apply() }
            // A review or behind-the-scenes clip picked on a title page plays in the YouTube player.
            LaunchedEffect(TubeClips.open) { TubeClips.open?.let { v -> tube.play(v); tab = Tab.YOUTUBE; TubeClips.open = null } }
            // Movies and TV Shows are the same Plex browser, each showing only its own kind.
            LaunchedEffect(tab) {
                when (tab) { Tab.MOVIES -> plex.section = "movie"; Tab.SHOWS -> plex.section = "show"; Tab.LIBRARY -> plex.section = null; else -> {} }
            }
            // Where a Plex title opens: Movies for a film, TV Shows for a show or episode (kids have one Library).
            fun plexTab(type: String? = null): Tab = when {
                Profiles.kids -> Tab.LIBRARY
                type == "movie" -> Tab.MOVIES
                type == "show" || type == "season" || type == "episode" -> Tab.SHOWS
                tab.plex -> tab
                else -> Tab.LIBRARY
            }
            // Going to a section that isn't set up yet (a remote button, "Sign in to Plex", a shortcut): Home, and the
            // setup step that adds it.
            LaunchedEffect(tab, SetupUi.hasLive, plex.hasAccount) {
                if (hidden(tab)) {
                    if (!Profiles.kids && !Profiles.blocks(tab.name)) SetupUi.open(if (tab.plex) SetupStep.PLEX else SetupStep.LIVE)
                    tab = Tab.HOME
                }
            }
            // My Channels live in Live TV and the Guide too: picking one there opens the channel player.
            MyChannels.plexRef = plex
            MyChannels.watchFromLive = { d -> MyChannels.pendingWatch = d; plex.showChannels = true; tab = plexTab() }
            SportMix.open = { k -> SportMix.pending = k; tab = Tab.SPORTS }
            LaunchedEffect(MyChannels.all, vm.allChannels.size) { kotlinx.coroutines.delay(4000); MyChannels.warm(ctx) }
            // Channels made automatically: this profile's favorite shows, and themes in your Plex library (UFC, learning...).
            LaunchedEffect(plex.libraries, Profiles.active?.id) {
                kotlinx.coroutines.delay(6000)
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { AutoChannels.updateFavorites(plex); AutoChannels.firstRun(plex) } }
            }
            // Smart channels (For You TV, Binge Catch-Up, a kid's own TV...): made once the library, AI rows or kids'
            // shows are in, and checked every hour so day-scheduled ones start each new day at midnight.
            LaunchedEffect(plex.libraries, Profiles.active?.id, plex.hubAi.firstOrNull()?.title, plex.kidsShows.size) {
                kotlinx.coroutines.delay(8000)
                while (true) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { SmartChannels.update(plex) } }
                    kotlinx.coroutines.delay(3600_000L)
                }
            }
            // A title started from Home goes back to Home when the player closes.
            var playFromHome by remember { mutableStateOf(false) }
            var crash by remember { mutableStateOf(CrashLog.read(ctx)) }
            val clipboard = LocalClipboardManager.current

            val onLiveTabs = tab == Tab.LIVE || tab == Tab.GUIDE
            // A video playing full screen (Live TV, Plex or YouTube) pauses the music.
            val videoActive = (onLiveTabs && vm.current != null && !vm.listMode) || (plex.playing != null && tab.plex) ||
                (tube.playing != null && tab == Tab.YOUTUBE) || FullVideo.count > 0
            LaunchedEffect(videoActive) { if (videoActive) MusicPlayer.pause() }
            // TV: a video on screen fills it; the side menu comes back when the player closes.
            val tvFullVideo = (tab == Tab.LIVE && vm.current != null && !vm.listMode) || (plex.playing != null && tab.plex) ||
                (tube.playing != null && tab == Tab.YOUTUBE) || FullVideo.count > 0
            // Never let the screen sleep while a video plays (phones dim and lock otherwise).
            val keepAwake = videoActive || plex.playing != null || tube.playing != null || CastHub.castTitle != null
            DisposableEffect(keepAwake) {
                val w = (ctx as? android.app.Activity)?.window
                if (keepAwake) w?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else w?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                onDispose { }
            }
            // Auto frame rate: back to the TV's normal refresh rate when you leave Live TV.
            LaunchedEffect(onLiveTabs) { if (!onLiveTabs) Afr.reset(ctx as? android.app.Activity) }
            val activity = ctx as? android.app.Activity

            // Button Mapper: remote buttons mapped to actions.
            LaunchedEffect(Buttons.pending) {
                val action = Buttons.pending?.first ?: return@LaunchedEffect
                Buttons.done()
                when (action) {
                    Buttons.Action.HOME -> tab = Tab.HOME
                    Buttons.Action.LIVE -> tab = Tab.LIVE
                    Buttons.Action.GUIDE -> tab = Tab.GUIDE
                    Buttons.Action.LIBRARY -> tab = if (Profiles.kids) Tab.LIBRARY else Tab.MOVIES
                    Buttons.Action.YOUTUBE -> tab = Tab.YOUTUBE
                    Buttons.Action.MUSIC -> tab = Tab.MUSIC
                    Buttons.Action.GAMES -> tab = Tab.GAMES
                    Buttons.Action.SETTINGS -> tab = Tab.SETTINGS
                    Buttons.Action.SEARCH -> { tab = Tab.HOME; Buttons.searchRequested = true }
                    Buttons.Action.LAST_CHANNEL -> { vm.playLast(); tab = Tab.LIVE }
                    Buttons.Action.CHANNEL_UP -> { vm.next(); if (!onLiveTabs) tab = Tab.LIVE }
                    Buttons.Action.CHANNEL_DOWN -> { vm.previous(); if (!onLiveTabs) tab = Tab.LIVE }
                    Buttons.Action.FAVORITE -> vm.current?.let { vm.toggleFavorite(it) }
                    Buttons.Action.FAVORITES -> { tab = Tab.LIVE; vm.selectGroup(1); if (tv) TvMenuRequest.openList = true }
                    Buttons.Action.ADD_CORNER -> { if (!onLiveTabs && plex.playing == null && tube.playing == null) tab = Tab.LIVE; Corners.picking = true }
                    Buttons.Action.LAYOUT -> Corners.cycleLayout()
                    Buttons.Action.CORNER_SOUND -> Corners.cycleSound()
                    Buttons.Action.CLOSE_CORNERS -> Corners.closeAll()
                    Buttons.Action.MUSIC_PLAY_PAUSE -> MusicPlayer.toggle()
                    Buttons.Action.MUSIC_NEXT -> MusicPlayer.next()
                    Buttons.Action.MINI_PLAYER -> vm.toggleMiniPlayer()
                    Buttons.Action.FLOAT -> if (activity != null && Pip.canEnter()) Pip.enter(activity)
                }
            }

            // The assistant (Claude): what its tools do in the app.
            var partyScreen by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                Assistant.actions = assistantActions(ctx, vm, plex, tube,
                    go = { screen -> Tab.values().firstOrNull { it.name.equals(screen, true) }?.let { if (it == Tab.LIVE) phonePlayer = !tv; tab = it } },
                    onParty = { Assistant.open = false; partyScreen = true })
                // The web app this device can host for its Wi-Fi uses this device's Plex and channel list.
                WebHost.plex = { plex.server }
                WebHost.channels = { vm.allChannels }
                // Watch party: what's playing here, and how to play what a friend put on.
                Party.whatsOn = {
                    plex.playing?.let { it0 ->
                        org.json.JSONObject().put("type", "plex").put("title", it0.displayTitle).put("rk", it0.ratingKey).put("server", plex.server?.name)
                            .put("guid", it0.guid).put("year", it0.year).put("itemType", it0.type).put("show", it0.showTitle).put("season", it0.season).put("episode", it0.index)
                    } ?: tube.playing?.let { v -> org.json.JSONObject().put("type", "youtube").put("title", v.title).put("url", v.url).put("channel", v.channel).put("thumb", v.thumb) }
                    ?: vm.current?.let { c -> org.json.JSONObject().put("type", "live").put("title", vm.nameOf(c)).put("name", c.name).put("tvgId", c.tvgId) }
                }
                Party.opener = { md -> partyOpen(md, ctx, vm, plex, tube) { screen -> Tab.values().firstOrNull { it.name.equals(screen, true) }?.let { if (it == Tab.LIVE) phonePlayer = !tv; tab = it } } }
            }

            // Said to Google Assistant ("Hey Google, play ESPN on TV Hub") or on a watch: a channel, something on Plex,
            // a show on TV now, a YouTube video, or the search with the words (VoiceControl).
            LaunchedEffect(Voice.pending) {
                val said = Voice.pending ?: return@LaunchedEffect
                Voice.done()
                val target = if (said.startsWith("play:") || said.startsWith("search:")) said else "play:$said"
                when (VoiceControl.carryOut(target, vm, plex, tube)) {
                    VoiceControl.Where.LIVE -> { phonePlayer = true; tab = Tab.LIVE }
                    VoiceControl.Where.LIBRARY -> tab = plexTab(plex.playing?.type)
                    VoiceControl.Where.YOUTUBE -> tab = Tab.YOUTUBE
                    VoiceControl.Where.SEARCH -> { tab = Tab.HOME; Buttons.searchRequested = true }
                    VoiceControl.Where.HOME -> tab = Tab.HOME
                    VoiceControl.Where.GUIDE -> tab = Tab.GUIDE
                    VoiceControl.Where.NONE -> {}
                }
            }

            // TV Hub's rows on the TV's own home screen (Continue Watching, Live TV, trending), refreshed when the data
            // changes. Kids profiles leave them as they were.
            if (tv) LaunchedEffect(plex.hubContinue, plex.hubTrendingMovies, plex.hubTrendingShows, vm.favoriteChannels, vm.recentChannels, Opt.bool(TvHomeRows.ENABLED, true)) {
                if (Profiles.kids) return@LaunchedEffect
                kotlinx.coroutines.delay(4000)   // let the rows settle first
                val cont = plex.hubContinue.map { TvHomeRows.titleCard(it) }
                val live = (vm.favoriteChannels + vm.recentChannels).distinctBy { it.key }.take(20)
                    .map { ch -> TvHomeRows.channelCard(ch, vm.nowNext(ch).first?.title) }
                val rows = listOf(
                    "Continue Watching" to cont,
                    "Live TV" to live,
                    "Trending Movies" to plex.hubTrendingMovies.map { TvHomeRows.titleCard(it) },
                    "Trending TV Shows" to plex.hubTrendingShows.map { TvHomeRows.titleCard(it) },
                )
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { TvHomeRows.publish(ctx, rows, cont.filter { it.target.startsWith("plex:") }) }
                }
            }

            // A home screen shortcut opened a menu.
            LaunchedEffect(Shortcuts.pending) {
                val target = Shortcuts.pending ?: return@LaunchedEffect
                Shortcuts.done()
                when {
                    target.startsWith("tab:") -> Tab.values().firstOrNull { it.name == target.removePrefix("tab:") }?.let { tab = it }
                    target.startsWith("group:") -> {
                        tab = Tab.LIVE
                        val g = target.removePrefix("group:")
                        // Groups load with the playlist; wait for it.
                        repeat(40) { if (vm.groups.contains(g)) { vm.selectGroup(vm.groups.indexOf(g)); return@LaunchedEffect }; kotlinx.coroutines.delay(500) }
                    }
                    target == "trakt" -> { tab = plexTab(); plex.openTrakt() }
                    // Cards on the TV's home screen (TvHomeRows): play from Plex, tune a channel, or open a title's page.
                    target.startsWith("plex:") -> {
                        val parts = target.split(":")
                        val key = parts.getOrNull(1).orEmpty()
                        val at = parts.getOrNull(2)?.toLongOrNull() ?: 0L
                        repeat(30) { if (plex.server != null) return@repeat; kotlinx.coroutines.delay(500) }
                        if (plex.playByKey(key, at)) { playFromHome = true; tab = plexTab(plex.playing?.type) }
                    }
                    target.startsWith("chan:") -> {
                        val key = target.removePrefix("chan:")
                        tab = Tab.LIVE; phonePlayer = true
                        // Channels load with the playlist; wait for it.
                        repeat(60) { vm.allChannels.firstOrNull { it.key == key }?.let { vm.play(it); return@LaunchedEffect }; kotlinx.coroutines.delay(500) }
                    }
                    target.startsWith("title:") -> {
                        val parts = target.split(":", limit = 4)
                        val show = parts.getOrNull(1) == "s"
                        val imdb = parts.getOrNull(2)?.ifEmpty { null }
                        val name = parts.getOrNull(3).orEmpty()
                        tab = Tab.HOME
                        HomeOpen.title = HubTitle(name, "", imdb?.let { Cinemeta.poster(it) }, null, traktId = TraktId(name, imdb, null, null, show))
                    }

                    target.startsWith("plexlib:") -> {
                        tab = Tab.LIBRARY
                        val id = target.removePrefix("plexlib:")
                        repeat(40) { plex.libraries.firstOrNull { it.id == id }?.let { plex.openLibrary(it); return@LaunchedEffect }; kotlinx.coroutines.delay(500) }
                    }
                }
            }

            // Something cast to this TV (from TV Hub on a phone, or a DLNA app).
            LaunchedEffect(CastHub.incoming) {
                val c = CastHub.incoming ?: return@LaunchedEffect
                CastHub.consumed()
                fun asVideo() { if (c.url.isNotEmpty()) CastHub.playCast(c.url, c.title, c.startMs) }
                when (c.type) {
                    "youtube" -> { tube.play(TubeVideo(c.url, c.title, c.artist, null, c.art.ifEmpty { null }, 0, 0, null, false, false)); tab = Tab.YOUTUBE }
                    "plex" -> { if (plex.playByKey(c.ratingKey, c.startMs)) tab = plexTab(plex.playing?.type) else asVideo() }
                    "channel" -> {
                        val ch = vm.allChannels.firstOrNull { it.key == c.channelKey } ?: vm.allChannels.firstOrNull { it.url == c.url }
                        if (ch != null) { vm.play(ch); tab = Tab.LIVE } else asVideo()
                    }
                    "game" -> { games.castPlay(c.rommId); tab = Tab.GAMES }
                    "song" -> MusicPlayer.playAll(ctx, listOf(Song(c.url, c.title, c.artist, null, c.art.ifEmpty { null }, 0)))
                    else -> if (CastHub.castTitle == null) asVideo() else CastHub.castPlayer?.play()   // DLNA already loaded it
                }
            }
            // The small Live TV window on other tabs (turned on from Live TV), paused while a Plex video plays.
            val showMini = vm.miniPlayer && !onLiveTabs && vm.current != null && plex.playing == null && tube.playing == null && !Pip.active
            // Live audio keeps playing on the Guide tab (and in the mini player), but stops elsewhere.
            LaunchedEffect(tab, showMini, Pip.active, vm.listMode) {
                val live = (onLiveTabs && (!vm.listMode || tv)) || showMini || (Pip.active && plex.playing == null)
                vm.playbackAllowed = live
                vm.player.playWhenReady = live
                if (!tab.plex) playFromHome = false
            }
            LaunchedEffect(tab) { if (!tab.plex) playFromHome = false }
            // What picture-in-picture would show: the Plex video, or Live TV.
            androidx.compose.runtime.SideEffect {
                Pip.canEnter = {
                    (plex.playing != null && tab.plex) || (tube.playing != null && tab == Tab.YOUTUBE) ||
                        (vm.current != null && (onLiveTabs || showMini)) ||
                        FullVideo.count > 0   // My Channels, sport mixes, recordings: every full-screen video can float too
                }
            }
            if (Pip.active) {
                Box(Modifier.fillMaxSize()) {
                    when {
                        plex.playing != null && tab.plex -> LibraryScreen(plex)
                        tube.playing != null && tab == Tab.YOUTUBE -> YouTubeScreen(tube)
                        else -> PlainLiveVideo(vm, Modifier.fillMaxSize())
                    }
                }
                return@Surface
            }
            LaunchedEffect(plex.playing) {
                if (plex.playing == null && playFromHome) {
                    playFromHome = false
                    tab = Tab.HOME
                }
            }

            // TV Shows and the Live TV list start channels and catch-up through these.
            LiveNav.watch = { ch -> vm.play(ch); phonePlayer = true; tab = Tab.LIVE }
            LiveNav.catchup = { ch, p -> if (vm.playCatchup(ch, p)) { phonePlayer = true; tab = Tab.LIVE } }
            // Setup covers everything: nothing behind it can take the remote's focus.
            val setupShown = !Profiles.kids && (SetupUi.wizard || SetupUi.page)
            val body: @Composable (Modifier) -> Unit = { m ->
                Box(m) {
                    if (!setupShown) when (tab) {
                        Tab.HOME -> if (Profiles.kids) KidsHome(vm, plex, tube,
                            onWatchChannel = { ch -> vm.play(ch); phonePlayer = true; tab = Tab.LIVE },
                            onOpenPlex = { item -> plex.open(item); tab = plexTab(item.type) },
                            onOpenTube = { v -> tube.openVideo(v); tab = Tab.YOUTUBE },
                            onGoTab = { name -> Tab.values().firstOrNull { it.name == name }?.let { if (it == Tab.LIVE) phonePlayer = false; tab = it } },
                            onSwitchProfile = { kidSwitch = true },
                        ) else HomeScreen(
                            live = vm,
                            plex = plex,
                            games = games,
                            onWatchChannel = { ch -> vm.play(ch); phonePlayer = true; tab = Tab.LIVE },
                            onPlayPlex = { item -> plex.resume(item); playFromHome = true; tab = plexTab(item.type) },
                            onOpenPlex = { item -> plex.open(item); tab = plexTab(item.type) },
                            onOpenGame = { g -> games.showGame(g); tab = Tab.GAMES },
                            onGoTab = { name -> Tab.values().firstOrNull { it.name == name }?.let { if (it == Tab.LIVE) phonePlayer = false; tab = it } },
                            onSearchLive = { q -> vm.searchRequest = q; phonePlayer = false; tab = Tab.LIVE },
                            onCatchup = { ch, p ->
                                if (vm.playCatchup(ch, p)) { phonePlayer = true; tab = Tab.LIVE }
                                else android.widget.Toast.makeText(ctx, Ui.tr("\"${p.title}\" isn't in the archive."), android.widget.Toast.LENGTH_SHORT).show()
                            },
                        )
                        Tab.LIVE -> if (tv) LiveTvScreen(vm) else if (phonePlayer) {
                            androidx.activity.compose.BackHandler { phonePlayer = false }
                            PhoneLivePlayer(vm) { phonePlayer = false }   // iMPlayer-style player and schedule
                        } else MobileLiveScreen(vm) { phonePlayer = true }
                        Tab.SPORTS -> SportsScreen(sports, vm,
                            onWatch = { ch -> vm.play(ch); phonePlayer = true; tab = Tab.LIVE },
                            onSearch = { q -> vm.searchRequest = q; phonePlayer = false; tab = Tab.LIVE },
                            onCatchup = { ch, p ->
                                if (vm.playCatchup(ch, p)) { phonePlayer = true; tab = Tab.LIVE }
                                else android.widget.Toast.makeText(ctx, Ui.tr("\"${p.title}\" isn't in the archive."), android.widget.Toast.LENGTH_SHORT).show()
                            },
                            plex = plex, onOpenPlex = { item -> plex.open(item); tab = if (Profiles.kids) Tab.LIBRARY else if (plex.libraries.any { it.id == item.sectionId && plex.isSportsLibrary(it) }) Tab.LIBRARY else plexTab(item.type) },
                            onHighlights = { v -> tube.openVideo(v); tab = Tab.YOUTUBE },
                            onOpenPlexLibrary = { lib -> tab = Tab.LIBRARY; plex.openLibrary(lib) })
                        Tab.GUIDE -> GuideScreen(vm, onCatchup = { ch, p ->
                            // Catch-up: your Plex copy first when the library has it (no ads, no provider connection used),
                            // then the provider's archive, then a wider Plex search.
                            appScope.launch {
                                val source = Opt.str(Opt.CATCHUP, "auto")
                                when {
                                    source == "auto" && PlexGuide.has(p) && plex.playProgramme(p) -> tab = plexTab(plex.playing?.type)
                                    vm.playCatchup(ch, p) -> { phonePlayer = true; tab = Tab.LIVE }
                                    (source == "auto" || source == "plex") && plex.playProgramme(p) -> tab = plexTab(plex.playing?.type)
                                    else -> android.widget.Toast.makeText(ctx, Ui.tr("\"${p.title}\" isn't in the archive or your Plex library."), android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                        }) { ch ->   // Guide: watch the channel. The one already playing goes full screen as it is (same connection, same place).
                            if (vm.current?.key != ch.key || vm.catchupOf != null || vm.playError != null) vm.play(ch)
                            phonePlayer = true; tab = Tab.LIVE
                        }
                        Tab.LIBRARY, Tab.MOVIES, Tab.SHOWS -> LibraryScreen(plex)
                        Tab.YOUTUBE -> YouTubeScreen(tube)
                        Tab.MUSIC -> MusicScreen(music)
                        Tab.GAMES -> GamesScreen(games)
                        Tab.RECORDINGS -> RecordingsScreen()
                        Tab.FILES -> FileManagerScreen()
                        Tab.WEB -> BrowserScreen()
                        Tab.SETTINGS -> if (Profiles.kids) KidsSettingsLock() else SettingsScreen(vm)
                    }
                    // Music keeps playing on every tab: a small bar to see and control it.
                    if (MusicPlayer.current != null && tab != Tab.MUSIC && !videoActive) {
                        MiniMusicBar(
                            Modifier.align(Alignment.BottomStart).padding(12.dp).fillMaxWidth(if (tv) 0.45f else 1f),
                            onOpen = { music.page = MusicPage.NOW_PLAYING; tab = Tab.MUSIC },
                        )
                    }
                    if (showMini) {
                        MiniPlayer(vm, Modifier.align(Alignment.BottomEnd).padding(16.dp), onOpen = { tab = Tab.LIVE })
                    }
                }
            }

            // Back: on a TV it opens the side menu (on the section you're in), then goes to the previous section, Home,
            // then out of the app. On a phone it goes Home first. Screens with their own Back (players, pages, dialogs) come first.
            val menuFocus = remember { androidx.compose.ui.focus.FocusRequester() }
            var menuFocused by remember { mutableStateOf(false) }
            // TV: the side menu stays hidden until Back, or Left at the left edge of the screen.
            var menuOpen by remember { mutableStateOf(false) }
            // Sections you came through, so Back retraces your steps (Library -> Live TV -> Home) instead of jumping Home.
            val history = remember { mutableStateListOf<Tab>() }
            var shownTab by remember { mutableStateOf(tab) }
            var goingBack by remember { mutableStateOf(false) }
            LaunchedEffect(tab) {
                if (tab != shownTab) {
                    if (!goingBack) { history.remove(tab); history.add(shownTab); while (history.size > 12) history.removeAt(0) }
                    goingBack = false; shownTab = tab
                }
            }
            var lastBack by remember { mutableStateOf(0L) }
            androidx.activity.compose.BackHandler(enabled = !(tv && tvFullVideo)) {
                when {
                    tv && !menuFocused -> { if (Profiles.kids) menuOpen = true; runCatching { menuFocus.requestFocus() } }
                    history.isNotEmpty() -> { goingBack = true; tab = history.removeAt(history.lastIndex) }
                    tab != Tab.HOME -> tab = Tab.HOME
                    System.currentTimeMillis() - lastBack < 2500 -> (ctx as? android.app.Activity)?.moveTaskToBack(true)
                    else -> {
                        lastBack = System.currentTimeMillis()
                        android.widget.Toast.makeText(ctx, Ui.tr("Press Back again to leave TV Hub"), android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
            if (tv) {
                // TV: side menu, driven by the remote's arrow keys. Sections first; extras after them; Settings last.
                // Calm, springy scrolling everywhere: the focused item glides into view with some room around it.
                androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides TvScroll) {
                val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
                var bodyFocused by remember { mutableStateOf(false) }
                var menuHadFocus by remember { mutableStateOf(false) }
                var picked by remember { mutableStateOf(0) }
                // The menu appears with the remote's focus on the section you're in.
                LaunchedEffect(menuOpen) {
                    menuHadFocus = false
                    if (!menuOpen) menuFocused = false
                    if (menuOpen) { kotlinx.coroutines.delay(30); runCatching { menuFocus.requestFocus() } }
                }
                // Picked a section: the menu goes away and the remote lands on the new screen's first item.
                LaunchedEffect(picked) {
                    if (picked == 0) return@LaunchedEffect
                    kotlinx.coroutines.delay(250)
                    // A screen that already put the remote somewhere (Live TV: on the channel playing) keeps it there.
                    if (!bodyFocused) runCatching { focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down) }
                }
                LaunchedEffect(tvFullVideo) { if (tvFullVideo) menuOpen = false }
                // Live TV asked to leave full screen (Back): open the side menu with the remote's focus on it.
                LaunchedEffect(TvMenuRequest.ask) {
                    if (TvMenuRequest.ask == 0) return@LaunchedEffect
                    if (Profiles.kids) menuOpen = true
                    kotlinx.coroutines.delay(120)
                    menuFocus.requestSoon()   // a slow box may still be drawing the menu
                }
                Box(Modifier.fillMaxSize()) {
                    val tabs = Tab.values().filter { !hidden(it) }.mapIndexed { i, t ->
                        SideItem(t.label, t.icon, if (Profiles.kids) KidColors[i % KidColors.size] else tabColor(t.name), tab == t) { tab = t; if (t == Tab.LIVE) TvMenuRequest.openList = true } }
                    val extras = if (Profiles.kids) emptyList() else listOf(
                        SideItem("Apps", HubIcons.Search, androidx.compose.ui.graphics.Color(0xFF90CAF9), AppsUi.open != null) { AppsUi.open = "all" },
                        SideItem(Friends.friends.count { it.online }.let { if (it > 0) "Friends · $it" else "Friends" }, HubIcons.LiveTv, androidx.compose.ui.graphics.Color(0xFF80CBC4), Friends.panel) { Friends.panel = true },
                        SideItem(if (AppShare.active) "Sharing · ${OnlineRooms.guests.size}" else "Share", HubIcons.LiveTv, androidx.compose.ui.graphics.Color(0xFFFFB74D), ScreenShare.panel) { ScreenShare.panel = true },
                        SideItem(if (Party.active) "Party ${Party.members.size}/${Party.MAX}" else "Party", HubIcons.LiveTv, androidx.compose.ui.graphics.Color(0xFFFF80AB), Party.panel) { Party.panel = true },
                        SideItem(LangQuick.current().substringAfter(' '), HubIcons.Search, androidx.compose.ui.graphics.Color(0xFFA5D6A7), LangQuick.open) { LangQuick.open = true },
                        // Story Time lives on the kids' Home; grown-ups reading with a child find it here.
                        SideItem("Story Time", HubIcons.Library, androidx.compose.ui.graphics.Color(0xFFFFD54F), KidsAi.open == "story") { KidsAi.open = "story" }) +
                        // Movies & Series from your Xtream Codes login (M3U links have none to ask for).
                        (if (XtreamVod.available) listOf(SideItem("Movies & Series", HubIcons.Library, androidx.compose.ui.graphics.Color(0xFFCE93D8), XtreamVod.open) { XtreamVod.open = true }) else emptyList())
                    if (!Profiles.kids) {
                        // Everyone but kids: a bar across the top (like the big streaming apps) instead of a side menu.
                        // Home draws its big picture under the bar; every other screen starts below it.
                        val underBar = tab == Tab.HOME && Spotlight.on
                        // Every screen: the bar slides away while the remote is on the screen itself, and comes back when you go
                        // up to it (Up from the top, or Back).
                        val barGone = (bodyFocused || (TopBarAuto.hide && tab.plex)) && !menuFocused
                        val barShiftState = androidx.compose.animation.core.animateFloatAsState(if (barGone) 1f else 0f,
                            androidx.compose.animation.core.tween(260), label = "bar")
                        val barShift by barShiftState
                        val padTop = !(tvFullVideo || underBar)
                        // The slide is read while laying out, not while composing: the screens below don't redraw on every frame of it.
                        body(Modifier.fillMaxSize().onFocusChanged { bodyFocused = it.hasFocus }
                            .layout { m, c ->
                                val top = if (padTop) (TopBarHeight.toPx() * (1f - barShiftState.value)).toInt() else 0
                                val pl = m.measure(c.copy(minHeight = (c.minHeight - top).coerceAtLeast(0),
                                    maxHeight = if (c.hasBoundedHeight) (c.maxHeight - top).coerceAtLeast(0) else c.maxHeight))
                                layout(pl.width, pl.height + top) { pl.place(0, top) }
                            }
                            .padding(start = if (tvFullVideo) 0.dp else 24.dp))
                        if (!tvFullVideo && !setupShown) {
                            val main = listOf(Tab.HOME, Tab.SHOWS, Tab.MOVIES, Tab.LIVE, Tab.GUIDE, Tab.SPORTS, Tab.YOUTUBE, Tab.GAMES, Tab.MUSIC)
                            // Movies and TV Shows replace the combined Library in the bar.
                            val allowed = Tab.values().filter { !hidden(it) && it != Tab.LIBRARY }
                            val white = androidx.compose.ui.graphics.Color.White
                            fun itemOf(t: Tab) = SideItem(t.label, t.icon, white, tab == t) {
                                // Picking Movies or TV Shows again (or from the other one) starts at its front page.
                                if (t.plex && plex.playing == null) plex.goHome(); plex.showMyStuff = false
                                tab = t; if (t == Tab.LIVE) { phonePlayer = false; TvMenuRequest.openList = true }; picked++ }
                            val more = listOf(SideItem("Ask", HubIcons.Search, white, Assistant.open) { Assistant.open = true }) +
                                allowed.filter { it !in main && it != Tab.SETTINGS }.map(::itemOf) + extras +
                                SideItem("Home rows", HubIcons.Home, white, false) { tab = Tab.HOME; Buttons.homeRowsRequested = true } +
                                allowed.filter { it == Tab.SETTINGS }.map(::itemOf)
                            TvTopBar(main.filter { it in allowed }.map(::itemOf), more,
                                onSearch = { tab = Tab.HOME; Buttons.searchRequested = true },
                                focus = menuFocus, overArt = underBar, onFocused = { menuFocused = it },
                                modifier = Modifier.graphicsLayer { translationY = -size.height * barShift; alpha = 1f - barShift },
                                onMyStuff = if (Profiles.kids || !(plex.hasAccount || SetupUi.showAll)) null else ({
                                    if (!tab.plex) { val t = main.firstOrNull { it.plex && it in allowed }; if (t != null) tab = t }
                                    plex.goHome(); plex.showMyStuff = true
                                }))
                        }
                    } else {
                    // The screen gets the whole width (a little room on the left for TVs that crop the edges).
                    Box(Modifier.fillMaxSize().onFocusChanged { bodyFocused = it.hasFocus }) {
                        body(Modifier.fillMaxSize().padding(start = if (tvFullVideo) 0.dp else 24.dp))
                        // Left at the left edge lands on this invisible strip, which opens the menu. It only takes focus
                        // from the screen itself (never as the first thing focused when the app opens).
                        if (!tvFullVideo) Box(Modifier.align(Alignment.CenterStart).width(1.dp).fillMaxHeight()
                            .focusProperties { canFocus = bodyFocused && !menuOpen }
                            .onFocusChanged { if (it.isFocused) menuOpen = true }
                            .focusable())
                    }
                    if (menuOpen && !tvFullVideo) {
                        // Darken the screen behind the menu so it reads clearly.
                        Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.horizontalGradient(
                            0f to androidx.compose.ui.graphics.Color(0xF2000000), 0.3f to androidx.compose.ui.graphics.Color(0xB3000000),
                            0.6f to androidx.compose.ui.graphics.Color.Transparent)))
                        val items = (if (Profiles.kids) emptyList() else listOf(SideItem("Ask", HubIcons.Search, androidx.compose.ui.graphics.Color(0xFFB388FF), Assistant.open) { Assistant.open = true })) +
                            tabs.filter { it.label != Tab.SETTINGS.label } + extras + tabs.filter { it.label == Tab.SETTINGS.label }
                        TvSideMenu(items.map { item -> item.copy(onClick = { item.onClick(); menuOpen = false; picked++ }) }, menuFocus) { f ->
                            menuFocused = f
                            // Right (or anything else) moved the remote out of the menu: hide it.
                            if (f) menuHadFocus = true else if (menuHadFocus) menuOpen = false
                        }
                    }
                    }
                }
                }
            } else {
                // Phone/tablet: a floating bar (Home, Live TV, Library, Sports, More).
                val fullScreenVideo = (tab == Tab.LIVE && phonePlayer) || (plex.playing != null && tab.plex) ||
                    (tube.playing != null && tab == Tab.YOUTUBE)
                Box(Modifier.fillMaxSize()) {
                    body(Modifier.fillMaxSize().padding(bottom = if (fullScreenVideo) 0.dp else 84.dp))
                    if (!fullScreenVideo && !setupShown) {
                        val main = listOf(Tab.HOME, Tab.SHOWS, Tab.MOVIES, Tab.LIVE).filter { !Opt.bool(Opt.navHidden(it.name), false) && !hidden(it) }
                        FloatingNavBar(
                            main.map { t -> NavItem(t.label, t.icon, tab == t) { if (t.plex && plex.playing == null) plex.goHome(); plex.showMyStuff = false; tab = t; if (t == Tab.LIVE) phonePlayer = false } } +
                                NavItem("More", Icons.Default.Menu, tab !in main) { more = true },
                            Modifier.align(Alignment.BottomCenter),
                        )
                        // Ask, friends, party and TV remote live in More (no floating buttons over the page).
                    }
                    if (tvControl) {
                        androidx.activity.compose.BackHandler { tvControl = false }
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize()) {
                                androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    androidx.compose.material3.TextButton(onClick = { tvControl = false }) { Text("✕") }
                                    Text("Control a TV", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                                }
                                // What's playing on this phone, ready to send.
                                val song = MusicPlayer.current
                                val req: CastRequest? = when {
                                    tube.playing != null -> tube.playing?.let { v -> CastRequest("youtube", url = v.url, title = v.title, art = v.thumb.orEmpty(), artist = v.channel, startMs = tube.resumeAt(v.url)) }
                                    plex.playing != null -> plex.playing?.let { p -> CastRequest("plex", url = plex.streamUrl(p).orEmpty(), title = p.displayTitle, ratingKey = p.ratingKey.orEmpty(), startMs = p.viewOffset) }
                                    song != null && MusicPlayer.playing -> CastRequest("song", url = song.url, title = song.title, artist = song.artist, art = song.art.orEmpty())
                                    vm.current != null -> vm.current?.let { c -> CastRequest("channel", url = c.url, title = c.name, channelKey = c.key) }
                                    else -> null
                                }
                                if (req != null) androidx.compose.foundation.layout.Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Now on this phone: ${req.title}", modifier = Modifier.weight(1f), maxLines = 1)
                                    CastButton({ req }, label = "📺 Send to TV")
                                }
                                Box(Modifier.weight(1f)) { CompanionRemote() }
                            }
                        }
                    }
                    if (more) MoreSheet(
                        (listOf(Tab.HOME, Tab.SHOWS, Tab.MOVIES, Tab.LIVE).filter { Opt.bool(Opt.navHidden(it.name), false) } +
                            listOf(Tab.SPORTS, Tab.GUIDE, Tab.YOUTUBE, Tab.MUSIC, Tab.GAMES, Tab.RECORDINGS, Tab.FILES, Tab.WEB, Tab.SETTINGS)).filter { !hidden(it) }.map { t -> t.label to { tab = t } } +
                            (if (Profiles.kids) emptyList() else listOf<Pair<String, () -> Unit>>(
                                "Ask" to { Assistant.open = true },
                                (if (Friends.requests.isNotEmpty()) "Friends •" else "Friends") to { Friends.panel = true },
                                "Party" to { Party.panel = true },
                                "Control a TV" to { tvControl = true })),
                        onClose = { more = false },
                    )
                }
            }

            // "Who's watching?" when the app opens (with 2+ profiles).
            if (kidSwitch) ProfilePicker { kidSwitch = false }
            if (Profiles.pickerRequested) androidx.compose.ui.window.Dialog(onDismissRequest = { Profiles.pickerRequested = false },
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) { ProfilePicker { Profiles.pickerRequested = false } }
            if (partyScreen) PartyScreen { partyScreen = false }
            if (Assistant.open && !Profiles.kids) AssistantPanel()
            PartyPanel()
            if (!Profiles.kids) FriendsPanel()
            if (!tvFullVideo && plex.playing == null && tube.playing == null) UpdateDialog()   // never over a video
            LangQuickDialog()
            // Bubble tips: what this screen's features do, the first time it opens (not over a playing video).
            if (!tvFullVideo && plex.playing == null && tube.playing == null && Assistant.open.not()) TipBubble(tab.label)
            ShareScreenPanel()
            KidsAiScreen()
            AppsUi.open?.let { mode -> AllAppsScreen(gamesOnly = mode == "games") { AppsUi.open = null } }
            if (XtreamVod.open && !Profiles.kids) XtreamVodScreen { XtreamVod.open = false }
            InviteDialog()
            Box(Modifier.fillMaxSize()) { PartyBadge() }
            // "Close game · Press OK to watch": the game's feeds in Live TV (best first), or Sports when none match.
            androidx.compose.runtime.LaunchedEffect(Unit) {
                Alerts.jumpToGame = { m ->
                    val feeds = knownChannels(vm, m)
                    if (feeds.isNotEmpty()) { vm.watchGame(m.title, feeds); phonePlayer = true; tab = Tab.LIVE } else tab = Tab.SPORTS
                }
                Alerts.openSports = { tab = Tab.SPORTS }
            }
            // Sports: auto-switch away from a halftime or a blowout, and check big games' feeds before kickoff.
            androidx.compose.runtime.LaunchedEffect(Unit) {
                while (true) {
                    kotlinx.coroutines.delay(45_000)
                    if (Profiles.kids) continue
                    if (!AppVisible.foreground && !vm.player.isPlaying) continue   // nothing to switch or check behind other apps
                    val favs = AppPrefs(ctx).sportsFavorites.filter { it.isNotBlank() }
                    runCatching { SportsCenter.autopilot(vm, favs) }
                    runCatching { SportsCenter.pregameCheck(vm, favs) }
                }
            }
            AlertsOverlay()
            KidsGuard.Run(vm)
            if (KidsGuard.onBreak && Profiles.kids) KidsBreakDialog(vm) { KidsGuard.onBreak = false }
            BedtimeGate()
            WatchedElsewherePrompt(plex)
            // Long press on a poster (or hold OK / press Menu on a remote): the title menu, from anywhere.
            TitleMenuHost(plex) { item -> plex.open(item); tab = plexTab(item.type) }
            LiveMenuHost(vm)
            var picking by remember { mutableStateOf(Profiles.askAtStart && !Profiles.chosen) }
            if (picking) ProfilePicker { picking = false; Profiles.chosen = true }

            // First launch: a short walk-through, then ask to allow notifications (reminders, recordings).
            var tips by remember { mutableStateOf(!Opt.bool("onboarded", false)) }
            val notifyAsk = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
            if (tips) Onboarding(tv) {
                tips = false
                Opt.set("onboarded", true)
                if (android.os.Build.VERSION.SDK_INT >= 33) runCatching { notifyAsk.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
                // Straight into the setup wizard after the tips.
                if (!Profiles.kids) SetupUi.open()
            }
            // Every later start with neither Live TV nor Plex added: the Setup page first. Never for kids.
            LaunchedEffect(Unit) {
                if (!tips && !Profiles.kids && !SetupUi.hasLive && !plex.hasAccount) SetupUi.page = true
            }
            if (!picking && !tips && setupShown) { if (SetupUi.wizard) SetupWizard(vm, plex) else SetupPage(plex) }

            // A video cast here (DLNA apps, or a link from a phone) plays over everything; Back stops it.
            if (CastHub.castTitle != null) CastPlayerScreen()

            // If the app crashed last time, show the error so it can be reported.
            crash?.let { text ->
                AlertDialog(
                    onDismissRequest = {
                        CrashLog.clear(ctx)
                        crash = null
                    },
                    title = { Text("The app crashed last time") },
                    text = {
                        SelectionContainer {
                            Text(
                                text,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { clipboard.setText(AnnotatedString(text)) }) { Text("Copy") }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            CrashLog.clear(ctx)
                            crash = null
                        }) { Text("Close") }
                    },
                )
            }
        }
    }
}

/** Live TV's picture, nothing else (picture-in-picture and the mini player). */
@Composable
fun PlainLiveVideo(vm: LiveViewModel, modifier: Modifier) {
    androidx.compose.ui.viewinterop.AndroidView(
        modifier = modifier.background(androidx.compose.ui.graphics.Color.Black),
        factory = { c -> androidx.media3.ui.PlayerView(c).apply { player = vm.player; useController = false }.applyOptions() },
        update = { it.player = vm.player },
        onRelease = { it.player = null },   // let go of the shared player when this picture goes away
    )
}

/** The small Live TV window shown on other tabs. Select it to go back to Live TV. */
@Composable
private fun MiniPlayer(vm: LiveViewModel, modifier: Modifier, onOpen: () -> Unit) {
    val tv = rememberIsTv()
    val w = if (tv) 320.dp else 220.dp
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)
    Column(modifier.width(w)) {
        Box(Modifier.width(w).height(w * 9 / 16).focusRing(shape).clip(shape).clickable(onClick = onOpen)) {
            PlainLiveVideo(vm, Modifier.fillMaxSize())
        }
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, shape).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(vm.current?.name.orEmpty(), maxLines = 1, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.toggleMiniPlayer() }, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") }
        }
    }
}

@Composable
private fun CastPlayerScreen() {
    val p = CastHub.castPlayer ?: return
    androidx.activity.compose.BackHandler { CastHub.stopCast() }
    LaunchedEffect(Unit) { MusicPlayer.pause() }
    Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black)) {
        androidx.compose.ui.viewinterop.AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { c -> androidx.media3.ui.PlayerView(c).apply { player = p; useController = true } },
        )
        Text("Cast: ${CastHub.castTitle}", style = MaterialTheme.typography.labelMedium,
            color = androidx.compose.ui.graphics.Color.White, modifier = Modifier.align(Alignment.TopStart).padding(12.dp))
    }
}

/**
 * Back from a streaming app (opened with "Watch on …" for a movie): "Did you finish it?" with one button to mark it
 * watched on Trakt, so Up Next and recommendations know. Only asked after 45 minutes or more away, and only once.
 */
@Composable
private fun WatchedElsewherePrompt(plex: PlexViewModel) {
    var ask by remember { mutableStateOf<StreamingApps.Away?>(null) }
    val lifecycle = androidx.compose.ui.platform.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val o = androidx.lifecycle.LifecycleEventObserver { _, ev ->
            if (ev != androidx.lifecycle.Lifecycle.Event.ON_RESUME) return@LifecycleEventObserver
            val a = StreamingApps.away ?: return@LifecycleEventObserver
            val gone = System.currentTimeMillis() - a.at
            if (gone > 12 * 3_600_000L) StreamingApps.away = null
            else if (gone >= 45 * 60_000L) { StreamingApps.away = null; ask = a }
        }
        lifecycle.addObserver(o)
        onDispose { lifecycle.removeObserver(o) }
    }
    ask?.let { a ->
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text(Ui.tr("Did you finish {0}?").replace("{0}", a.title)) },
            text = { Text(Ui.tr("You watched it on {0}. Mark it watched on Trakt so your recommendations know.").replace("{0}", a.app)) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    ask = null
                    plex.traktDo(a.id, "Marked as watched on Trakt.") { k, t, i -> TraktApi.markWatched(k, t, i) }
                }, modifier = Modifier.focusRing(ButtonShape)) { Text(Ui.tr("Mark watched")) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { ask = null }, modifier = Modifier.focusRing(ButtonShape)) { Text(Ui.tr("Not yet")) }
            },
        )
    }
}
