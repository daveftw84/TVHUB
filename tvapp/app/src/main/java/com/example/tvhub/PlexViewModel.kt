package com.example.tvhub

import android.app.Application
import android.content.Context
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.joinAll
import org.json.JSONObject
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

sealed interface PlexState {
    object SignedOut : PlexState
    data class WaitingForCode(val code: String) : PlexState
    object Loading : PlexState
    data class Failed(val message: String) : PlexState
    object Ready : PlexState
}

sealed interface PlexScreen {
    object Home : PlexScreen
    object Libraries : PlexScreen
    data class Library(val lib: PlexLibrary) : PlexScreen
    data class Grid(val title: String, val path: String) : PlexScreen
    data class Detail(val item: PlexItem) : PlexScreen
    object Search : PlexScreen
    object Trakt : PlexScreen
}

enum class TraktTab(val label: String, val needsSignIn: Boolean = true) {
    NEW_EPISODES("New Episodes"), UPCOMING("Upcoming"), COMING_SOON("Coming Soon", false), NEW_SHOWS("New Shows", false),
    WATCHLIST("Watchlist"), RECOMMENDED("For You"), COLLECTION("Collection"), FAVORITES("Favorites"), RATED("Top Rated"),
    GENRES("Genres", false), LISTS("My Lists"), TRENDING_LISTS("Trending Lists", false), POPULAR_LISTS("Popular Lists", false),
    SEARCH("Search", false), HISTORY("History"), MDBLIST("MDBList", false),
}

enum class LibTab(val label: String) {
    RECOMMENDED("Home"),
    TRAKT("Trakt"),
    BROWSE("Browse"),
    COLLECTIONS("Collections"),
    CATEGORIES("Categories"),
}

enum class GridSort(val label: String, val param: String) {
    TITLE("A–Z", "titleSort"),
    ADDED("Recently added", "addedAt:desc"),
    RELEASED("Release date", "originallyAvailableAt:desc"),
    RATING("Rating", "audienceRating:desc"),
}

data class HomeRow(val title: String, val items: List<PlexItem>, val seeAll: String? = null)

/** A row of cards on the app's Home tab. [source] is shown beside the title (e.g. "Trakt"). */
/** [keepWatched]: a row of your own history (collection, favorites, ratings), which "Hide watched" leaves alone. */
data class HubRow2(val title: String, val cards: List<HubTitle>, val source: String? = null, val keepWatched: Boolean = false)

/** A titled group of rows on Home: Movies, TV Shows, 4K, Español. */
data class HubSection(val title: String, val rows: List<HubRow2>)

/** One card on the app's Home tab: a title, with its Plex item when it's in your library. */
data class HubTitle(
    val title: String,
    val subtitle: String,
    val poster: String?,
    val item: PlexItem?,
    val progress: Float = 0f,
    val overview: String? = null,
    val resume: Boolean = false,   // Continue Watching: plays instead of opening the page
    val playbackId: Long = 0,      // Trakt paused-item id (Continue Watching), for removing it
    val traktId: TraktId? = null,  // the Trakt title, for Trakt actions
    val facts: Facts = Facts(),    // rating, running time, genres (Trakt titles; library items have their own)
)

class PlexViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("tvhub", Context.MODE_PRIVATE)

    init {
        TraktAccount.load(app)   // so Home and the Trakt chip know whether you're signed in
    }
    val clientId: String = prefs.getString("client_id", null)
        ?: UUID.randomUUID().toString().also { prefs.edit().putString("client_id", it).apply() }

    var state by mutableStateOf<PlexState>(PlexState.SignedOut)
        private set
    /** A Plex account has been added (signed in once and not signed out), even while the server is still connecting. */
    var hasAccount by mutableStateOf(prefs.getString("plex_token", null) != null)
        private set
    var server by mutableStateOf<PlexServer?>(null)
        private set
    var libraries by mutableStateOf<List<PlexLibrary>>(emptyList())
        private set
    /** Which section the browser shows: "movie" (the Movies tab), "show" (TV Shows) or null (everything). */
    var section by mutableStateOf<String?>(null)
    /** True when a title belongs in the current section. Titles with no type (Trakt cards) use their Trakt kind. */
    fun inSection(type: String?, isShow: Boolean? = null): Boolean = when (section) {
        null -> true
        "movie" -> type == "movie" || (type == null && isShow == false)
        else -> type == "show" || type == "season" || type == "episode" || (type == null && isShow == true)
    }
    fun inSection(t: HubTitle) = inSection(t.item?.type, t.traktId?.isShow) &&
        (section == null || t.item?.sectionId == null || libraries.none { it.id == t.item.sectionId && isSportsLibrary(it) })
    /** A library of sports videos (UFC, WWE, games): it belongs in Sports, not Movies or TV Shows. */
    fun isSportsLibrary(lib: PlexLibrary) = sportsLibRx.containsMatchIn(lib.title)
    private val parenOrSymbolRx = Regex("\\(.*?\\)|[^a-z0-9]")
    private val symbolsRx = Regex("[^a-z0-9]+")
    private val marksRx = Regex("\\p{M}+")
    private val sportsLibRx = Regex("""(?i)\b(sports?|ufc|wwe|aew|wrestl\w*|boxing|mma|fights?|nfl|nba|mlb|nhl|f1|formula|racing|nascar|soccer|football|golf)\b""")
    var playing by mutableStateOf<PlexItem?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
        private set

    // --- Home rows ---
    private var plexRows by mutableStateOf<List<HomeRow>>(emptyList())
    /** Trakt lists (only titles you have), shown on Home right under Continue Watching. */
    var traktRows by mutableStateOf<List<HomeRow>>(emptyList())
        private set
    val homeRows: List<HomeRow>
        get() {
            val rows = plexRows
            val cw = rows.takeWhile { it.title == "Continue Watching" }
            return cw + traktRows + rows.drop(cw.size)
        }
    var homeLoading by mutableStateOf(false)
        private set
    private var homeJob: Job? = null

    // --- Navigation: an empty stack means Home ---
    private val stack = mutableStateListOf<PlexScreen>()
    val screen: PlexScreen get() = stack.lastOrNull() ?: PlexScreen.Home
    val canGoBack: Boolean get() = playing != null || stack.isNotEmpty()

    // --- Library page (tabs) ---
    var libTab by mutableStateOf(LibTab.RECOMMENDED)
        private set
    var libHubs by mutableStateOf<List<HomeRow>>(emptyList())
        private set
    var libCollections by mutableStateOf<List<PlexItem>>(emptyList())
        private set
    var libGenres by mutableStateOf<List<PlexGenre>>(emptyList())
        private set
    var libLoading by mutableStateOf(false)
        private set
    private var libGen = 0

    // --- Paged grid (Browse tab, collections, categories, "see all") ---
    val gridItems = mutableStateListOf<PlexItem>()
    var gridLoading by mutableStateOf(false)
        private set
    var gridSort by mutableStateOf(GridSort.TITLE)
        private set
    var gridState by mutableStateOf(LazyGridState())
        private set
    var gridTotalItems by mutableStateOf(0)
        private set
    var gridUnwatched by mutableStateOf(false)
        private set
    var letters by mutableStateOf<List<PlexLetter>>(emptyList())
        private set
    private var lettersLib: String? = null
    private var gridBase: String? = null
    private var gridSortable = false
    private var gridPath: String? = null
    private var gridOffset = 0
    private var gridTotal = 0
    private var gridGen = 0

    // --- Search ---
    var searchQuery by mutableStateOf("")
        private set
    var searchResults by mutableStateOf<List<PlexItem>>(emptyList())
        private set
    var searching by mutableStateOf(false)
        private set
    /** Set when some libraries did not answer in time, so "nothing found" is not mistaken for "no match". */
    var searchProblem by mutableStateOf<String?>(null)
        private set
    private var searchJob: Job? = null
    /** "movie" or "show" when searching from the Movies or TV Shows page; null searches everything. */
    var searchKind by mutableStateOf<String?>(null)
    private fun kindOk(i: PlexItem) = when (searchKind) {
        "movie" -> i.type == "movie"
        "show" -> i.type == "show" || i.type == "episode" || i.type == "season"
        else -> true
    }

    // --- On-device copy of all titles, so search is instant ---
    private val index = PlexIndex(app)
    /** Plex's live notifications: keep the saved list and Home current while TV Hub is open. */
    private val live = PlexLive(viewModelScope) { e -> viewModelScope.launch { onLive(e) } }
    private var indexJob: Job? = null
    /** Progress line for the search page, e.g. "Saving Movies for fast search… 12,000 / 74,545". */
    var indexStatus by mutableStateOf<String?>(null)
        private set
    /** True once every library has been saved on the device. */
    var indexReady by mutableStateOf(false)
        private set

    // --- Detail page ---
    var seasons by mutableStateOf<List<PlexItem>>(emptyList())
        private set
    var episodes by mutableStateOf<List<PlexItem>>(emptyList())
        private set
    var selectedSeason by mutableStateOf<PlexItem?>(null)
        private set
    var detailLoading by mutableStateOf(false)
        private set
    private var detailGen = 0

    /** Runs blocking network code off the main thread and turns any failure (even out-of-memory) into a Result. */
    private suspend fun <T> io(block: () -> T): Result<T> = withContext(Dispatchers.IO) {
        try {
            Result.success(block())
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    // ------------------------------------------------------------ Sign-in

    private var signInJob: kotlinx.coroutines.Job? = null
    private var connectJob: kotlinx.coroutines.Job? = null

    fun signIn() {
        // One sign-in at a time: an older code's loop used to run on and later say "The code expired" over a good sign-in.
        signInJob?.cancel()
        signInJob = viewModelScope.launch {
            val pinResult = io { PlexApi.createPin(clientId) }
            val pin = pinResult.getOrNull()
            if (pin == null) {
                state = PlexState.Failed(pinResult.exceptionOrNull()?.message ?: "Sign-in failed")
                return@launch
            }
            state = PlexState.WaitingForCode(pin.code)
            repeat(150) {                       // ~5 minutes
                delay(2_000)
                val token = io { PlexApi.checkPin(pin, clientId) }.getOrNull()
                if (token != null) {
                    prefs.edit().putString("plex_token", token).apply()
                    hasAccount = true
                    connect(token)
                    return@launch
                }
            }
            state = PlexState.Failed("The code expired. Try again.")
        }
    }

    private fun connect(token: String) {
        connectJob?.cancel()   // a newer connect (server or profile switch) wins; the older one can't overwrite it
        connectJob = viewModelScope.launch {
            state = PlexState.Loading
            val serverResult = io { PlexApi.findServer(token, clientId, prefs.getString("plex_server_id", null)) }
            val s = serverResult.getOrNull()
            if (s == null) {
                val msg = serverResult.exceptionOrNull()?.message.orEmpty()
                // Plex no longer accepts the saved sign-in (signed out elsewhere, password changed, old install):
                // forget it and show a new code straight away instead of a dead end.
                if (msg.contains("HTTP 401")) {
                    prefs.edit().remove("plex_token").apply()
                    hasAccount = false
                    state = PlexState.SignedOut
                    signIn()
                    return@launch
                }
                state = PlexState.Failed(msg.ifEmpty { "Could not reach Plex" })
                return@launch
            }
            forgetOtherServer(s)
            server = s
            allLibraries = io { PlexApi.libraries(s, clientId) }.getOrNull().orEmpty()
            applyLibraryPrefs()
            state = PlexState.Ready
            refreshHome()
            loadTrending()
            loadPlexWatchlist()
            startIndexing(s, libraries)
            live.start(s, clientId)
        }
    }

    // ------------------------------------------------------------ Keeping up with the server

    /** The saved list belongs to one server and one Plex account (Plex Home users see different libraries). */
    private fun serverKey(s: PlexServer) = s.name + "|" + s.token.hashCode()

    /**
     * Fetches what was added or changed in a library since [since] (and what was watched since, which doesn't
     * change updatedAt) into the saved list. False when the server didn't answer.
     */
    private suspend fun syncChanges(s: PlexServer, lib: String, since: Long): Boolean {
        val t = since / 1000 - 60
        val stamp = System.currentTimeMillis()
        val changed = io { PlexApi.page(s, clientId, "/library/sections/$lib/all?includeGuids=1$LIGHT&updatedAt>>=$t", 0, 5000, kidsFilter = false).items }.getOrNull() ?: return false
        val watched = io { PlexApi.page(s, clientId, "/library/sections/$lib/all?includeGuids=1$LIGHT&lastViewedAt>>=$t", 0, 2000, kidsFilter = false).items }.getOrNull().orEmpty()
        io {
            val all = (changed + watched).filter { it.type == "movie" || it.type == "show" }.distinctBy { it.ratingKey }
            if (all.isNotEmpty()) index.upsert(lib, all, stamp)
            index.setMeta("synced_$lib", stamp.toString())
        }
        return true
    }

    private var liveSync: Job? = null
    private var liveHome: Job? = null
    private val liveLibs = HashSet<String>()

    private fun onLive(e: PlexLive.Event) {
        val s = server ?: return
        when (e) {
            is PlexLive.Event.Removed -> { viewModelScope.launch { io { index.remove(e.ratingKey) } }; homeSoon(5_000) }
            is PlexLive.Event.Playback -> homeSoon(4_000)
            is PlexLive.Event.Changed -> { syncSoon(s, e.section); homeSoon(10_000) }
            is PlexLive.Event.ScanDone -> { syncSoon(s, e.section); homeSoon(5_000) }
        }
    }

    /** Several notifications in a row (a scan adds many titles): one fetch of the changes a few seconds later. */
    private fun syncSoon(s: PlexServer, section: String?) {
        synchronized(liveLibs) { if (section != null) liveLibs += section else liveLibs += libraries.map { it.id } }
        liveSync?.cancel()
        liveSync = viewModelScope.launch {
            delay(8_000)
            val libs = synchronized(liveLibs) { liveLibs.toList().also { liveLibs.clear() } }
            val known = libraries.map { it.id }.toSet()
            for (lib in libs.filter { it in known }) {
                val last = io { index.getMeta("synced_$lib") }.getOrNull()?.toLongOrNull() ?: continue
                syncChanges(s, lib, last)
            }
        }
    }

    /** Continue Watching, Recently Added and the rest, refreshed once things settle. */
    private fun homeSoon(wait: Long) {
        liveHome?.cancel()
        liveHome = viewModelScope.launch { delay(wait); refreshHome() }
    }

    override fun onCleared() {
        live.stop()
        super.onCleared()
    }

    // ------------------------------------------------------------ Choosing the server (Settings > Plex server)

    var serverList by mutableStateOf<List<PlexApi.ServerInfo>>(emptyList())
        private set

    fun loadServers() {
        val token = prefs.getString("plex_account_token", null) ?: prefs.getString("plex_token", null) ?: return
        viewModelScope.launch { io { PlexApi.servers(token, clientId) }.getOrNull()?.let { serverList = it } }
    }

    val chosenServerId: String? get() = prefs.getString("plex_server_id", null)

    /** Uses this server from now on (it's remembered), and reconnects. */
    /** Title numbers (ratingKeys) repeat across servers and Plex users, so what was remembered for another server
     *  (its Trakt IDs, matches, AI rows and their reasons) is dropped: it would mark or show the wrong titles. */
    private fun forgetOtherServer(s: PlexServer) {
        val key = serverKey(s)
        val was = prefs.getString("plex_cache_server", null)
        if (was == key) return
        prefs.edit().putString("plex_cache_server", key).apply {
            if (was != null) remove("ai_rows_v2").remove("ai_rows_v2_at").remove("ai_whys")
        }.apply()
        if (was == null) return
        synchronized(traktIds) { traktIds.clear() }
        synchronized(serverMatches) { serverMatches.clear() }
        synchronized(genreArtCache) { genreArtCache.clear() }
        aiScores.clear(); playbackWhen.clear(); aiWhy = emptyMap()
        endlessStates.clear(); endlessRows = emptyMap()   // their "on your Plex" picks were the old server's
    }

    fun chooseServer(id: String) {
        prefs.edit().putString("plex_server_id", id).apply()
        val token = prefs.getString("plex_token", null) ?: return
        stack.clear()
        connect(token)
    }

    fun retry() {
        val token = prefs.getString("plex_token", null)
        if (token != null) connect(token) else signIn()
    }

    fun signOut() {
        signInJob?.cancel(); connectJob?.cancel()
        live.stop()
        prefs.edit().remove("plex_token").apply()
        hasAccount = false
        homeJob?.cancel()
        searchJob?.cancel()
        indexJob?.cancel()
        indexStatus = null
        indexReady = false
        viewModelScope.launch { io { index.clear() } }
        server = null
        libraries = emptyList()
        allLibraries = emptyList()
        prefs.edit().remove("plex_account_token").remove("plex_profile").apply()
        plexRows = emptyList()
        traktRows = emptyList()
        hubContinue = emptyList()
        synchronized(leavesCache) { leavesCache.clear() }
        stack.clear()
        libGen++
        libHubs = emptyList()
        libCollections = emptyList()
        libGenres = emptyList()
        libLoading = false
        gridGen++
        gridItems.clear()
        gridPath = null
        gridOffset = 0
        gridTotalItems = 0
        letters = emptyList()
        lettersLib = null
        gridLoading = false
        searchQuery = ""
        searchResults = emptyList()
        playing = null
        notice = null
        state = PlexState.SignedOut
    }

    // ------------------------------------------------------------ Home

    fun refreshHome() {
        val s = server ?: return
        val libs = libraries
        homeJob?.cancel()
        homeJob = viewModelScope.launch {
            homeLoading = true
            try {
                val rows = mutableListOf<HomeRow>()
                io { PlexApi.page(s, clientId, "/library/onDeck", 0, 20).items }.getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { rows += HomeRow("Continue Watching", it) }
                for (lib in libs) {
                    val path = "/library/sections/${lib.id}/all?sort=addedAt:desc"
                    io { PlexApi.page(s, clientId, path, 0, 20).items }
                        .getOrNull()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { rows += HomeRow("Recently Added in ${lib.title}", it, seeAll = path) }
                }
                plexRows = rows
            } finally {
                homeLoading = false
            }
        }
    }

    private var traktJob: Job? = null
    private var traktLoadedAt = 0L

    /** Fills the Trakt rows on Home (needs a Trakt Client ID and the saved library list). */
    fun loadTraktRows(force: Boolean = false) {
        val key = traktKey()
        if (key.isEmpty()) {
            traktRows = emptyList()
            return
        }
        if (!force && traktRows.isNotEmpty() && System.currentTimeMillis() - traktLoadedAt < 60 * 60 * 1000) return
        val types = libraries.map { it.type }.toSet()
        traktJob?.cancel()
        traktJob = viewModelScope.launch {
            if ((io { index.count() }.getOrNull() ?: 0) == 0) return@launch
            val specs = buildList {
                if ("movie" in types) add(Triple("movies", "trending", "Trending Today · Movies"))
                if ("show" in types) add(Triple("shows", "trending", "Trending Today · Shows"))
                if ("movie" in types) add(Triple("movies", "popular", "Popular Movies on Trakt"))
                if ("show" in types) add(Triple("shows", "popular", "Popular Shows on Trakt"))
                if ("movie" in types) add(Triple("movies", "watched/weekly", "Most Watched Movies This Week"))
                if ("show" in types) add(Triple("shows", "watched/weekly", "Most Watched Shows This Week"))
            }
            val rows = ArrayList<HomeRow>()
            // Signed in: your recommendations and watchlist come first.
            val ctx = getApplication<Application>()
            if (TraktAccount.signedIn) {
                val mine = io {
                    val token = TraktAccount.token(ctx) ?: return@io emptyList<Pair<String, List<TraktId>>>()
                    listOf(
                        "Recommended for you on Trakt" to
                            (TraktApi.recommendations(key, token, "movies") + TraktApi.recommendations(key, token, "shows")).map { it.id },
                        "On your Trakt watchlist" to
                            (TraktApi.watchlist(key, token, "movies") + TraktApi.watchlist(key, token, "shows")).map { it.id },
                    )
                }.getOrNull().orEmpty()
                for ((label, ids) in mine) {
                    val items = io { index.matchExternal(ids) }.getOrNull().orEmpty().take(20)
                    if (items.isNotEmpty()) rows += HomeRow(label, items)
                }
                if (rows.isNotEmpty()) traktRows = rows.toList()
            }
            for ((kind, list, label) in specs) {
                // Keep reading pages of the Trakt list until 20 of its titles are in your library (or 5 pages).
                val found = ArrayList<PlexItem>()
                for (page in 1..5) {
                    val ids = io { TraktApi.list(key, kind, list, 100, page) }.getOrNull() ?: break
                    found += io { index.matchExternal(ids) }.getOrNull().orEmpty()
                    if (found.distinctBy { it.ratingKey }.size >= 20 || ids.size < 100) break
                }
                val items = found.distinctBy { it.ratingKey }.take(20)
                if (items.isNotEmpty()) {
                    rows += HomeRow(label, items, seeAll = "trakt://$kind/$list")
                    traktRows = rows.toList()
                }
            }
            traktLoadedAt = System.currentTimeMillis()
        }
    }

    // ------------------------------------------------------------ App Home (the hub on the first tab)

    /** Continue Watching: from Trakt when signed in there, otherwise Plex's On Deck. */
    var hubContinue by mutableStateOf<List<HubTitle>>(emptyList())
        private set
    var hubContinueFrom by mutableStateOf("Plex")
        private set
    /** Home's Movies, TV Shows, 4K and Spanish sections (only titles in your library). */
    var hubSections by mutableStateOf<List<HubSection>>(emptyList())
        private set
    /** Trakt TV calendar: episodes of your shows airing this week (shows in your library). */
    var hubCalendar by mutableStateOf<List<HubTitle>>(emptyList())
    /** Titles you follow on Trakt (shows on your calendar, your watchlist, what you're watching), for Live TV matches. */
    var traktFollowed by mutableStateOf<List<String>>(emptyList())
        private set
    /** New episodes of your shows (last 10 days), the exact episode when it's on Plex. */
    var hubNewEpisodes by mutableStateOf<List<HubTitle>>(emptyList())
        private set
    /** Episodes of your shows airing in the next month (on Plex or not). */
    var hubUpcoming by mutableStateOf<List<HubTitle>>(emptyList())
        private set
    /** Trending on Trakt right now (what's on your Plex opens there; the rest can be added or requested). */
    var hubTrendingMovies by mutableStateOf<List<HubTitle>>(emptyList())
        private set
    var hubTrendingShows by mutableStateOf<List<HubTitle>>(emptyList())
        private set
    // --- AI picks (Claude, with your own API key): personal rows from everything you watch ---

    data class AiRow(val title: String, val reason: String, val cards: List<HubTitle>)
    /** Plex number → the AI's one line on why that title fits you ("Same slow-burn dread as Severance"). Kept per profile. */
    var aiWhy by mutableStateOf(loadWhys())
        private set
    private fun loadWhys(): Map<String, String> = runCatching {
        val o = org.json.JSONObject(prefs.getString("ai_whys", "{}") ?: "{}"); o.keys().asSequence().associateWith { o.optString(it) }
    }.getOrDefault(emptyMap())
    private fun addWhys(m: Map<String, String>) {
        if (m.isEmpty()) return
        aiWhy = (aiWhy + m).entries.toList().takeLast(600).associate { it.key to it.value }
        prefs.edit().putString("ai_whys", org.json.JSONObject(aiWhy).toString()).apply()
    }
    var hubAi by mutableStateOf<List<AiRow>>(emptyList())
        private set
    var aiStatus by mutableStateOf<String?>(null)
        private set
    private var aiJob: Job? = null

    /** Builds (or reuses, for 12 hours) Claude's rows. [liveShows]: shows watched on Live TV, most first. */
    // --- "Pick 3 you like" ---

    var showTaste by mutableStateOf(false)
    /** Rows made from the picks: "Top picks for you" (their blended recommendations) and the picks' genres. */
    var tasteRows by mutableStateOf<List<AiRow>>(emptyList())
        private set
    private var tasteJob: Job? = null

    /** Posters to pick from: TMDB's well-known titles (marked when on your Plex), else a mix from your Plex. */
    suspend fun tasteGrid(round: Int = 0, exclude: Set<String> = emptySet()): List<Taste.Seed> {
        val fromTmdb = withContext(Dispatchers.IO) { runCatching { Taste.gridFromTmdb(round, exclude) } }.getOrNull().orEmpty()
        if (fromTmdb.isNotEmpty()) {
            val have = io { index.matchEach(fromTmdb.map { TraktId(it.title, null, it.tmdb, null, it.show) }) }.getOrNull()
            return fromTmdb.mapIndexed { i, sd -> if (have?.getOrNull(i) != null) sd.copy(onPlex = true) else sd }
        }
        val plex = io { (index.sample(true, 18) + index.sample(false, 30)).distinctBy { it.ratingKey } }.getOrNull().orEmpty()
        return plex.mapNotNull { m ->
            val pic = poster(m, 342) ?: return@mapNotNull null
            Taste.Seed(m.tmdb, m.imdb, m.type == "show", m.displayTitle, m.year, emptyList(), pic, onPlex = true)
        }.shuffled()
    }

    fun loadTasteRows(force: Boolean = false) {
        if (Profiles.kids) { tasteRows = emptyList(); return }
        val seeds = Taste.seeds()
        if (seeds.size < 3) { tasteRows = emptyList(); return }
        if (!force && (tasteRows.isNotEmpty() || tasteJob?.isActive == true)) return
        tasteJob?.cancel()
        tasteJob = viewModelScope.launch {
            val ctx = getApplication<Application>()
            val key = traktKey()
            // Each pick's recommendations: TMDB's, else Trakt's related titles.
            // All picks load at once, with what you've already watched on Trakt (left out of these rows).
            val watchedJob = async(Dispatchers.IO) {
                val token = if (TraktAccount.signedIn) runCatching { TraktAccount.token(ctx) }.getOrNull() else null
                if (token == null) emptySet() else {
                    val m = runCatching { TraktApi.watchedMovies(key, token) }.getOrNull().orEmpty().flatMap { i -> listOfNotNull(i.tmdb?.let { "mt$it" }, i.imdb?.let { "mi$it" }) }
                    val t = runCatching { TraktApi.watchedShows(key, token) }.getOrNull().orEmpty().flatMap { (i, _) -> listOfNotNull(i.tmdb?.let { "tvt$it" }, i.imdb?.let { "tvi$it" }) }
                    (m + t).toSet()
                }
            }
            val recs: List<Pair<Taste.Seed, List<TraktApi.Title>>> = seeds.map { sd ->
                async(Dispatchers.IO) {
                    val tm = runCatching { Taste.recommendations(sd).map { it.title } }.getOrNull().orEmpty()
                    sd to tm.ifEmpty { sd.imdb?.let { im -> runCatching { TraktApi.related(key, if (sd.show) "shows" else "movies", im, 30) }.getOrNull() }.orEmpty() }
                }
            }.awaitAll().let { all ->
                val seen = watchedJob.await().also { if (it.isNotEmpty()) withContext(Dispatchers.Main) { traktSeen = it } }
                fun watched(t: TraktApi.Title): Boolean { val p = if (t.id.isShow) "tv" else "m"; return t.id.tmdb?.let { "${p}t$it" in seen } == true || t.id.imdb?.let { "${p}i$it" in seen } == true }
                all.map { (sd, l) -> sd to (if (hideWatchedAi) l.filterNot(::watched) else l) }
            }
            fun idOf(t: TraktApi.Title) = (if (t.id.isShow) "tv" else "m") + (t.id.tmdb ?: t.id.imdb ?: t.id.title.lowercase())
            val seedIds = seeds.map { (if (it.show) "tv" else "m") + (it.tmdb ?: it.imdb ?: it.title.lowercase()) }.toSet()
            // Top picks: titles several picks point to first, then the rest in order; watched ones left out.
            val count = HashMap<String, Int>()
            val firstSeen = LinkedHashMap<String, TraktApi.Title>()
            recs.forEach { (_, l) -> l.forEach { t -> val k = idOf(t); count[k] = (count[k] ?: 0) + 1; firstSeen.putIfAbsent(k, t) } }
            val blended = firstSeen.entries.filter { it.key !in seedIds }.sortedByDescending { count[it.key] ?: 0 }.map { it.value }
            val out = ArrayList<AiRow>()
            fun unwatched(l: List<HubTitle>) = if (!hideWatchedAi) l else l.filter { (it.item?.viewCount ?: 0) == 0 && (it.item?.viewedLeafCount ?: 0) < ((it.item?.leafCount ?: 0).coerceAtLeast(1)) }
            unwatched(cards(blended, max = 40)).takeIf { it.size >= 4 }?.let {
                out += AiRow(Ui.tr("Top picks for you"), Ui.tr("From the titles you picked: {0}", seeds.joinToString(", ") { s -> s.title }), it)
                tasteRows = out.toList()
            }
            // No separate "Because you picked …" row per pick: they took a lot of room and repeated the same titles. The
            // picks still steer everything as taste signals (the blend above, the AI rows' profile, 9/10 ratings on Trakt
            // that CouchMoney learns from).
            io { Taste.genreRow(seeds) }.getOrNull()?.let { (label, list) ->
                unwatched(cards(list, max = 30)).takeIf { it.size >= 4 }?.let {
                    out += AiRow(Ui.tr("Because you like {0}", label), Ui.tr("Recommended from your picks"), it); tasteRows = out.toList()
                }
            }
            tasteRows = out.toList()
        }
    }

    /**
     * Self-updating rows from outside services: CouchMoney's recommendation lists (it writes them into your own Trakt
     * account once connected at couchmoney.tv) and popular MDBList lists (with an MDBList key). Matched to your Plex.
     */
    var listRows by mutableStateOf<List<AiRow>>(emptyList())
        private set
    private var listJob: Job? = null

    fun loadListRows(force: Boolean = false) {
        if (Profiles.kids) { listRows = emptyList(); return }
        if (!force && (listRows.isNotEmpty() || listJob?.isActive == true)) return
        listJob = viewModelScope.launch {
            val ctx = getApplication<Application>()
            val key = traktKey()
            val out = ArrayList<AiRow>()
            ownMdbRows = emptyList()
            val token = if (TraktAccount.signedIn) io { TraktAccount.token(ctx) }.getOrNull() else null
            if (token != null) {
                val cm = io { TraktApi.myLists(key, token) }.getOrNull().orEmpty()
                    .filter { it.count > 0 && Regex("(?i)couch ?money|recommend").containsMatchIn(it.name) }.take(4)
                for (l in cm) {
                    val list = io { TraktApi.listItems(key, token, l.id) }.getOrNull().orEmpty()
                    cards(list, max = 40).filter { (it.item?.viewCount ?: 0) == 0 }.takeIf { it.size >= 4 }?.let {
                        out += AiRow("✦ " + l.name, Ui.tr("CouchMoney · updates as you watch and rate on Trakt"), it); listRows = out.toList()
                    }
                }
            }
            couchMoneyFound = out.isNotEmpty()
            cmCount = out.size
            // Your own MDBList lists (with your own key), then popular public ones.
            if (MdbList.ownKey.isNotEmpty()) {
                for (l in io { MdbList.myLists() }.getOrNull().orEmpty().take(10)) {
                    val list = io { MdbList.items(l.id).map { e -> TraktApi.Title(e.id, e.year, e.overview, e.poster) } }.getOrNull().orEmpty()
                    cards(list, max = 40).takeIf { it.size >= 3 }?.let {
                        out += AiRow(l.name, Ui.tr("Your MDBList list"), it).also { r -> ownMdbRows = (ownMdbRows.filterNot { x -> x.title == r.title } + r) }; listRows = out.toList()
                    }
                }
            }
            listRows = out.toList()
        }
    }
    private var cmCount by mutableStateOf(0)
    /** Your own MDBList lists (with your own key): the only MDBList rows Home shows, besides rows you pinned. */
    var ownMdbRows by mutableStateOf<List<AiRow>>(emptyList())
        private set

    /** Words to find MDBList lists by: your picks' and history's genres first, then general ones. */
    private fun mdbWords(show: Boolean): List<String> {
        val tmdbGenre = mapOf(28 to "action", 12 to "adventure", 16 to "animation", 35 to "comedy", 80 to "crime", 99 to "documentary",
            18 to "drama", 10751 to "family", 14 to "fantasy", 36 to "history", 27 to "horror", 10402 to "music", 9648 to "mystery",
            10749 to "romance", 878 to "sci-fi", 53 to "thriller", 10752 to "war", 37 to "western", 10759 to "action", 10765 to "sci-fi")
        val mine = (Taste.seeds().filter { it.show == show }.flatMap { it.genres.mapNotNull(tmdbGenre::get) } +
            (hubContinue + hubMyList).flatMap { it.item?.genres.orEmpty() })
            .groupingBy { it.lowercase() }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.take(4)
        val general = if (show) listOf("best tv", "binge", "sitcom", "crime series", "miniseries", "sci-fi series", "trending shows", "anime")
            else listOf("best movies", "hidden gems", "cult classics", "underrated", "feel good", "heist", "time travel", "trending movies", "award winners")
        return (mine + general).distinct()
    }

    /**
     * Each step that builds the Movies and TV Shows rows, and whether it's working right now (Settings › AI):
     * (working, what it says). Read on the main thread; nothing is fetched.
     */
    fun pipelineStatus(): List<Pair<Boolean, String>> {
        val seeds = Taste.seeds().size
        val syncedAt = prefs.getLong("trakt_sync_at", 0)
        fun ago(t: Long) = android.text.format.DateUtils.getRelativeTimeSpanString(t).toString()
        val ownLists = listRows.count { it.reason == Ui.tr("Your MDBList list") }
        return listOf(
            (server != null) to (if (server != null) Ui.tr("Plex: {0} libraries", libraries.size.toString()) else Ui.tr("Plex: not signed in")),
            (seeds >= 3) to Ui.tr("Your picks: {0} titles", seeds.toString()),
            TraktAccount.signedIn to (if (!TraktAccount.signedIn) Ui.tr("Trakt: not signed in") else if (syncedAt == 0L) Ui.tr("Trakt: signed in, Plex history not synced yet")
                else Ui.tr("Trakt: Plex history synced {0}", ago(syncedAt))),
            couchMoneyFound to (if (couchMoneyFound) Ui.tr("CouchMoney: {0} lists found on your Trakt", cmCount.toString()) else Ui.tr("CouchMoney: no lists on your Trakt (connect it at couchmoney.tv)")),
            MdbList.key.isNotEmpty() to (if (MdbList.ownKey.isEmpty()) Ui.tr("MDBList: built-in key (scores and public lists; add your own key for your lists)")
                else Ui.tr("MDBList: your key, {0} of your lists shown", ownLists.toString())),
            Tmdb.configured to (if (Tmdb.configured) Ui.tr("TMDB: posters, backdrops, logos and trailers") else Ui.tr("TMDB: no key")),
            (Ai.any && hubAi.isNotEmpty()) to (if (!Ai.any) Ui.tr("AI: no provider available") else if (hubAi.isNotEmpty()) Ui.tr("AI: {0} rows made", hubAi.size.toString())
                else aiStatus?.let { Ui.tr(it) } ?: Ui.tr("AI: no rows yet")),
        )
    }
    /**
     * "Hide watched in AI rows" (on by default): titles you've seen on Plex or Trakt leave AI and personal rows. Off, they
     * stay with a "✓ Watched" label.
     */
    var hideWatchedAi by mutableStateOf(Opt.prefs()?.getBoolean("ai_hide_watched", true) ?: true)
        private set
    fun toggleHideWatchedAi() { hideWatchedAi = !hideWatchedAi; Opt.set("ai_hide_watched", hideWatchedAi); prefs.edit().remove("ai_rows_v2_at").apply() }
    /** What you've watched on Trakt ("mt…"/"mi…" movies, "tvt…"/"tvi…" shows), filled when personal rows load. */
    private var traktSeen by mutableStateOf<Set<String>>(emptySet())
    /** "Hide watched" on every menu row (not Continue Watching / New Episodes). */
    val hideWatchedMenus get() = TitleMenu.hideWatched
    fun toggleHideWatchedMenus() {
        TitleMenu.hideWatched = !TitleMenu.hideWatched; Opt.set("hide_watched_menus", TitleMenu.hideWatched)
        prefs.edit().remove("ai_rows_v2_at").apply()   // AI rows are picked again (from unwatched titles) next time
        // Rebuild the rows so each fills back up (or gets its watched titles back) instead of just showing fewer.
        viewModelScope.launch {
            if (TitleMenu.hideWatched) ensureSeen()
            endlessStates.clear(); endlessRows = emptyMap()
            loadHub(force = true); loadCustomRowItems(); loadTasteRows(force = true)
        }
    }
    private val seenLock = kotlinx.coroutines.sync.Mutex()
    private var seenTried = 0L
    /** Your Trakt watched movies and shows, once, so "Hide watched" works before the personal rows load. */
    fun loadTraktSeen() { viewModelScope.launch { ensureSeen() } }
    private suspend fun ensureSeen() {
        if (traktSeen.isNotEmpty() || !TraktAccount.signedIn) return
        seenLock.withLock {
            if (traktSeen.isNotEmpty() || System.currentTimeMillis() - seenTried < 120_000) return
            seenTried = System.currentTimeMillis()
            val all = withContext(Dispatchers.IO) {
                val ctx = getApplication<Application>(); val key = traktKey()
                val token = runCatching { TraktAccount.token(ctx) }.getOrNull() ?: return@withContext emptySet<String>()
                val m = runCatching { TraktApi.watchedMovies(key, token) }.getOrNull().orEmpty().flatMap { i -> listOfNotNull(i.tmdb?.let { "mt$it" }, i.imdb?.let { "mi$it" }) }
                val t = runCatching { TraktApi.watchedShows(key, token) }.getOrNull().orEmpty().flatMap { (i, _) -> listOfNotNull(i.tmdb?.let { "tvt$it" }, i.imdb?.let { "tvi$it" }) }
                (m + t).toSet()
            }
            if (all.isNotEmpty()) traktSeen = all
        }
    }
    /** With "Hide watched" on, rows fetch this many times more so they still fill after watched titles are taken out. */
    private val fillMore get() = if (TitleMenu.hideWatched) 3 else 1
    /** Takes out watched titles when "Hide watched" is on (before a row is cut to size, so it stays full). */
    private suspend fun dropWatched(l: List<HubTitle>): List<HubTitle> {
        if (!TitleMenu.hideWatched) return l
        ensureSeen()
        return l.filterNot { !it.resume && it.item?.type != "episode" && isWatched(it) }
    }

    fun isWatched(t: HubTitle): Boolean {
        val i = t.item
        if (i != null) {
            if (i.type == "movie" && i.viewCount > 0) return true
            if (i.type == "show" && i.leafCount > 0 && i.viewedLeafCount >= i.leafCount) return true
        }
        val id = t.traktId ?: return false
        if (id.isShow && i != null) return false   // a show partly watched on Plex isn't "watched"
        val p = if (id.isShow) "tv" else "m"
        return id.tmdb?.let { "${p}t$it" in traktSeen } == true || id.imdb?.let { "${p}i$it" in traktSeen } == true
    }
    fun aiCards(l: List<HubTitle>): List<HubTitle> {
        val gate = aiQualityOn; val min = aiMinImdb()
        return (if (hideWatchedAi || TitleMenu.hideWatched) l.filterNot(::isWatched) else l).filterNot { gate && tooLow(it, min) }
    }
    fun watchedBadge(t: HubTitle): String? = if (!hideWatchedAi && isWatched(t)) "✓ " + Ui.tr("Watched") else null

    // --- MDBList quality gate for AI rows (Settings › AI): drop picks below an IMDb score, show IMDb and Rotten Tomatoes ---
    /** ratingKey -> (IMDb score, Rotten Tomatoes %), from MDBList (saved a week). */
    val aiScores = androidx.compose.runtime.mutableStateMapOf<String, Pair<Double?, Double?>>()
    val aiQualityOn: Boolean get() = Opt.bool(AI_QUALITY, true)
    fun aiMinImdb(): Double = Opt.str(AI_MIN_IMDB, "6.0").toDoubleOrNull() ?: 6.0
    private fun tooLow(t: HubTitle, min: Double = aiMinImdb()): Boolean =
        aiQualityOn && t.item?.ratingKey?.let { aiScores[it]?.first }?.let { it < min } == true
    /** A score badge for an AI card ("IMDb 7.4 · RT 91%"), or "✓ Watched" when that's shown. */
    fun aiBadge(t: HubTitle): String? = watchedBadge(t) ?: t.item?.takeIf { it.ratings.isEmpty() }?.ratingKey?.let { aiScores[it] }?.let { (i, r) ->
        listOfNotNull(i?.let { "IMDb %.1f".format(it) }, r?.let { "RT ${it.toInt()}%" }).joinToString(" · ").ifEmpty { null } }
    /** Looks up MDBList scores for these cards (only ones with an IMDb number, never twice). Quietly skips on errors or limits. */
    private suspend fun scoreCards(cards: List<HubTitle>) {
        if (MdbList.key.isEmpty()) return
        val todo = cards.mapNotNull { c -> c.item?.let { m -> m.ratingKey?.takeIf { it !in aiScores }?.let { rk -> m.imdb?.let { rk to it } } } }.distinctBy { it.first }.take(150)
        if (todo.isEmpty()) return
        // A few at a time instead of one by one (up to 150 cards).
        val got = withContext(Dispatchers.IO) {
            todo.chunked(6).flatMap { part ->
                part.map { (rk, imdb) -> async { runCatching { MdbList.ratings(imdb) }.getOrNull()?.let { r ->
                    rk to (r.firstOrNull { it.source == "imdb" }?.value to r.firstOrNull { it.source == "rt" }?.value) } } }.mapNotNull { it.await() }
            }
        }
        got.forEach { (rk, v) -> aiScores[rk] = v }
    }

    /** Personal rows show only titles on your Plex (the pill in Movies / TV Shows). */
    var plexOnly by mutableStateOf(Opt.prefs()?.getBoolean("plex_only_mine", false) ?: false)
    fun togglePlexOnly() { plexOnly = !plexOnly; Opt.set("plex_only_mine", plexOnly) }

    /**
     * Personal rows in order. With CouchMoney, its first list is "Top picks for you" (it learns from all your Trakt
     * ratings and history); without it, the blend of your picks' recommendations is. Then the picks' genre row and MDBList.
     */
    val personalRows: List<AiRow> get() {
        val cm = listRows.take(cmCount); val mdb = listRows.drop(cmCount); val top = Ui.tr("Top picks for you")
        if (cm.isEmpty()) return tasteRows + mdb
        return listOf(cm[0].copy(title = top)) + cm.drop(1) + tasteRows.filter { it.title != top } + mdb
    }

    /** Clears the picks so "Pick 3 you like" starts fresh (Settings › AI). */
    fun resetTaste() {
        Taste.save(getApplication(), emptyList())
        tasteRows = emptyList()
        prefs.edit().remove("ai_rows_v2_at").apply()
    }

    /** Whether CouchMoney lists were found on your Trakt (else the picks screen suggests connecting it). */
    var couchMoneyFound by mutableStateOf(false)
        private set

    /** Saves the picks and starts building their rows right away. */
    fun saveTaste(picks: List<Taste.Seed>) {
        Taste.save(getApplication(), picks)
        tasteRows = emptyList()
        loadTasteRows(force = true)
        // AI picks rebuild with the new favourites.
        prefs.edit().remove("ai_rows_v2_at").apply()
    }

    /** What the last AI picks were built from (Settings shows it). */
    var aiInputs by mutableStateOf(prefs.getString("ai_inputs", null))
        private set

    fun loadAiPicks(liveShows: List<String>, force: Boolean = false) {
        if (!AiPicks.on || Profiles.kids) { hubAi = emptyList(); return }
        if (aiJob?.isActive == true) return
        val ctx = getApplication<Application>()
        aiJob = viewModelScope.launch {
            // Only the titles needed are read from the saved list (a big library is never loaded whole).
            suspend fun cardsFor(keys: List<String>): List<HubTitle> {
                val byKey = io { index.byKeys(keys) }.getOrNull().orEmpty().associateBy { it.ratingKey }
                return keys.mapNotNull { byKey[it] }.map { m -> HubTitle(m.displayTitle, m.year.takeIf { it > 0 }?.toString().orEmpty(), poster(m), m) }
            }
            // Reuse today's picks.
            val saved = prefs.getString("ai_rows_v2", null)
            // Fresh rows after 12 hours, or sooner once you've watched 5 more things (so they follow what you're into now).
            val builtAt = prefs.getLong("ai_rows_v2_at", 0)
            val habitsChanged = io { Habits.playsSince(builtAt) }.getOrNull() ?: 0
            if (!force && saved != null && System.currentTimeMillis() - builtAt < 12 * 3_600_000L && habitsChanged < 5) {
                runCatching {
                    val a = org.json.JSONArray(saved)
                    hubAi = (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                        AiRow(o.getString("t"), o.optString("r"), cardsFor(o.getJSONArray("k").let { k -> (0 until k.length()).map { k.getString(it) } }))
                    }.filter { it.cards.size >= 3 }
                }
                if (hubAi.isNotEmpty()) { scoreCards(hubAi.flatMap { it.cards }); return@launch }
            }
            if ((io { index.count() }.getOrNull() ?: 0) == 0) return@launch
            // Older picks stay on screen while new ones are made (and if making them fails).
            if (hubAi.isEmpty() && saved != null) runCatching {
                val a = org.json.JSONArray(saved)
                hubAi = (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                    AiRow(o.getString("t"), o.optString("r"), cardsFor(o.getJSONArray("k").let { k -> (0 until k.length()).map { k.getString(it) } }))
                }.filter { it.cards.size >= 3 }
            }
            aiStatus = "Making AI picks for you…"
            // Everything we know about your taste (titles and habits only).
            val key = traktKey()
            val token = if (TraktAccount.signedIn) io { TraktAccount.token(ctx) }.getOrNull() else null
            val history = if (token != null) io { TraktApi.historyEntries(key, token, 250).map { it.title } }.getOrNull().orEmpty().distinct().take(60) else emptyList()
            // The whole watch history, not just the latest: every show and movie ever watched on Trakt, and on Plex.
            val traktShows = if (token != null) io { TraktApi.watchedShows(key, token) }.getOrNull().orEmpty() else emptyList()
            val traktMovies = if (token != null) io { TraktApi.watchedMovies(key, token) }.getOrNull().orEmpty() else emptyList()
            val plexWatched = io { index.mostWatched(80) }.getOrNull().orEmpty()
            val plexWatchedCount = io { index.watchedCount() }.getOrNull() ?: 0
            val topShows = traktShows.sortedByDescending { it.second.size }.take(40).map { (id, eps) -> "${id.title} (${eps.size} eps)" }
            val loved = if (token != null) io { (TraktApi.ratedHigh(key, token, "movies") + TraktApi.ratedHigh(key, token, "shows")).map { it.id.title } }.getOrNull().orEmpty().take(30) else emptyList()
            // What they rated 1-4 or dropped on Trakt: told to the AI as "avoid", and never offered as a pick.
            val disliked = if (token != null) io { TraktApi.ratedLow(key, token, "movies") + TraktApi.ratedLow(key, token, "shows") }.getOrNull().orEmpty() else emptyList()
            val dropped = if (token != null) io { TraktApi.droppedShows(key, token) }.getOrNull().orEmpty() else emptyList()
            val avoidKeys = (disliked + dropped).flatMap { listOfNotNull(it.imdb, it.tmdb?.let { t -> (if (it.isShow) "s" else "m") + t }) }.toSet()
            // What people are watching and talking about online today (web and social media, twice a day), on your Plex.
            val trends = io { Trends.get() }.getOrNull().orEmpty()
            val trendingOnPlex = io {
                // By TMDB number first (exact), then by name; a show's year is when it began, so only movies check the year.
                val byId = index.matchEach(trends.map { TraktId(it.title, null, it.tmdb, null, it.type == "show") })
                trends.mapIndexedNotNull { k, t ->
                    (byId.getOrNull(k)?.takeIf { t.tmdb != null } ?: index.search(t.title, 8).firstOrNull { m ->
                        m.type == t.type && (t.type == "show" || t.year == 0 || m.year == 0 || kotlin.math.abs(m.year - t.year) <= 1) &&
                            (m.title.equals(t.title, true) || m.displayTitle.equals(t.title, true))
                    })?.let { it to t }
                }.distinctBy { it.first.ratingKey }.take(40)
            }.getOrNull().orEmpty()
            val habits = io { Habits.summary() }.getOrNull().orEmpty()
            val cal = java.util.Calendar.getInstance()
            val profile = buildString {
                if (habits.isNotEmpty()) appendLine("Viewing habits on this TV:\n$habits")
                if (trends.isNotEmpty()) appendLine("Trending online right now: " + trends.take(15).joinToString("; ") { it.title + (if (it.buzz.isNotEmpty()) " (" + it.buzz + ")" else "") })
                appendLine("Now: " + java.text.SimpleDateFormat("EEEE, MMMM d, h a", java.util.Locale.getDefault()).format(cal.time))
                appendLine("Language: " + java.util.Locale.getDefault().displayLanguage)
                if (history.isNotEmpty()) appendLine("Recently watched: " + history.joinToString("; "))
                if (topShows.isNotEmpty()) appendLine("Most-watched shows of all time (${traktShows.size} shows watched): " + topShows.joinToString("; "))
                if (traktMovies.isNotEmpty()) appendLine("Movies watched (${traktMovies.size} in all, a sample): " + traktMovies.shuffled().take(40).joinToString("; ") { it.title })
                if (plexWatched.isNotEmpty()) appendLine("Watched on Plex ($plexWatchedCount titles, most-watched first): " + plexWatched.take(60).joinToString("; ") { it.displayTitle })
                if (loved.isNotEmpty()) appendLine("Rated highly: " + loved.joinToString("; "))
                if (disliked.isNotEmpty()) appendLine("Rated low (1-4/10), avoid titles like these: " + disliked.take(25).joinToString("; ") { it.title })
                if (dropped.isNotEmpty()) appendLine("Dropped (stopped watching), avoid titles like these: " + dropped.take(25).joinToString("; ") { it.title })
                Taste.seeds().takeIf { it.isNotEmpty() }?.let { t -> appendLine("Picked as favourites when setting up: " + t.joinToString("; ") { it.title }) }
                if (hubContinue.isNotEmpty()) appendLine("In progress: " + hubContinue.take(15).joinToString("; ") { it.title })
                if (liveShows.isNotEmpty()) appendLine("Watches on live TV: " + liveShows.take(15).joinToString("; "))
                if (history.isEmpty() && loved.isEmpty() && hubContinue.isEmpty() && plexWatched.isEmpty() && traktShows.isEmpty()) appendLine("New viewer: no history yet; make broadly appealing, varied rows.")
            }
            // Titles on the server (unwatched first, a fresh mix each day), numbered for Claude.
            // With "Hide watched" on, watched titles and ones under the IMDb score gate are never offered, so no row is half-empty after filtering.
            val hiding = hideWatchedAi || TitleMenu.hideWatched
            if (hiding) ensureSeen()
            val gateMin = aiMinImdb()
            val pool = (trendingOnPlex.map { it.first } + io { index.sample(false, if (hiding) 650 else 450) + (if (hiding) emptyList() else index.sample(true, 100)) }.getOrNull().orEmpty()).distinctBy { it.ratingKey }
                .filterNot { m -> m.imdb in avoidKeys || m.tmdb?.let { t -> (if (m.type == "show") "s" else "m") + t in avoidKeys } == true }
                .filterNot { m -> hiding && isWatched(HubTitle(m.displayTitle, "", null, m, traktId = TraktId(m.title, m.imdb, m.tmdb, m.tvdb, m.type != "movie"))) }
                .filterNot { m -> aiQualityOn && m.ratingKey?.let { aiScores[it]?.first }?.let { it < gateMin } == true }
            val candidates = pool.mapIndexed { i, m -> AiPicks.Candidate(i, m.title, m.year, if (m.type == "show") "show" else "movie") }
            aiInputs = listOfNotNull(
                if (token != null) Ui.tr("Trakt: {0} shows and {1} movies watched, {2} recent plays, {3} rated highly", traktShows.size, traktMovies.size, history.size, loved.size) else Ui.tr("Trakt: not signed in"),
                Ui.tr("Plex: {0} watched titles, {1} in progress", plexWatchedCount, hubContinue.size),
                Ui.tr("TV Hub's own log: {0} plays", io { Habits.plays().size }.getOrNull() ?: 0),
                if (trends.isNotEmpty()) Ui.tr("Online buzz: {0} trending titles, {1} on your Plex", trends.size, trendingOnPlex.size) else null,
                if (liveShows.isNotEmpty()) Ui.tr("Live TV: {0} shows you watch", liveShows.size) else null,
            ).joinToString("\n")
            prefs.edit().putString("ai_inputs", aiInputs).apply()
            val r = io { AiPicks.build(profile, candidates) }
            r.onSuccess { rows ->
                val trendRow = if (trendingOnPlex.size >= 3) listOf(AiRow(Ui.tr("Trending online now"),
                    trendingOnPlex.first().second.buzz.ifEmpty { Ui.tr("What people are talking about today, on your Plex") },
                    cardsFor(trendingOnPlex.map { it.first.ratingKey ?: "" }).map { c ->
                        // Each card says why it's buzzing ("Season 2 just dropped").
                        trendingOnPlex.firstOrNull { it.first.ratingKey == c.item?.ratingKey }?.second?.buzz?.takeIf { it.isNotEmpty() }?.let { c.copy(subtitle = it) } ?: c
                    })) else emptyList()
                addWhys(rows.flatMap { row -> row.whys.mapNotNull { (id, why) -> pool.getOrNull(id)?.ratingKey?.let { it to why } } }.toMap())
                val picked = rows.map { row ->
                    val keys = (row.ids.mapNotNull { pool.getOrNull(it)?.ratingKey } + namedKeys(row.names, row.kind)).distinct().take(40)
                    AiRow(row.title, row.reason, cardsFor(keys))
                }
                // An AI row that's mostly the same titles as "Trending online now" is dropped (no near-copies).
                val trendKeys = trendRow.flatMap { r -> r.cards.mapNotNull { it.item?.ratingKey } }.toSet()
                val out = (trendRow + picked.filter { r ->
                    val keys = r.cards.mapNotNull { it.item?.ratingKey }
                    keys.isEmpty() || keys.count { it in trendKeys } * 2 < keys.size
                }).filter { it.cards.size >= 3 }
                if (out.isNotEmpty()) hubAi = out
                scoreCards(out.flatMap { it.cards })
                aiStatus = if (out.isEmpty()) "The AI didn't find good picks this time." else null
                AiLog.note(AiModels.Task.PICKS, Ui.tr("Made {0} rows: {1}", out.size, out.joinToString(", ") { it.title }))
                val a = org.json.JSONArray()
                out.forEach { row -> a.put(org.json.JSONObject().put("t", row.title).put("r", row.reason).put("k", org.json.JSONArray(row.cards.mapNotNull { it.item?.ratingKey }))) }
                prefs.edit().putString("ai_rows_v2", a.toString()).putLong("ai_rows_v2_at", System.currentTimeMillis()).apply()
            }.onFailure { aiStatus = Ui.tr("AI picks couldn't be made: {0}", it.message ?: "") }
        }
    }

    /** My Stuff: everything you've saved in one place (Trakt watchlist, favourites, collection, recently watched). */
    var showMyStuff by mutableStateOf(false)
    var myStuff by mutableStateOf<List<Pair<String, List<HubTitle>>>>(emptyList())
        private set
    var myStuffLoading by mutableStateOf(false)
        private set

    fun loadMyStuff() {
        if (myStuffLoading) return
        myStuffLoading = true
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val key = traktKey()
            val token = if (TraktAccount.signedIn) io { TraktAccount.token(ctx) }.getOrNull() else null
            val out = ArrayList<Pair<String, List<HubTitle>>>()
            suspend fun add(name: String, list: List<TraktApi.Title>) {
                if (list.isEmpty()) return
                val have = io { matchAll(list.map { it.id }) }.getOrNull() ?: list.map { null }
                val cards = list.mapIndexed { i, t -> HubTitle(t.id.title, t.year.takeIf { it > 0 }?.toString().orEmpty(),
                    have.getOrNull(i)?.let { poster(it) } ?: t.poster, have.getOrNull(i), 0f, t.overview, traktId = t.id, facts = t.facts) }
                if (cards.isNotEmpty()) { out += name to cards; myStuff = out.toList() }
            }
            if (token != null) {
                add("Watchlist", io { TraktApi.watchlistTitles(key, token, "movies") + TraktApi.watchlistTitles(key, token, "shows") }.getOrNull().orEmpty().take(60))
                add("Favorites", io { TraktApi.favorites(key, token, "movies") + TraktApi.favorites(key, token, "shows") }.getOrNull().orEmpty().take(60))
                val hist = io { TraktApi.historyEntries(key, token, 80) }.getOrNull().orEmpty().distinctBy { it.id.title }
                add("Recently watched", hist.map { TraktApi.Title(it.id, it.year, it.overview, it.poster, it.facts) }.take(40))
                add("Collection", io { TraktApi.collection(key, token, "movies") + TraktApi.collection(key, token, "shows") }.getOrNull().orEmpty().take(60))
            }
            myStuff = out.toList()
            myStuffLoading = false
        }
    }
    /** "Ask for something": a row answering the viewer's own request, from their Plex (Claude picks). */
    var askRow by mutableStateOf<AiRow?>(null)
        private set
    var askBusy by mutableStateOf<String?>(null)
        private set
    private var askJob: Job? = null

    fun ask(question: String) {
        if (question.isBlank() || !Ai.any) return
        askJob?.cancel()
        askBusy = question
        askJob = viewModelScope.launch {
            val want = section
            val pool = io { (index.sample(false, 500) + index.sample(true, 200)).distinctBy { it.ratingKey } }.getOrNull().orEmpty()
                .filter { want == null || (if (want == "show") it.type == "show" else it.type == "movie") }
            val profile = buildString {
                appendLine("Now: " + java.text.SimpleDateFormat("EEEE, MMMM d, h a", java.util.Locale.getDefault()).format(java.util.Date()))
                appendLine("Language: " + java.util.Locale.getDefault().displayLanguage)
                io { Habits.summary() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { appendLine(it) }
                Trends.cached().take(10).takeIf { it.isNotEmpty() }?.let { appendLine("Trending online: " + it.joinToString("; ") { t -> t.title }) }
            }
            val candidates = pool.mapIndexed { i, m -> AiPicks.Candidate(i, m.title, m.year, if (m.type == "show") "show" else "movie") }
            io { AiPicks.ask(question, profile, candidates) }
                .onSuccess { r ->
                    addWhys(r?.whys.orEmpty().mapNotNull { (id, why) -> pool.getOrNull(id)?.ratingKey?.let { it to why } }.toMap())
                    val keys = (r?.ids?.mapNotNull { pool.getOrNull(it)?.ratingKey }.orEmpty() +
                        namedKeys(r?.names.orEmpty(), want ?: r?.kind ?: "mixed")).distinct().take(40)
                    val byKey = io { index.byKeys(keys) }.getOrNull().orEmpty().associateBy { it.ratingKey }
                    val found = keys.mapNotNull { byKey[it] }.map { m -> HubTitle(m.displayTitle, m.year.takeIf { it > 0 }?.toString().orEmpty(), poster(m), m) }
                    scoreCards(found)
                    // Low scores are dropped unless you asked for something so-bad-it's-good.
                    val trashOk = Regex("(?i)guilty|trash|so bad|bad movies?|cheesy|b-movie|campy|terrible").containsMatchIn(question)
                    val cards = if (trashOk) found else found.filterNot { tooLow(it) }
                    askRow = if (r == null || cards.isEmpty()) AiRow(question, Ui.tr("Nothing on your Plex fits that. Try asking another way."), emptyList())
                        else AiRow(r.title.ifEmpty { question }, r.reason, cards)
                }
                .onFailure { askRow = AiRow(question, it.message ?: "", emptyList()) }
            askBusy = null
        }
    }

    /**
     * Titles Claude named from what it knows, found in the whole saved library (not only the sample it was sent):
     * an exact title match, the right kind (movie or show) and the year when given.
     */
    private suspend fun namedKeys(names: List<String>, kind: String): List<String> = io {
        fun norm(t: String) = t.lowercase().replace("&", "and").filter { it.isLetterOrDigit() }
        names.mapNotNull { raw ->
            val year = Regex("\\((\\d{4})\\)\\s*$").find(raw)?.groupValues?.get(1)?.toIntOrNull()
            val title = raw.replace(Regex("\\s*\\(\\d{4}\\)\\s*$"), "").trim()
            val want = norm(title).ifEmpty { return@mapNotNull null }
            index.search(title, 12).filter { m ->
                (kind == "mixed" || m.type == kind) && (m.type == "movie" || m.type == "show") &&
                    (norm(m.title) == want || norm(m.displayTitle) == want) &&
                    (year == null || m.year == 0 || kotlin.math.abs(m.year - year) <= 1)
            }.firstOrNull()?.ratingKey
        }
    }.getOrNull().orEmpty()

    fun clearAsk() { askJob?.cancel(); askBusy = null; askRow = null }

    /** "New & Popular on Netflix / Hulu / Prime Video / Disney+": each service's shows from Trakt, on Plex or not. */
    var hubServices by mutableStateOf<List<Pair<String, List<HubTitle>>>>(emptyList())
        private set
    private suspend fun loadServiceRows(@Suppress("UNUSED_PARAMETER") key: String) {
        // TMDB / JustWatch (US): movies and shows on each service, taking turns; the page keeps its own kind.
        if (!Tmdb.configured) { hubServices = emptyList(); return }
        val out = ArrayList<Pair<String, List<HubTitle>>>()
        for ((service, id) in listOf("Netflix" to 8, "Max" to 1899, "Disney+" to 337, "Apple TV+" to 350, "Prime Video" to 9, "Hulu" to 15)) {
            val q = "include_adult=false&with_watch_providers=$id&watch_region=US&sort_by=popularity.desc"
            val movies = cards(io { tmdbList("/discover/movie?$q", false, 2) }.getOrNull().orEmpty(), max = 30)
            val shows = cards(io { tmdbList("/discover/tv?$q", true, 2) }.getOrNull().orEmpty(), max = 30)
            val mixed = (0 until maxOf(movies.size, shows.size)).flatMap { i -> listOfNotNull(movies.getOrNull(i), shows.getOrNull(i)) }
            if (mixed.size >= 4) { out += service to mixed; hubServices = out.toList() }
        }
    }

    /** The season's rows and rotating picks for Home (AutoWidget-style): a different pick on every visit. */
    var hubDynamic by mutableStateOf<List<Pair<String, List<HubTitle>>>>(emptyList())
        private set
    private suspend fun loadDynamicRows(key: String) {
        val out = ArrayList<Pair<String, List<HubTitle>>>()
        // Spanish mode: "En Español" on top: the Spanish libraries' newest, and titles with a Spanish audio track (server catalog).
        if (LangMode.on) {
            val es = ArrayList<HubTitle>()
            for (lib in libraries.filter { (it.type == "movie" || it.type == "show") && LangMode.isModeLibrary(it.title) }) es += plexCards("/library/sections/${lib.id}/recentlyAdded", 20)
            es += HubServer.newest.filter { (_, l) -> l.any { LangMode.matches(it) } }.take(60).map { it.first }.filter { !Profiles.kids || Kids.ratingOk(it.contentRating) }.map { HubTitle(it.displayTitle, it.year.takeIf { y -> y > 0 }?.toString().orEmpty(), poster(it), it, 0f, it.summary) }
            es.distinctBy { it.item?.ratingKey }.takeIf { it.isNotEmpty() }?.let { out += (LangMode.mode?.row ?: "") to it.take(40); hubDynamic = out.toList() }
        }
        suspend fun row(kind: String, p: DynamicRows.Pick): Pair<String, List<HubTitle>>? {
            val acc = ArrayList<HubTitle>()
            // Holidays: your own Christmas titles first (Trakt's holiday list alone left only a handful with pictures).
            if (p.genre == "holiday") io {
                index.titleHasAny(DynamicRows.HOLIDAY_WORDS, if (kind == "movies") "movie" else "show", 60)
            }.getOrNull().orEmpty().forEach { m ->
                acc += HubTitle(m.displayTitle, m.year.takeIf { it > 0 }?.toString().orEmpty(), poster(m), m, traktId = TraktId(m.title, m.imdb, m.tmdb, m.tvdb, m.type == "show"))
            }
            val tm = if (Tmdb.configured) tmdbPick(kind, p) else null
            if (tm != null) acc += cards(io { tmdbList(tm, kind == "shows", 3) }.getOrNull().orEmpty(), max = 100)
            else for (page in 1..5) {
                val list = io { TraktApi.browse(key, kind, p.genre, p.years, p.list, 100, p.extra, page) }.getOrNull() ?: break
                acc += cards(list.map { TraktApi.Title(it.id, it.year, it.overview, it.poster, it.facts) }, max = 100)
                if (acc.size >= 40 || list.size < 100) break
            }
            return acc.distinctBy { it.item?.ratingKey ?: ("t:" + it.title) }.takeIf { it.size >= 4 }?.let { p.title to it.take(50) }
        }
        DynamicRows.seasonal(true)?.let { p -> row("movies", p)?.let { out += it; hubDynamic = out.toList() } }
        DynamicRows.seasonal(false)?.let { p -> row("shows", p)?.let { out += it; hubDynamic = out.toList() } }
        // The holiday episodes themselves (Bluey's "Verandah Santa", The Office's "Christmas Party"…): OK plays the episode.
        if (DynamicRows.seasonal(false)?.genre == "holiday") io { holidayEpisodes() }.getOrNull()?.takeIf { it.size >= 4 }?.let {
            out += Ui.tr("Christmas episodes") to it; hubDynamic = out.toList()
        }
        val visit = DynamicRows.nextVisit("home")
        DynamicRows.forVisit(true, visit, 2).firstNotNullOfOrNull { row("movies", it) }?.let { out += ("🎲 Today's Pick: " + it.first) to it.second; hubDynamic = out.toList() }
        DynamicRows.forVisit(false, visit, 2).firstNotNullOfOrNull { row("shows", it) }?.let { out += ("🎲 Today's Pick: " + it.first) to it.second; hubDynamic = out.toList() }
    }

    /** TMDB /trending/{movie|tv}/day, two pages, as Trakt-style titles (TMDB id, poster, overview). Empty without a TMDB key. */
    private fun tmdbTrending(show: Boolean): List<TraktApi.Title> {
        if (!Tmdb.configured) return emptyList()
        val out = ArrayList<TraktApi.Title>()
        for (page in 1..2) {
            val r = Tmdb.get("/trending/" + (if (show) "tv" else "movie") + "/day?page=$page&language=" + Tmdb.lang(), 3 * 3_600_000L)
                .optJSONArray("results") ?: break
            for (i in 0 until r.length()) {
                val o = r.optJSONObject(i) ?: continue
                val title = o.optString(if (show) "name" else "title")
                if (title.isBlank()) continue
                val year = o.optString(if (show) "first_air_date" else "release_date").take(4).toIntOrNull() ?: 0
                val poster = o.optString("poster_path").ifEmpty { null }?.let { "https://image.tmdb.org/t/p/w342$it" }
                out += TraktApi.Title(TraktId(title, null, o.optLong("id").takeIf { it > 0 }?.toString(), null, show), year,
                    o.optString("overview").ifEmpty { null }, poster)
            }
        }
        return out.distinctBy { it.id.tmdb }.take(40)
    }

    /**
     * One of MDBList's charts ("Top Watched Movies of the Week"…), found by name and kept for a day.
     * The exact name first, then the best-liked list whose name has it. Empty when MDBList has no key, is over
     * its limit or doesn't answer, so the caller falls back to TMDB.
     */
    private fun mdbChart(names: List<String>, show: Boolean): List<TraktApi.Title> {
        if (MdbList.key.isEmpty()) return emptyList()
        val want = if (show) "show" else "movie"
        for (q in names) {
            val found = runCatching { MdbList.searchLists(q) }.getOrNull().orEmpty().filter { it.kind == null || it.kind.startsWith(want) }
            val best = found.firstOrNull { it.name.equals(q, true) } ?: found.filter { it.name.contains(q, true) }.maxByOrNull { it.likes } ?: continue
            val items = runCatching { MdbList.items(best.id) }.getOrNull().orEmpty().filter { it.id.isShow == show }
            if (items.size >= 6) return items.map { e -> TraktApi.Title(e.id, e.year, e.overview, e.poster ?: TmdbPosters.url(show, e.id.tmdb, e.id.imdb, 342, null)) }
        }
        return emptyList()
    }

    // --- Brand Hub: a studio's or network's page (TMDB with_companies / with_networks) ---
    var brandOpen by mutableStateOf<Brands.Brand?>(null)
        private set
    var brandShelves by mutableStateOf<List<Pair<String, List<HubTitle>>>>(emptyList())
        private set
    var brandBackdrop by mutableStateOf<String?>(null)
        private set
    var brandLoading by mutableStateOf(false)
        private set
    var brandPlexOnly by mutableStateOf(false)
    private var brandJob: Job? = null
    fun closeBrand() { brandJob?.cancel(); brandOpen = null; brandShelves = emptyList(); brandBackdrop = null }
    fun openBrand(b: Brands.Brand) {
        brandJob?.cancel()
        brandOpen = b; brandShelves = emptyList(); brandBackdrop = null; brandLoading = true
        brandJob = viewModelScope.launch {
            try {
                val show = b.network
                val date = if (show) "first_air_date" else "primary_release_date"
                val votes = if (show) 200 else 500
                // The banner: the brand's best-rated title's backdrop.
                brandBackdrop = io {
                    val r = Tmdb.get(Brands.discover(b, "sort_by=vote_average.desc&vote_count.gte=$votes&page=1"), 86_400_000L).optJSONArray("results")
                    (0 until (r?.length() ?: 0)).mapNotNull { r?.optJSONObject(it)?.optString("backdrop_path")?.takeIf { p -> p.isNotEmpty() && p != "null" } }
                        .firstOrNull()?.let { "https://image.tmdb.org/t/p/w1280$it" }
                }.getOrNull()
                val out = ArrayList<Pair<String, List<HubTitle>>>()
                suspend fun shelf(title: String, extra: String, pages: Int = 3) {
                    val c = cards(io { tmdbList(Brands.discover(b, extra), show, pages) }.getOrNull().orEmpty(), max = 60)
                    if (c.isNotEmpty() && brandOpen == b) { out += title to c; brandShelves = out.toList() }
                }
                shelf(Ui.tr("Popular & Trending"), "sort_by=popularity.desc")
                shelf(Ui.tr("Critically Acclaimed"), "sort_by=vote_average.desc&vote_count.gte=$votes")
                shelf(Ui.tr("New & Recent Releases"), "$date.lte=${day(0)}&sort_by=$date.desc&vote_count.gte=" + (if (show) 5 else 20))
                // Ready on your Plex: a deeper read of the brand's catalog, only what's in your libraries.
                val ready = cards(io { tmdbList(Brands.discover(b, "sort_by=popularity.desc"), show, 10) }.getOrNull().orEmpty(), max = 400)
                    .filter { it.item != null }
                val have = (out.flatMap { it.second } + ready).filter { it.item != null }.distinctBy { it.item?.ratingKey }
                if (have.isNotEmpty() && brandOpen == b) { out += Ui.tr("Ready on Your Plex") to have; brandShelves = out.toList() }
                scoreCards(out.flatMap { it.second })
            } finally { if (brandOpen == b) brandLoading = false }
        }
    }
    /** A Brand Hub card's badge: MDBList's IMDb / RT scores and "On Plex". */
    fun brandBadge(t: HubTitle): String? {
        val sc = t.item?.ratingKey?.let { aiScores[it] }?.let { (i, r) ->
            listOfNotNull(i?.let { "IMDb %.1f".format(it) }, r?.let { "RT ${it.toInt()}%" }).joinToString(" · ").ifEmpty { null } }
        return listOfNotNull(sc, if (t.item != null) Ui.tr("ON PLEX") else null).joinToString(" · ").ifEmpty { null }
    }

    /** A row on Movies or TV Shows from MDBList or TMDB: [kind] is "movie" or "show". */
    data class ChartRow(val kind: String, val title: String, val note: String, val cards: List<HubTitle>)
    /** Top Rated, New to Streaming & Digital, In Theaters / Airing Today (Trending is in hubTrendingMovies / Shows). */
    var hubCharts by mutableStateOf<List<ChartRow>>(emptyList())
        private set
    var trendingNote by mutableStateOf("TMDB")
        private set

    private fun day(offset: Int): String = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
        .format(java.util.Date(System.currentTimeMillis() + offset * 86_400_000L))

    /**
     * The three-way split: MDBList for the quality-filtered Trending, Top Rated and New to Streaming & Digital rows,
     * TMDB for In Theaters / Airing Today, Coming Soon to Theaters and as the fallback when MDBList can't answer.
     * Trakt is only used for your own rows.
     */
    private suspend fun loadTrendingRows(@Suppress("UNUSED_PARAMETER") key: String) {
        val charts = ArrayList<ChartRow>()
        var fromMdb = false
        for (show in listOf(false, true)) {
            val k = if (show) "show" else "movie"; val t = if (show) "tv" else "movie"
            suspend fun chart(names: List<String>, fallback: () -> List<TraktApi.Title>): Pair<List<HubTitle>, String> {
                val m = io { mdbChart(names, show) }.getOrNull().orEmpty()
                val list = m.ifEmpty { io { fallback() }.getOrNull().orEmpty() }
                return cards(list, max = 40) to (if (m.isNotEmpty()) "MDBList" else "TMDB")
            }
            val (trend, tn) = chart(if (show) listOf("Top Watched TV Shows of the Week", "Trending TV Shows") else listOf("Top Watched Movies of the Week", "Trending Movies")) { tmdbTrending(show) }
            if (tn == "MDBList") fromMdb = true
            if (show) hubTrendingShows = trend else hubTrendingMovies = trend
            val (top, topN) = chart(if (show) listOf("Top Rated TV Shows", "IMDb Top Rated TV Shows") else listOf("IMDb Top 250", "Top Rated Movies")) { tmdbList("/$t/top_rated", show, 2) }
            if (top.size >= 4) charts += ChartRow(k, Ui.tr("Top Rated"), topN, top)
            val (fresh, fn) = chart(if (show) listOf("Latest TV Shows", "New TV Shows") else listOf("Latest Streaming Movies", "Latest Digital Releases", "New on Streaming")) {
                if (show) tmdbList("/tv/on_the_air", true, 2)
                else tmdbList("/discover/movie?include_adult=false&region=US&with_release_type=4%7C6&release_date.gte=${day(-60)}&release_date.lte=${day(0)}&sort_by=popularity.desc", false, 2)
            }
            if (fresh.size >= 4) charts += ChartRow(k, Ui.tr("New to Streaming & Digital"), fn, fresh)
            val now = cards(io { tmdbList(if (show) "/tv/airing_today" else "/movie/now_playing", show, 2) }.getOrNull().orEmpty(), max = 40)
            if (now.size >= 4) charts += ChartRow(k, Ui.tr(if (show) "Airing Today" else "In Theaters"), "TMDB", now)
            hubCharts = charts.toList()
        }
        trendingNote = if (fromMdb) "MDBList" else "TMDB"
    }

    /** Where a library page's seasonal / rotating pick reads from: TMDB discover (5 pages at once), else [trakt]. */
    private fun pickSource(kind: String, p: DynamicRows.Pick, trakt: (Int) -> List<TraktApi.Title>): (Int) -> List<TraktApi.Title> {
        val path = if (Tmdb.configured) tmdbPick(kind, p) else null
        return if (path == null) trakt else ({ pg -> if (pg == 1) tmdbList(path, kind == "shows", 5) else emptyList() })
    }

    /** TMDB discover for one of the season's / rotating picks (genre, decade, rating and length filters). Null if it can't be expressed. */
    private fun tmdbPick(kind: String, p: DynamicRows.Pick): String? {
        val show = kind == "shows"; val t = if (show) "tv" else "movie"
        val genres = if (show) mapOf("drama" to "18", "comedy" to "35", "crime" to "80", "animation" to "16", "reality" to "10764", "science-fiction" to "10765",
            "documentary" to "99", "anime" to "16", "mystery" to "9648", "fantasy" to "10765", "action" to "10759", "adventure" to "10759", "thriller" to "80%7C9648",
            "family" to "10751")
        else mapOf("action" to "28", "comedy" to "35", "horror" to "27", "animation" to "16", "science-fiction" to "878", "thriller" to "53", "family" to "10751",
            "romance" to "10749", "crime" to "80", "adventure" to "12", "fantasy" to "14", "mystery" to "9648", "documentary" to "99", "war" to "10752",
            "western" to "37", "music" to "10402", "drama" to "18")
        val keywords = mapOf("holiday" to "207317", "superhero" to "9715", "sporting-event" to "6075")
        val q = ArrayList<String>()
        p.genre?.let { g ->
            when {
                genres[g] != null -> { q += "with_genres=" + genres[g]; if (g == "anime") q += "with_original_language=ja" }
                keywords[g] != null && !(show && g != "holiday") -> q += "with_keywords=" + keywords[g]
                else -> return null
            }
        }
        val date = if (show) "first_air_date" else "primary_release_date"
        p.years?.split("-")?.takeIf { it.size == 2 }?.let { (a, b) -> q += "$date.gte=$a-01-01"; q += "$date.lte=$b-12-31" }
        p.extra?.split("&")?.forEach { part ->
            val (name, range) = part.split("=").let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "") }
            val (lo, hi) = range.split("-").let { (it.getOrNull(0)?.toIntOrNull() ?: 0) to (it.getOrNull(1)?.toIntOrNull()) }
            when (name) {
                "ratings" -> { q += "vote_average.gte=" + (lo / 10.0); if (p.extra.contains("votes=").not()) q += "vote_count.gte=" + (if (show) 150 else 500) }
                "votes" -> { q += "vote_count.gte=$lo"; hi?.let { q += "vote_count.lte=$it" } }
                "runtimes" -> { q += "with_runtime.gte=$lo"; hi?.let { q += "with_runtime.lte=$it" } }
                else -> return null
            }
        }
        if (p.list == "trending" && p.years == null) q += "$date.gte=" + day(-730)
        if (p.list == "popular" && p.extra == null) q += "vote_count.gte=100"
        q += "sort_by=popularity.desc"
        return "/discover/$t?include_adult=false&" + q.joinToString("&")
    }

    // --- Endless Movies / TV Shows: more rows load as you reach the bottom (TMDB, Trakt, MDBList, services, genres, your Plex) ---

    data class EndlessRow(val title: String, val note: String, val cards: List<HubTitle>)
    /** Each section keeps its own rows, so switching Movies ↔ TV Shows doesn't throw them away or mix them up. */
    private class EndlessState(var specs: List<Pair<Pair<String, String>, () -> List<TraktApi.Title>>>? = null, var next: Int = 0,
                               val seen: HashSet<String> = HashSet())
    private val endlessStates = HashMap<String, EndlessState>()
    var endlessRows by mutableStateOf<Map<String, List<EndlessRow>>>(emptyMap())
        private set
    private val endlessBusy = HashSet<String>()
    fun endless(section: String?): List<EndlessRow> = section?.let { endlessRows[it] }.orEmpty()
    fun endlessDone(section: String?): Boolean = section?.let { endlessStates[it] }?.let { st -> st.specs != null && st.next >= st.specs!!.size } ?: false

    /** TMDB results for [path] (movie or tv), as Trakt-style titles. */
    private fun tmdbList(path: String, show: Boolean, pages: Int = 2): List<TraktApi.Title> {
        if (!Tmdb.configured) return emptyList()
        val out = ArrayList<TraktApi.Title>()
        val sep = if ('?' in path) "&" else "?"
        for (page in 1..pages * fillMore) {
            val r = runCatching { Tmdb.get("$path${sep}page=$page&language=" + Tmdb.lang(), 12 * 3_600_000L).optJSONArray("results") }.getOrNull() ?: break
            for (i in 0 until r.length()) {
                val o = r.optJSONObject(i) ?: continue
                if (o.optBoolean("adult")) continue
                val title = o.optString(if (show) "name" else "title")
                if (title.isBlank()) continue
                val year = o.optString(if (show) "first_air_date" else "release_date").take(4).toIntOrNull() ?: 0
                val poster = o.optString("poster_path").ifEmpty { null }?.let { "https://image.tmdb.org/t/p/w342$it" } ?: continue
                out += TraktApi.Title(TraktId(title, null, o.optLong("id").takeIf { it > 0 }?.toString(), null, show), year,
                    o.optString("overview").ifEmpty { null }, poster)
            }
        }
        return out.distinctBy { it.id.tmdb }
    }

    private fun endlessSpecsFor(section: String): List<Pair<Pair<String, String>, () -> List<TraktApi.Title>>> {
        val show = section == "show"
        val t = if (show) "tv" else "movie"
        val kind = if (show) "shows" else "movies"
        val key = traktKey()
        val specs = ArrayList<Pair<Pair<String, String>, () -> List<TraktApi.Title>>>()
        fun add(title: String, note: String, load: () -> List<TraktApi.Title>) { specs += (title to note) to load }
        fun discover(q: String) = "/discover/$t?include_adult=false&$q"
        // Because you watched / saved: TMDB's recommendations for your recent titles.
        val seeds = (hubContinue + hubMyList).filter { it.traktId?.isShow == show && it.traktId.tmdb != null }.distinctBy { it.traktId?.tmdb }.take(6)
        seeds.forEach { s -> add(Ui.tr("Because you watched {0}", s.title.substringBefore(" · ")), "TMDB") { tmdbList("/$t/${s.traktId!!.tmdb}/recommendations", show, 1) } }
        if (key.isNotEmpty()) TraktAccount.token(getApplication())?.let { tok -> add(Ui.tr("Recommended for you"), "Trakt") { TraktApi.recommended(key, tok, kind, 40) } }
        // Charts.
        // Charts (Trending, Top Rated, New to Streaming, In Theaters / Airing Today) and the big services are rows up top.
        add(Ui.tr("Popular right now"), "TMDB") { tmdbList("/$t/popular", show) }
        if (show) add(Ui.tr("On the air this week"), "TMDB") { tmdbList("/tv/on_the_air", true) }
        // Studios (movies) and networks (shows), straight from TMDB; original movies from MDBList's curated lists.
        if (show) Brands.networks.forEach { b -> add(Ui.tr("{0} Originals", b.name), "TMDB") { tmdbList(Brands.discover(b, "sort_by=popularity.desc"), true) } }
        else {
            Brands.studios.forEach { b -> add(Ui.tr("From {0}", b.name), "TMDB") { tmdbList(Brands.discover(b, "sort_by=popularity.desc"), false) } }
            listOf("Netflix Originals", "Apple TV+ Originals", "Amazon Originals").forEach { l ->
                add(Ui.tr("{0} Movies", l.removeSuffix(" Originals") + " Original"), "MDBList") { mdbChart(listOf(l, l.removeSuffix("s") + " Movies"), false) }
            }
        }
        // Smaller streaming services (US availability from TMDB / JustWatch).
        listOf("Paramount+" to 531, "Peacock" to 386)
            .forEach { (name, id) -> add(Ui.tr("Popular on {0}", name), "TMDB") { tmdbList(discover("with_watch_providers=$id&watch_region=US&sort_by=popularity.desc"), show) } }
        // Genres: popular and best-rated of each.
        val genres = if (show) listOf("Comedy" to 35, "Drama" to 18, "Crime" to 80, "Sci-Fi & Fantasy" to 10765, "Animation" to 16, "Mystery" to 9648,
            "Action & Adventure" to 10759, "Documentary" to 99, "Reality" to 10764, "Family" to 10751, "Kids" to 10762, "War & Politics" to 10768, "Western" to 37)
        else listOf("Action" to 28, "Comedy" to 35, "Horror" to 27, "Sci-Fi" to 878, "Thriller" to 53, "Drama" to 18, "Animation" to 16, "Romance" to 10749,
            "Crime" to 80, "Adventure" to 12, "Fantasy" to 14, "Family" to 10751, "Mystery" to 9648, "Documentary" to 99, "War" to 10752, "History" to 36,
            "Music" to 10402, "Western" to 37)
        genres.forEach { (g, id) ->
            add(Ui.tr("Popular {0}", Ui.tr(g)), "TMDB") { tmdbList(discover("with_genres=$id&sort_by=popularity.desc"), show) }
            add(Ui.tr("Acclaimed {0}", Ui.tr(g)), "TMDB") { tmdbList(discover("with_genres=$id&sort_by=vote_average.desc&vote_count.gte=" + (if (show) 300 else 1000)), show) }
        }
        // Decades.
        listOf(1980, 1990, 2000, 2010).forEach { d ->
            val f = if (show) "first_air_date" else "primary_release_date"
            add(Ui.tr("Best of the {0}s", "$d"), "TMDB") { tmdbList(discover("$f.gte=$d-01-01&$f.lte=${d + 9}-12-31&sort_by=vote_count.desc"), show) }
        }
        // MDBList's top public lists.
        // More AI shelves than fit at the top (the first 3 show there), each still filtered and scored.
        hubAi.drop(3).forEach { row -> add("✨ " + row.title, Ui.tr("AI pick") + " · " + row.reason) {
            row.cards.mapNotNull { c ->
                val id = c.traktId ?: c.item?.let { i -> if (i.imdb == null && i.tmdb == null) null else TraktId(i.title, i.imdb, i.tmdb, i.tvdb, i.type != "movie") }
                id?.let { TraktApi.Title(it, c.item?.year ?: 0, c.overview, c.poster) }
            }
        } }
        // Well-liked public MDBList lists (top lists and lists for your genres), only down here, never at the top.
        runCatching { MdbList.variety(show, mdbWords(show)) }.getOrNull().orEmpty().take(24).forEach { l ->
            add(l.name, "MDBList") {
                MdbList.items(l.id).filter { it.id.isShow == show }.map { e ->
                    TraktApi.Title(e.id, e.year, e.overview, e.poster ?: TmdbPosters.url(show, e.id.tmdb, e.id.imdb, 342, null))
                }
            }
        }
        // The first few stay in order (personal first); the rest mix differently each day.
        val day = (System.currentTimeMillis() / 86_400_000L).toInt()
        val head = specs.take(seeds.size + 3)
        return head + specs.drop(head.size).shuffled(java.util.Random(day.toLong() + section.hashCode()))
    }

    /** Loads the next few rows for Movies or TV Shows; called when the bottom of the page comes into view. */
    fun loadMoreEndless(section: String?) {
        if (section != "movie" && section != "show") return
        if (!endlessBusy.add(section)) return
        val st = endlessStates.getOrPut(section) { EndlessState() }
        viewModelScope.launch {
            try {
                if (st.specs == null) st.specs = io { endlessSpecsFor(section) }.getOrNull().orEmpty()
                if (endlessStates[section] !== st) return@launch
                val specs = st.specs!!
                var added = 0
                while (added < 4 && st.next < specs.size) {
                    val (label, load) = specs[st.next++]
                    val list = io { load() }.getOrNull().orEmpty()
                    // The rows were reset meanwhile (Hide watched, another server): this load is stale, its rows would repeat.
                    if (endlessStates[section] !== st) return@launch
                    if (list.isEmpty()) continue
                    // Your Plex first; titles not on it follow (Watch on… / Request / add to Trakt).
                    val wantShow = section == "show"
                    val got = cards(list, max = 40).filter { c ->
                        val isShow = c.item?.type?.let { it != "movie" } ?: c.traktId?.isShow
                        isShow == wantShow && !isHidden(c)
                    }.sortedBy { if (it.item != null) 0 else 1 }.let { if (label.first.startsWith("✨ ")) aiCards(it) else it }   // AI: watched filter and score gate
                    // One key per title whether or not it's on Plex (TMDB number first), so it can't show twice.
                    val fresh = got.filter { st.seen.add(it.traktId?.tmdb?.let { n -> "tmdb:$n" } ?: it.item?.tmdb?.let { n -> "tmdb:$n" }
                        ?: it.item?.ratingKey ?: ("t:" + it.title.lowercase())) }
                    if (fresh.size < 6) continue
                    endlessRows = endlessRows + (section to (endlessRows[section].orEmpty() + EndlessRow(label.first, label.second, fresh)))
                    added++
                }
                // Nothing more came (all left were too small): still mark the section done so the spinner goes.
                if (added == 0 && st.next >= specs.size) endlessRows = endlessRows + (section to endlessRows[section].orEmpty())
            } finally { endlessBusy.remove(section) }
        }
    }


    /** Movies coming soon, to add to your collection or watchlist. */
    var hubComingSoon by mutableStateOf<List<HubTitle>>(emptyList())
        private set

    // --- Your own Home rows: any Trakt list, MDBList list or genre, pinned from the Trakt page ---

    data class CustomRow(val type: String, val id: String, val name: String, val kind: String = "", val genre: String = "", val years: String = "", val rotate: Boolean = false)

    var customRows by mutableStateOf(loadCustomRows())
        private set
    private fun loadCustomRows(): List<CustomRow> = try {
        val a = org.json.JSONArray(prefs.getString("custom_rows", "[]") ?: "[]")
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            CustomRow(it.optString("type"), it.optString("id"), it.optString("name"), it.optString("kind"), it.optString("genre"), it.optString("years"), it.optBoolean("rotate"))
        }
    } catch (_: Exception) { emptyList() }
    private fun saveCustomRows() {
        val a = org.json.JSONArray()
        customRows.forEach { a.put(org.json.JSONObject().put("type", it.type).put("id", it.id).put("name", it.name).put("kind", it.kind).put("genre", it.genre).put("years", it.years).put("rotate", it.rotate)) }
        prefs.edit().putString("custom_rows", a.toString()).apply()
    }
    fun pinRow(row: CustomRow) {
        if (customRows.any { it.type == row.type && it.id == row.id }) { notice = "\"${row.name}\" is already on Home."; return }
        customRows = customRows + row; saveCustomRows(); notice = "Pinned \"${row.name}\" to Home."
        loadCustomRowItems()
    }
    /** Rotating pinned rows share one Home slot that shows a different one every visit (AutoWidget's cycling group). */
    fun toggleRotate(row: CustomRow) {
        val items = customRowItems[row]
        val new = row.copy(rotate = !row.rotate)
        customRows = customRows.map { if (it == row) new else it }; saveCustomRows()
        if (items != null) customRowItems = customRowItems - row + (new to items)
    }
    /** Which rotating row shows this visit. */
    // One step of the rotation per visit, but always over today's pinned rows (a row pinned now shows without a restart).
    private val pinnedVisit by lazy { DynamicRows.nextVisit("pinned") }
    val rotatingPick: CustomRow? get() = customRows.filter { it.rotate }.let { r -> if (r.isEmpty()) null else r[pinnedVisit % r.size] }

    fun unpinRow(row: CustomRow) { customRows = customRows - row; saveCustomRows(); customRowItems = customRowItems - row }
    fun moveRow(row: CustomRow, delta: Int) {
        val l = customRows.toMutableList(); val i = l.indexOf(row); val j = i + delta
        if (i < 0 || j !in l.indices) return
        l.removeAt(i); l.add(j, row); customRows = l; saveCustomRows()
    }
    /** Pins what the Trakt page shows now: the open list, or the genre and decade. */
    fun pinCurrentTraktView() {
        val l = traktListOpen
        when {
            l != null -> pinRow(CustomRow(if (l.owner == "mdblist") "mdblist" else "trakt_list", l.id, l.name))
            traktTab == TraktTab.GENRES -> {
                val g = TraktApi.GENRES.firstOrNull { it.first == traktGenre }?.second ?: "All"
                val d = TraktApi.DECADES.firstOrNull { it.first == traktDecade }?.second
                val name = listOfNotNull(d, g, if (traktGenreKind == "movies") "Movies" else "Shows").joinToString(" ")
                pinRow(CustomRow("genre", "$traktGenreKind|$traktGenre|$traktDecade", name, traktGenreKind, traktGenre ?: "", traktDecade ?: ""))
            }
            else -> pinRow(CustomRow("trakt_tab", traktTab.name, traktTab.label))
        }
    }

    /** Pinned rows of your own history (collection, favorites, watchlist): "Hide watched" leaves them alone. */
    fun keepsWatched(row: CustomRow) = row.type == "trakt_tab" && row.id in setOf("WATCHLIST", "COLLECTION", "FAVORITES")
    var customRowItems by mutableStateOf<Map<CustomRow, List<HubTitle>>>(emptyMap())
        private set
    private var customRowsJob: Job? = null
    fun loadCustomRowItems() {
        val ctx = getApplication<Application>()
        // A newer load replaces one still running (two at once wrote over each other's rows).
        customRowsJob?.cancel()
        customRowsJob = viewModelScope.launch {
            val key = traktKey()
            for (row in customRows) {
                val entries = io {
                    val token = TraktAccount.token(ctx)
                    fun both(path: (String) -> String) = TraktApi.entries(key, path("movies"), "movies", token) + TraktApi.entries(key, path("shows"), "shows", token)
                    when (row.type) {
                        "trakt_list" -> TraktApi.listItems(key, token, row.id).map { titleEntry(it) }
                        "mdblist" -> MdbList.items(row.id)
                        "genre" -> TraktApi.browse(key, row.kind, row.genre.ifEmpty { null }, row.years.ifEmpty { null })
                        "auto" -> emptyList()   // built from Plex below
                        "trakt_tab" -> when (row.id) {
                            "WATCHLIST" -> both { "/sync/watchlist/$it/added?extended=full,images" }
                            "RECOMMENDED" -> both { "/recommendations/$it?limit=40&ignore_collected=false&extended=full,images" }
                            "COLLECTION" -> both { "/sync/collection/$it?extended=full,images" }
                            "FAVORITES" -> both { "/users/me/favorites/$it?extended=full,images" }
                            "COMING_SOON" -> TraktApi.comingSoon(key, token)
                            "NEW_SHOWS" -> TraktApi.newShows(key)
                            else -> emptyList()
                        }
                        else -> emptyList()
                    }
                }.getOrNull().orEmpty().take(60 * fillMore)
                if (row.type == "auto") {
                    val items = autoPlaylistItems(row.kind, row.genre)
                    customRowItems = customRowItems + (row to items.map { m -> HubTitle(m.displayTitle, m.year.takeIf { it > 0 }?.toString().orEmpty(), poster(m), m, traktId = TraktId(m.title, m.imdb, m.tmdb, m.tvdb, m.type == "show")) })
                    if (row.years == "trakt") syncAutoToTrakt(row.name, items)
                    continue
                }
                val matches = io { matchAll(entries.map { it.id }) }.getOrNull() ?: entries.map { null }
                val cards = entries.zip(matches).map { (e, item) ->
                    HubTitle(e.title, e.subtitle, item?.let { poster(it) } ?: e.poster, item, 0f, e.overview, traktId = e.id)
                }.let { if (keepsWatched(row)) it else dropWatched(it) }.take(60)
                    .sortedByDescending { it.item != null }   // what you can play first
                customRowItems = customRowItems + (row to cards)
            }
        }
    }

    // --- Kid mode: movies and shows rated for the kids' age ---
    var kidsMovies by mutableStateOf<List<PlexItem>>(emptyList())
        private set
    /** Kids: rows of real episodes for the season and themes (Christmas, birthdays, snow days…). Title -> episodes. */
    var kidsEpisodeRows by mutableStateOf<List<Pair<String, List<HubTitle>>>>(emptyList())
        private set

    private fun loadKidsEpisodeRows(shows: List<PlexItem>) {
        val allowed = shows.flatMap { listOfNotNull(it.ratingKey, it.title) }.toSet()
        if (allowed.isEmpty()) return
        viewModelScope.launch {
            val m = java.util.Calendar.getInstance().get(java.util.Calendar.MONTH)
            val themes = buildList {
                if (m == 11 || m == 10) add(Ui.tr("🎄 Christmas episodes") to listOf("christmas", "xmas", "santa", "holiday", "reindeer", "snowman", "navidad"))
                if (m == 9) add(Ui.tr("🎃 Halloween episodes") to listOf("halloween", "pumpkin", "spooky", "trick or treat", "costume"))
                if (m in 0..1 || m == 11) add(Ui.tr("❄️ Snow days") to listOf("snow", "winter", "sled", "frozen"))
                if (m in 5..7) add(Ui.tr("🏖 Summer fun") to listOf("beach", "summer", "pool", "camping", "vacation"))
                add(Ui.tr("🎂 Birthday episodes") to listOf("birthday"))
                add(Ui.tr("😂 Episodes full of pranks") to listOf("prank", "april fool", "trick", "joke"))
                add(Ui.tr("🐶 Pet episodes") to listOf("puppy", "puppies", "kitten", "doggy", "pets"))
            }
            val out = ArrayList<Pair<String, List<HubTitle>>>()
            for ((title, words) in themes) {
                val eps = io { episodesNamed(words, allowed, 40) }.getOrNull().orEmpty()
                if (eps.size >= 4) { out += title to eps; kidsEpisodeRows = out.toList() }
            }
        }
    }

        var kidsShows by mutableStateOf<List<PlexItem>>(emptyList())
        private set

    // --- MDBList on Kids: family / animation lists, cut down to what this child may watch ---

    /** Rows from MDBList for the kids' profile: lists a parent pinned for this child first, then family ones. */
    var kidsMdbRows by mutableStateOf<List<Pair<String, List<PlexItem>>>>(emptyList())
        private set

    private fun kidsPinsJson(): org.json.JSONObject = runCatching { org.json.JSONObject(prefs.getString("kids_mdb_pins", "{}") ?: "{}") }.getOrElse { org.json.JSONObject() }
    /** MDBList lists a parent pinned to this kids' profile: (id, name). */
    fun kidsPins(profileId: String): List<Pair<String, String>> = kidsPinsJson().optJSONArray(profileId)?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { it.optString("id") to it.optString("name") }
    }.orEmpty()
    /** Pins an MDBList list to a kids' profile, or unpins it when it's already there. */
    fun toggleKidsPin(profileId: String, listId: String, name: String) {
        val o = kidsPinsJson(); val old = kidsPins(profileId)
        val removed = old.any { it.first == listId }
        val now = if (removed) old.filterNot { it.first == listId } else old + (listId to name)
        o.put(profileId, org.json.JSONArray().apply { now.forEach { (i, n) -> put(org.json.JSONObject().put("id", i).put("name", n)) } })
        prefs.edit().putString("kids_mdb_pins", o.toString()).apply()
        val who = Profiles.all.firstOrNull { it.id == profileId }?.name ?: ""
        notice = Ui.tr(if (removed) "Removed \"{0}\" from {1}'s profile." else "Pinned \"{0}\" to {1}'s profile.", name, who)
    }

    // --- Kids "Pick your favorites" and AI shelves: per child, never sent to Trakt ---

    private fun kidSeedKey() = "kid_seed_titles_" + Profiles.activeId
    /** This child's favourites (Plex numbers), picked on Kids Home. Kept on this device only. */
    var kidSeeds by mutableStateOf<List<String>>(emptyList())
        private set
    fun loadKidSeeds() { kidSeeds = prefs.getString(kidSeedKey(), "")!!.split(",").filter { it.isNotEmpty() } }
    fun saveKidSeeds(keys: List<String>) {
        kidSeeds = keys.distinct(); prefs.edit().putString(kidSeedKey(), kidSeeds.joinToString(",")).apply()
        loadKidsAi(force = true)
    }

    /** AI rows for this child: only titles their age and the grown-up's rules allow, already on Plex. */
    var kidsAiRows by mutableStateOf<List<Pair<String, List<PlexItem>>>>(emptyList())
        private set
    private var kidsAiJob: Job? = null
    fun loadKidsAi(force: Boolean = false) {
        if (!Profiles.kids || !Ai.any) { kidsAiRows = emptyList(); return }
        if (kidsAiJob?.isActive == true) return
        val me = Profiles.activeId
        kidsAiJob = viewModelScope.launch {
            val pool = (kidsShows + kidsMovies).filter { Kids.safe(it) }.distinctBy { it.ratingKey }
            if (pool.size < 8) return@launch
            val byKey = pool.associateBy { it.ratingKey }
            fun show(saved: String) = runCatching {
                val a = org.json.JSONArray(saved)
                (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                    o.getString("t") to o.getJSONArray("k").let { k -> (0 until k.length()).mapNotNull { byKey[k.getString(it)] } }
                }.filter { it.second.size >= 4 }
            }.getOrDefault(emptyList())
            val saved = prefs.getString("kidai_rows_$me", null)
            if (saved != null) kidsAiRows = show(saved)
            if (!force && saved != null && System.currentTimeMillis() - prefs.getLong("kidai_at_$me", 0) < 12 * 3_600_000L && kidsAiRows.isNotEmpty()) return@launch
            val sig = kidSignals()
            val loved = sig.keys().asSequence().sortedByDescending { sig.optInt(it) }.mapNotNull { byKey[it]?.displayTitle }.take(20).toList()
            val seeds = kidSeeds.mapNotNull { byKey[it]?.displayTitle }
            val rules = Opt.str(KidsGuard.RULES, "").trim()
            val profile = buildString {
                if (seeds.isNotEmpty()) appendLine("Their favourites: " + seeds.joinToString("; "))
                if (loved.isNotEmpty()) appendLine("What they watch most here: " + loved.joinToString("; "))
                if (rules.isNotEmpty()) appendLine("The grown-up's rules: $rules")
                appendLine("Language: " + java.util.Locale.getDefault().displayLanguage)
                if (seeds.isEmpty() && loved.isEmpty()) appendLine("New here: make cheerful, varied rows.")
            }
            // Only titles they may watch, a fresh mix each day.
            val cand = pool.shuffled(java.util.Random(System.currentTimeMillis() / 86_400_000L)).take(400)
            val candidates = cand.mapIndexed { i, m -> AiPicks.Candidate(i, m.displayTitle, m.year, if (m.type == "show") "show" else "movie") }
            io { AiPicks.kids(profile, candidates) }.onSuccess { rows ->
                addWhys(rows.flatMap { r -> r.whys.mapNotNull { (id, w) -> cand.getOrNull(id)?.ratingKey?.let { it to w } } }.toMap())
                val out = rows.map { r -> ("✨ " + r.title) to r.ids.mapNotNull { cand.getOrNull(it) }.filter { Kids.safe(it) } }.filter { it.second.size >= 4 }
                if (out.isNotEmpty()) {
                    kidsAiRows = out
                    val a = org.json.JSONArray()
                    out.forEach { (t, l) -> a.put(org.json.JSONObject().put("t", t).put("k", org.json.JSONArray(l.mapNotNull { it.ratingKey }))) }
                    prefs.edit().putString("kidai_rows_$me", a.toString()).putLong("kidai_at_$me", System.currentTimeMillis()).apply()
                }
            }
        }
    }

    /** What this kid watches (kept per kids' profile, never mixed with another child or a grown-up): show or movie → plays. */
    private fun kidSignals(): org.json.JSONObject = runCatching { org.json.JSONObject(Opt.str("kid_watch_signals", "{}")) }.getOrElse { org.json.JSONObject() }
    private fun kidWatched(item: PlexItem) {
        val k = (if (item.type == "episode") item.showKey else item.ratingKey) ?: return
        val o = kidSignals(); o.put(k, o.optInt(k) + 1); Opt.set("kid_watch_signals", o.toString())
    }

    private fun loadKidsMdbRows() {
        if (!Profiles.kids || MdbList.key.isEmpty()) { kidsMdbRows = emptyList(); return }
        val me = Profiles.activeId
        viewModelScope.launch {
            val allowed = (kidsMovies + kidsShows).mapNotNull { it.ratingKey }.toSet()
            if (allowed.isEmpty()) return@launch
            val sig = kidSignals()
            val pinned = kidsPins(me).map { (id, name) -> TraktApi.UserList(id, name, 99, "mdblist") }
            // Family lists: found by name, a few searches a day so the shared key lasts.
            val kid = Regex("(?i)kid|family|animat|cartoon|disney|pixar|dreamworks|ghibli|preschool|children")
            val found = io {
                val day = System.currentTimeMillis() / 86_400_000L
                val words = listOf("kids", "family", "animation", "disney", "pixar", "cartoon", "dreamworks").shuffled(java.util.Random(day)).take(4)
                (MdbList.topLists() + words.flatMap { w -> runCatching { MdbList.searchLists(w) }.getOrDefault(emptyList()) })
                    .filter { kid.containsMatchIn(it.name) && it.count >= 10 }.distinctBy { it.id }.shuffled(java.util.Random(day))
            }.getOrNull().orEmpty()
            val out = ArrayList<Pair<String, List<PlexItem>>>()
            for (l in (pinned + found).distinctBy { it.id }.take(10)) {
                // Only titles on your Plex that this child may watch (their age rating and the kids' checks):
                // a list's other titles have no rating we can trust, so they're left out.
                val items = io { index.matchExternal(MdbList.items(l.id).map { it.id }) }.getOrNull().orEmpty()
                    .filter { it.ratingKey in allowed && Kids.safe(it) }
                    .sortedByDescending { sig.optInt(it.ratingKey ?: "") }   // what this child watches most first
                if (items.size >= 4) { out += ("✦ " + l.name) to items.take(40); kidsMdbRows = out.toList() }
            }
            kidsMdbRows = out.toList()
        }
    }

    fun loadKids() {
        val s = server ?: return
        viewModelScope.launch {
            val movies = ArrayList<PlexItem>(); val shows = ArrayList<PlexItem>()
            val ratings = java.net.URLEncoder.encode(Kids.ratingCsv(), "UTF-8")
            val all = libraries.filter { it.type == "movie" || it.type == "show" }
            for (lib in all.filter { Kids.libraryAllowed(it, all) }) {
                val items = io { PlexApi.page(s, clientId, "/library/sections/${lib.id}/all?contentRating=$ratings&sort=addedAt:desc", 0, 2000).items }
                    .getOrNull().orEmpty().filter { Kids.safe(it) }
                if (lib.type == "movie") movies += items else shows += items
            }
            // "Only PBS stuff": keep titles from that studio / network (or with it in the title).
            if (Kids.focus.isNotEmpty()) {
                val focusKeys = autoPlaylistItems(Kids.focus, "").mapNotNull { it.ratingKey }.toSet()
                movies.retainAll { it.ratingKey in focusKeys || it.title.contains(Kids.focus, true) }
                shows.retainAll { it.ratingKey in focusKeys || it.title.contains(Kids.focus, true) }
            }
            PlexIndex.kidsKeys = (movies + shows).mapNotNull { it.ratingKey }.toSet()
            // Spanish mode: Spanish titles first for the kids too.
            if (LangMode.on) { movies.sortBy { if (LangMode.hasModeAudio(this@PlexViewModel, it)) 0 else 1 }; shows.sortBy { if (LangMode.hasModeAudio(this@PlexViewModel, it)) 0 else 1 } }
            KidsGuard.boosted().takeIf { it.isNotEmpty() }?.let { up -> movies.sortBy { if (it.ratingKey in up) 0 else 1 }; shows.sortBy { if (it.ratingKey in up) 0 else 1 } }
            kidSignals().let { sig -> if (sig.length() > 0) { movies.sortByDescending { sig.optInt(it.ratingKey ?: "") }; shows.sortByDescending { sig.optInt(it.ratingKey ?: "") } } }
            kidsMovies = movies; kidsShows = shows
            loadKidsEpisodeRows(shows)
            loadKidsMdbRows()
            loadKidSeeds(); loadKidsAi()
            // With the AI key, Claude double-checks titles it hasn't seen (mis-rated grown-up shows slip past ratings).
            val unseen = (movies + shows).filter { Kids.aiVerdict(it.ratingKey) == null }.take(150)
            if (unseen.isNotEmpty() && Ai.any) {
                val verdicts = io { KidsScreen.check(unseen) }.getOrNull().orEmpty()
                if (verdicts.isNotEmpty()) {
                    Kids.setAiVerdicts(verdicts)
                    val up = KidsGuard.boosted()   // what the grown-up rules ask for more of comes first
                    kidsMovies = kidsMovies.filter { Kids.safe(it) }.sortedBy { if (it.ratingKey in up) 0 else 1 }
                    kidsShows = kidsShows.filter { Kids.safe(it) }.sortedBy { if (it.ratingKey in up) 0 else 1 }
                    PlexIndex.kidsKeys = (kidsMovies + kidsShows).mapNotNull { it.ratingKey }.toSet()
                }
            }
        }
    }

    // --- Plex <-> Trakt watched sync (what PlexTraktSync does, from the app) ---

    var syncStatus by mutableStateOf<String?>(null)
        private set
    private var syncJob: Job? = null

    /**
     * Makes Plex and Trakt agree on what you've watched: Trakt plays are marked watched on Plex, and
     * Plex plays Trakt doesn't have are added to your Trakt history. Movies and every episode of shows on Plex.
     */
    fun syncPlexTrakt(toPlex: Boolean = true, toTrakt: Boolean = true) {
        val s = server ?: run { syncStatus = "Sign in to Plex first."; return }
        val ctx = getApplication<Application>()
        if (syncJob?.isActive == true) return
        syncJob = viewModelScope.launch {
            var failedParts = 0
            val r = io {
                val key = traktKey()
                val token = TraktAccount.token(ctx) ?: throw IllegalStateException("Sign in to Trakt first.")
                fun idKey(i: TraktId) = listOfNotNull(i.imdb, i.tmdb?.let { "tmdb:$it" }, i.tvdb?.let { "tvdb:$it" })
                fun plexKeys(p: PlexItem) = listOfNotNull(p.imdb, p.tmdb?.let { "tmdb:$it" }, p.tvdb?.let { "tvdb:$it" })
                var toPlexN = 0
                var noIds = 0   // Plex items with no IMDb/TMDB/TVDB number (local or "Personal media" agent): Trakt can't match them
                syncStatus = Ui.tr("Reading your Trakt history…")
                val traktMovies = TraktApi.watchedMovies(key, token).flatMap { idKey(it) }.toSet()
                val traktShows = TraktApi.watchedShows(key, token)
                val byKey = HashMap<String, Set<Pair<Int, Int>>>()
                traktShows.forEach { p -> idKey(p.first).forEach { k -> byKey[k] = (byKey[k].orEmpty() + p.second) } }

                // Plex → Trakt: what you watched on every server your account reaches (yours and shared ones), read
                // straight from each server with the date of each play.
                val addMovies = LinkedHashMap<String, Pair<TraktId, Long>>()
                val addShows = HashMap<String, Pair<TraktId, HashMap<Pair<Int, Int>, Long>>>()
                if (toTrakt) {
                    val acct = prefs.getString("plex_account_token", null) ?: prefs.getString("plex_token", null)
                    val others = if (acct == null) emptyList() else runCatching { PlexApi.servers(acct, clientId) }.getOrNull().orEmpty()
                    val targets = listOf(s) + others.filter { it.name != s.name }.mapNotNull { info ->
                        runCatching { PlexApi.findServer(acct!!, clientId, info.id) }.getOrNull()
                    }
                    fun all(srv: PlexServer, path: String): List<PlexItem> {
                        val out = ArrayList<PlexItem>(); var start = 0
                        while (true) {
                            val page = runCatching { PlexApi.page(srv, clientId, path, start, 1000, kidsFilter = false).items }.getOrNull() ?: break
                            out += page; start += page.size
                            if (page.size < 1000) break
                        }
                        return out
                    }
                    fun addMovie(id: TraktId, keys: List<String>, at: Long) {
                        if (keys.isEmpty() || keys.any { it in traktMovies }) return
                        val k = keys.first(); val old = addMovies[k]
                        if (old == null || (at > 0 && (old.second <= 0 || at < old.second))) addMovies[k] = id to at   // first time you watched it
                    }
                    fun addEpisode(id: TraktId, keys: List<String>, season: Int, episode: Int, at: Long) {
                        if (keys.isEmpty() || season <= 0 || episode <= 0) return
                        val se = season to episode
                        if (keys.any { k -> se in byKey[k].orEmpty() }) return
                        val m = addShows.getOrPut(keys.first()) { id to HashMap() }.second
                        val old = m[se]
                        if (old == null || (at > 0 && (old <= 0 || at < old))) m[se] = at
                    }
                    // Servers you own also keep a play history that survives deleted titles and reset watch marks.
                    val owned = others.filter { it.owned }.map { it.name }.toSet()
                    val resolved = HashMap<String, TraktId?>(); var lookups = 0
                    fun resolve(title: String, year: Int, show: Boolean): TraktId? {
                        val k = "$show|$title|$year"
                        if (resolved.containsKey(k)) return resolved[k]
                        return (if (lookups++ >= 600) null else tmdbResolve(title, year, show)).also { resolved[k] = it }
                    }
                    targets.distinctBy { it.name }.forEachIndexed { n, srv ->
                        val libs = runCatching { PlexApi.libraries(srv, clientId) }.getOrNull().orEmpty().filter { it.type == "movie" || it.type == "show" }
                        val moviesByRk = HashMap<String, PlexItem>(); val showsByRk = HashMap<String, PlexItem>()
                        for (lib in libs) {
                            syncStatus = Ui.tr("Reading Plex: {0} · {1} ({2} of {3})", srv.name, lib.title, "${n + 1}", "${targets.size}")
                            if (lib.type == "movie") {
                                for (m in all(srv, "/library/sections/${lib.id}/all?type=1&includeGuids=1")) {
                                    m.ratingKey?.let { moviesByRk[it] = m }
                                    if (m.viewCount <= 0) continue
                                    val keys = plexKeys(m); if (keys.isEmpty()) { noIds++; continue }
                                    addMovie(TraktId(m.title, m.imdb, m.tmdb, m.tvdb, false), keys, m.lastViewedAt)
                                }
                            } else {
                                val shows = all(srv, "/library/sections/${lib.id}/all?type=2&includeGuids=1").associateBy { it.ratingKey }
                                shows.forEach { (rk, sh) -> if (rk != null) showsByRk[rk] = sh }
                                for (ep in all(srv, "/library/sections/${lib.id}/all?type=4&viewCount%3E%3E=0")) {
                                    val show = shows[ep.showKey] ?: continue
                                    val keys = plexKeys(show); if (keys.isEmpty()) { noIds++; continue }
                                    addEpisode(TraktId(show.title, show.imdb, show.tmdb, show.tvdb, true), keys, ep.season, ep.index, ep.lastViewedAt)
                                }
                            }
                        }
                        if (srv.name in owned) {
                            syncStatus = Ui.tr("Reading Plex play history: {0}", srv.name)
                            val plays = runCatching { PlexApi.history(srv, clientId) }.getOrNull().orEmpty()
                            for (p in plays) {
                                val at = p.viewedAt * 1000
                                if (p.type == "movie") {
                                    val m = p.ratingKey?.let { moviesByRk[it] }
                                    val id = if (m != null && plexKeys(m).isNotEmpty()) TraktId(m.title, m.imdb, m.tmdb, m.tvdb, false) else resolve(p.title, p.year, false)
                                    if (id != null) addMovie(id, idKey(id), at)
                                } else if (p.type == "episode") {
                                    val sh = p.showKey?.let { showsByRk[it] }
                                    val id = if (sh != null && plexKeys(sh).isNotEmpty()) TraktId(sh.title, sh.imdb, sh.tmdb, sh.tvdb, true) else resolve(p.showTitle, 0, true)
                                    if (id != null) addEpisode(id, idKey(id), p.season, p.episode, at)
                                }
                            }
                        }
                    }
                }

                // Trakt → Plex: marked watched on this server.
                if (toPlex) {
                    syncStatus = Ui.tr("Marking Trakt plays on Plex…")
                    for (m in index.allOfType("movie")) {
                        val keys = plexKeys(m)
                        if (m.viewCount == 0 && keys.any { it in traktMovies }) { runCatching { PlexApi.setWatched(s, clientId, m.ratingKey ?: return@runCatching, true) }; toPlexN++ }
                    }
                    for (show in index.allOfType("show")) {
                        val trakt = plexKeys(show).flatMap { byKey[it].orEmpty() }.toSet()
                        if (trakt.isEmpty() || (show.leafCount > 0 && show.viewedLeafCount >= show.leafCount)) continue
                        val leaves = runCatching { PlexApi.page(s, clientId, "/library/metadata/${show.ratingKey}/allLeaves", 0, 3000).items }.getOrNull() ?: continue
                        for (ep in leaves) if ((ep.season to ep.index) in trakt && ep.viewCount == 0) {
                            runCatching { PlexApi.setWatched(s, clientId, ep.ratingKey ?: return@runCatching, true) }; toPlexN++
                        }
                    }
                }
                val eps = addShows.values.sumOf { it.second.size }
                var res = TraktApi.HistoryResult(0, 0, 0, 0)
                if (toTrakt && (addMovies.isNotEmpty() || eps > 0)) {
                    syncStatus = Ui.tr("Sending {0} movies and {1} episodes to Trakt…", "${addMovies.size}", "$eps")
                    res = TraktApi.addHistoryDated(key, token, addMovies.values.toList(),
                        addShows.values.associate { (id, m) -> id to m.map { (se, at) -> TraktApi.Play(se.first, se.second, at) } }) { i, total ->
                        syncStatus = Ui.tr("Sending to Trakt: part {0} of {1}…", "$i", "$total")
                    }
                }
                failedParts = res.failed
                if (res.failed > 0 && res.movies + res.episodes == 0) throw java.io.IOException(Ui.tr("Trakt didn't accept the history. Try again later."))
                Ui.tr("Synced ✓ · {0} movies and {1} episodes added to Trakt · {2} marked watched on Plex", "${res.movies}", "${res.episodes}", "$toPlexN") +
                    (if (res.notFound > 0) " · " + Ui.tr("{0} titles Trakt couldn't find", "${res.notFound}") else "") +
                    (if (res.failed > 0) " · " + Ui.tr("{0} parts failed; they'll be retried next sync", "${res.failed}") else "") +
                    (if (noIds > 0) " · " + Ui.tr("{0} watched items have no IMDb/TMDB number on Plex, so Trakt can't match them", "$noIds") else "")
            }
            val first = !prefs.getBoolean("trakt_synced_v3", false)
            syncStatus = r.getOrElse { Ui.tr("Sync failed: {0}", it.message ?: "") }
            if (first) notice = Ui.tr("Plex history → Trakt: {0}", syncStatus ?: "")
            // Only a sync that worked waits a day; a failed one tries again next time.
            if (r.isSuccess) prefs.edit().putLong("trakt_sync_at", System.currentTimeMillis() - (if (failedParts > 0) 23 * 3_600_000L else 0L)).putBoolean("trakt_synced_v3", true).apply()   // failed parts: retry in about an hour
            refreshHome()
        }
    }

    // --- Self-updating playlists (made by the assistant): every title whose studio / network / genre matches ---

    /** Every movie and show on Plex whose studio or network contains [word] and/or whose genre is [genre]. */
    suspend fun autoPlaylistItems(word: String, genre: String): List<PlexItem> {
        val s = server ?: return emptyList()
        val out = ArrayList<PlexItem>()
        for (lib in libraries.filter { it.type == "movie" || it.type == "show" }) {
            val paths = ArrayList<String>()
            if (word.isNotBlank()) for (field in listOf("studio", "network")) {
                io { PlexApi.directories(s, clientId, "/library/sections/${lib.id}/$field") }.getOrNull().orEmpty()
                    .filter { it.second.contains(word, ignoreCase = true) }
                    .forEach { (k, _) -> paths += "/library/sections/${lib.id}/all?$field=${java.net.URLEncoder.encode(k, "UTF-8")}&includeGuids=1" }
            }
            if (genre.isNotBlank()) {
                val g = io { PlexApi.directories(s, clientId, "/library/sections/${lib.id}/genre") }.getOrNull().orEmpty().filter { it.second.equals(genre, true) }
                if (word.isBlank()) g.forEach { (k, _) -> paths += "/library/sections/${lib.id}/all?genre=$k&includeGuids=1" }
                else for (i in paths.indices) g.firstOrNull()?.let { (k, _) -> paths[i] = paths[i] + "&genre=$k" }
            }
            for (p in paths) out += io { PlexApi.page(s, clientId, p, 0, 2000).items }.getOrNull().orEmpty()
        }
        return out.distinctBy { it.ratingKey }.sortedBy { it.title.lowercase() }
    }

    /** Keeps a Trakt list with [name] holding every one of [items] (adds what's new). */
    private suspend fun syncAutoToTrakt(name: String, items: List<PlexItem>) {
        val ctx = getApplication<Application>()
        io {
            val k = traktKey(); val t = TraktAccount.token(ctx) ?: return@io
            val list = TraktApi.ownLists(k, t).firstOrNull { it.name.equals(name, true) } ?: TraktApi.createList(k, t, name)
            val have = TraktApi.listItems(k, t, list.id).mapNotNull { it.id.imdb ?: it.id.tmdb }.toSet()
            val missing = items.filter { (it.imdb ?: it.tmdb) != null && (it.imdb ?: it.tmdb) !in have }
                .map { TraktId(it.title, it.imdb, it.tmdb, it.tvdb, it.type == "show") }
            if (missing.isNotEmpty()) TraktApi.addManyToList(k, t, list.id, missing)
        }
    }

    /** Adds a self-updating playlist row (and Trakt list when [toTrakt]). Returns how many titles it has now. */
    suspend fun addAutoPlaylist(name: String, word: String, genre: String, toTrakt: Boolean): Int {
        val row = CustomRow("auto", "auto:$word|$genre|$name", name, word, genre, if (toTrakt) "trakt" else "")
        customRows = customRows.filter { it.id != row.id } + row; saveCustomRows()
        val items = autoPlaylistItems(word, genre)
        customRowItems = customRowItems + (row to items.map { m -> HubTitle(m.displayTitle, m.year.takeIf { it > 0 }?.toString().orEmpty(), poster(m), m) })
        if (toTrakt) syncAutoToTrakt(name, items)
        return items.size
    }

    /** "My own files" open on the Library home. */
    var showMyFiles by mutableStateOf(false)
    /** Stremio add-ons screen, and a title opened there from elsewhere (Home's "not on Plex" card). */
    var showAddons by mutableStateOf(false)
    var showAnime by mutableStateOf(false)
    var showChannels by mutableStateOf(false)
    var addonTitle by mutableStateOf<Stremio.Meta?>(null)

    /** Recently added titles per library, for the Netflix-style Library home. */
    var recentByLibrary by mutableStateOf<List<Pair<PlexLibrary, List<PlexItem>>>>(emptyList())
        private set
    fun loadRecentByLibrary() {
        val s = server ?: return
        viewModelScope.launch {
            val out = ArrayList<Pair<PlexLibrary, List<PlexItem>>>()
            for (lib in libraries.filter { it.type == "movie" || it.type == "show" }) {
                val items = io { PlexApi.page(s, clientId, "/library/sections/${lib.id}/recentlyAdded", 0, 24).items }.getOrNull().orEmpty()
                if (items.isNotEmpty()) { out += lib to items; recentByLibrary = out.toList() }
            }
            CardBadges.fromRecent(out.flatMap { it.second.take(15) })
            // Today's picture for "Who's watching?".
            launch(Dispatchers.IO) { runCatching { PickerArt.refresh(getApplication(), this@PlexViewModel) } }
        }
    }

    /** A show's episodes: from memory, else the copy saved on the device (6 hours), else the server (then saved). */
    private suspend fun leaves(showRk: String, fromServer: Boolean = false): List<PlexItem>? {
        if (!fromServer) {
            synchronized(leavesCache) { leavesCache[showRk] }?.let { return it }
            io { index.episodes(showRk, 6 * 3_600_000L) }.getOrNull()?.let { saved -> synchronized(leavesCache) { leavesCache[showRk] = saved }; return saved }
        }
        val s = server ?: return null
        val fresh = io { PlexApi.page(s, clientId, "/library/metadata/$showRk/allLeaves", 0, 3000).items }.getOrNull() ?: return null
        synchronized(leavesCache) { leavesCache[showRk] = fresh }
        io { index.saveEpisodes(showRk, fresh) }
        return fresh
    }

    /** The Plex episode for a show's season and episode number, if you have it. */
    private suspend fun episodeOnPlex(show: PlexItem?, season: Int, episode: Int): PlexItem? {
        val rk = show?.ratingKey ?: return null
        // Not in the saved copy? It may have just been added: ask the server once.
        return leaves(rk)?.firstOrNull { it.season == season && it.index == episode }
            ?: leaves(rk, fromServer = true)?.firstOrNull { it.season == season && it.index == episode }
    }

    /** Episodes of your shows airing in the next 7 days (the tail of Continue Watching, "Airs …"). */
    var hubAiringSoon by mutableStateOf<List<HubTitle>>(emptyList())
        private set
    /** Your Trakt watchlist ("My List" on Home) and your own Trakt lists, each as a Home row. */
    var hubMyList by mutableStateOf<List<HubTitle>>(emptyList())
        private set
    var hubUserLists by mutableStateOf<List<AiRow>>(emptyList())
        private set

    private fun sameId(a: TraktId?, b: TraktId?) = a != null && b != null && a.isShow == b.isShow &&
        ((a.imdb != null && a.imdb == b.imdb) || (a.tmdb != null && a.tmdb == b.tmdb) || a.title.equals(b.title, true))

    /** Whether a title is on My List (your Trakt watchlist). */
    fun inMyList(t: HubTitle): Boolean = t.traktId?.let { id -> hubMyList.any { sameId(it.traktId, id) } } == true

    /** "+ My List" / "✓ In My List": adds or removes on Trakt, and the Home row follows at once. */
    fun toggleMyList(t: HubTitle) {
        val id = t.traktId ?: return
        val add = !inMyList(t)
        hubMyList = if (add) listOf(t) + hubMyList else hubMyList.filterNot { sameId(it.traktId, id) }
        traktSetWatchlist(id, add)
    }

    // ------------------------------------------------------------ The title menu (long press, or hold OK)

    /** A short message at the bottom of the screen. */
    fun tell(msg: String) { notice = msg }

    /** A title's id for Trakt: its own, or one built from the Plex item's numbers. */
    fun idOf(t: HubTitle): TraktId? = t.traktId ?: t.item?.let { m ->
        if (m.type == "episode" || m.type == "season") TraktId(m.showTitle ?: m.title, null, null, null, true)
        else TraktId(m.title, m.imdb, m.tmdb, m.tvdb, m.type == "show")
    }
    /** [idOf] with real numbers: an episode looks up its show on your Plex copy, anything else asks TMDB by name. */
    suspend fun resolveId(t: HubTitle): TraktId? {
        val id = idOf(t) ?: return null
        if (id.tmdb != null || id.imdb != null || id.tvdb != null) return id
        return io {
            val m = t.item
            val show = if (m != null && (m.type == "episode" || m.type == "season")) m.showKey?.let { index.byKeys(listOf(it)).firstOrNull() } else null
            if (show != null && (show.tmdb != null || show.imdb != null)) TraktId(show.title, show.imdb, show.tmdb, show.tvdb, true)
            else tmdbResolve(id.title, if (id.isShow) 0 else (m?.year ?: 0), id.isShow)
        }.getOrNull() ?: id
    }

    private fun keysOf(t: HubTitle): Set<String> = setOfNotNull(
        t.item?.ratingKey?.let { "rk:$it" },
        (t.traktId?.tmdb ?: t.item?.tmdb)?.let { "tmdb:$it" },
        (t.traktId?.imdb ?: t.item?.imdb)?.let { "imdb:$it" })

    /** Titles you hid from the menu: they stay out of every row. */
    var hidden by mutableStateOf(prefs.getStringSet("hidden_titles", emptySet())!!.toSet())
        private set
    fun isHidden(t: HubTitle) = hidden.isNotEmpty() && keysOf(t).any { it in hidden }
    // Cards ask through TitleMenu; set here (before any card draws) so a hidden title never shows, even on the first frame.
    init {
        TitleMenu.hiddenCheck = { isHidden(it) }
        TitleMenu.watchedCheck = { isWatched(it) }
        TitleMenu.hideWatched = Opt.prefs()?.getBoolean("hide_watched_menus", false) ?: false
        if (TitleMenu.hideWatched) loadTraktSeen()
    }
    fun hide(t: HubTitle) {
        hidden = hidden + keysOf(t); prefs.edit().putStringSet("hidden_titles", hidden).apply()
        notice = Ui.tr("Hidden. Settings › AI › Show hidden titles again brings it back.")
    }
    fun unhideAll() { hidden = emptySet(); prefs.edit().remove("hidden_titles").apply(); notice = Ui.tr("Hidden titles are back.") }

    /** Titles you pinned to Home from the menu. */
    var pinnedTitles by mutableStateOf<List<HubTitle>>(emptyList())
        private set
    private fun pinnedJson(): org.json.JSONArray = runCatching { org.json.JSONArray(prefs.getString("pinned_titles", "[]")) }.getOrElse { org.json.JSONArray() }
    fun isPinned(t: HubTitle) = keysOf(t).let { k -> pinnedTitles.any { p -> keysOf(p).any { it in k } } }
    fun togglePin(t: HubTitle) {
        val a = pinnedJson(); val k = keysOf(t)
        val out = org.json.JSONArray(); var removed = false
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val ok = setOfNotNull(o.optString("rk").ifEmpty { null }?.let { "rk:$it" }, o.optString("tmdb").ifEmpty { null }?.let { "tmdb:$it" }, o.optString("imdb").ifEmpty { null }?.let { "imdb:$it" })
            if (ok.any { it in k }) removed = true else out.put(o)
        }
        if (!removed) {
            val id = idOf(t)
            out.put(org.json.JSONObject().put("title", t.title).put("sub", t.subtitle).put("poster", t.poster ?: "")
                .put("rk", t.item?.ratingKey ?: "").put("tmdb", id?.tmdb ?: "").put("imdb", id?.imdb ?: "").put("tvdb", id?.tvdb ?: "")
                .put("show", id?.isShow == true))
        }
        prefs.edit().putString("pinned_titles", out.toString()).apply()
        notice = Ui.tr(if (removed) "Unpinned from Home." else "Pinned to Home.")
        loadPinnedTitles()
    }
    fun loadPinnedTitles() {
        viewModelScope.launch {
            val a = pinnedJson()
            pinnedTitles = io {
                val objs = (0 until a.length()).map { a.getJSONObject(it) }
                val byKey = index.byKeys(objs.mapNotNull { it.optString("rk").ifEmpty { null } }).associateBy { it.ratingKey }
                objs.map { o ->
                    val id = TraktId(o.optString("title"), o.optString("imdb").ifEmpty { null }, o.optString("tmdb").ifEmpty { null },
                        o.optString("tvdb").ifEmpty { null }, o.optBoolean("show"))
                    val m = byKey[o.optString("rk")]
                    HubTitle(o.optString("title"), o.optString("sub"), o.optString("poster").ifEmpty { null } ?: m?.let { poster(it) }, m, traktId = id)
                }
            }.getOrNull().orEmpty()
        }
    }

    /** "More like this": TMDB's recommendations for the title, shown as a full grid. */
    fun moreLike(t: HubTitle) {
        notice = Ui.tr("Finding titles like {0}…", t.title)
        viewModelScope.launch {
            val id = resolveId(t) ?: return@launch
            val list = io {
                val tmdb = id.tmdb ?: return@io emptyList()
                val k = if (id.isShow) "tv" else "movie"
                (tmdbList("/$k/$tmdb/recommendations", id.isShow, 2) + tmdbList("/$k/$tmdb/similar", id.isShow, 1)).distinctBy { it.id.tmdb }
            }.getOrNull().orEmpty()
            val found = cards(list, max = 60).filterNot { isHidden(it) }
            if (found.isEmpty()) notice = Ui.tr("No recommendations found for {0}.", t.title)
            else { notice = null; SeeAll.open = Ui.tr("More like {0}", t.title) to found }
        }
    }

    /** Adds the title to your favourites (the "Pick 3" list; 3 is only the minimum). */
    fun addToPicks(t: HubTitle) = viewModelScope.launch {
        val id = resolveId(t) ?: return@launch
        val now = Taste.seeds()
        if (now.any { (id.tmdb != null && it.tmdb == id.tmdb) || (id.imdb != null && it.imdb == id.imdb) || it.title.equals(id.title, true) }) {
            notice = Ui.tr("{0} is already one of your picks.", id.title); return@launch
        }
        saveTaste(now + Taste.Seed(id.tmdb, id.imdb, id.isShow, id.title, if (id.isShow) 0 else t.item?.year ?: 0, emptyList(), t.poster, t.item != null))
        notice = Ui.tr("Added {0} to your picks. Recommendations update now.", id.title)
    }

    /** Watched / unwatched on Plex and Trakt together. */
    fun markWatched(t: HubTitle, watched: Boolean) {
        t.item?.let { setWatched(it, watched) }
        // An episode is marked on Plex only: on Trakt the id would be the whole show.
        if (t.item?.type == "episode" || t.item?.type == "season") return
        idOf(t)?.takeIf { it.tmdb != null || it.imdb != null }?.let { id ->
            if (watched) traktDo(id, Ui.tr("Marked as watched on Trakt.")) { k, tok, i -> TraktApi.markWatched(k, tok, i) }
            else traktUnwatch(id)
        }
    }

    /** A 1-10 rating on Plex and Trakt together. */
    fun rate(t: HubTitle, n: Int) {
        t.item?.let { ratePlex(it, n) }
        if (t.item?.type == "episode" || t.item?.type == "season") return
        idOf(t)?.takeIf { it.tmdb != null || it.imdb != null }?.let { id ->
            traktDo(id, Ui.tr("Rated {0}/10 on Trakt.", n.toString())) { k, tok, i -> TraktApi.rate(k, tok, i, n) }
        }
    }

    /** A TV channel playing just this title (a show plays its episodes in order). */
    fun makeChannel(t: HubTitle) {
        val rk = (if (t.item?.type == "episode" || t.item?.type == "season") t.item.showKey else t.item?.ratingKey)
            ?: run { notice = Ui.tr("Only titles on your Plex can become a channel."); return }
        val name = t.title.substringBefore(" · ")
        MyChannels.upsert(MyChannels.Def(MyChannels.newId(), name, listOf(MyChannels.Source("plex", "/library/metadata/$rk", name)), shuffle = false))
        notice = Ui.tr("Made the channel \"{0}\" in My Channels.", name)
    }

    /** A channel that mixes this title with more like it: same genre on your Plex. */
    fun makeSmartChannel(t: HubTitle) {
        val m = t.item ?: run { notice = Ui.tr("Only titles on your Plex can become a channel."); return }
        val s = server ?: return
        viewModelScope.launch {
            val full = io { PlexApi.details(s, clientId, if (m.type == "episode" || m.type == "season") m.showKey ?: m.ratingKey!! else m.ratingKey!!) }.getOrNull() ?: m
            val name = full.title.substringBefore(" · ")
            val genre = full.genres.firstOrNull()
            val sources = buildList {
                add(MyChannels.Source("plex", "/library/metadata/${full.ratingKey}", name))
                if (genre != null && full.sectionId != null)
                    add(MyChannels.Source("plex", "/library/sections/${full.sectionId}/all?genre=" + java.net.URLEncoder.encode(genre, "UTF-8"), genre))
            }
            val ch = Ui.tr("{0} & more", name)
            MyChannels.upsert(MyChannels.Def(MyChannels.newId(), ch, sources))
            notice = Ui.tr("Made the channel \"{0}\" in My Channels.", ch)
        }
    }

    /** A smart playlist (updates itself): this title's genre, or its name. */
    fun makeSmartPlaylist(t: HubTitle) {
        val m = t.item
        val s = server
        viewModelScope.launch {
            val full = if (m != null && s != null) io { PlexApi.details(s, clientId, if (m.type == "episode" || m.type == "season") m.showKey ?: m.ratingKey!! else m.ratingKey!!) }.getOrNull() ?: m else null
            val genre = full?.genres?.firstOrNull() ?: t.facts.genres.firstOrNull()
            if (genre == null) { notice = Ui.tr("This title has no genre to build a smart playlist from."); return@launch }
            val n = runCatching { addAutoPlaylist(Ui.tr("{0} like {1}", genre, t.title.substringBefore(" · ")), "", genre, TraktAccount.token(getApplication()) != null) }.getOrDefault(0)
            notice = Ui.tr("Smart playlist made with {0} titles. It keeps itself up to date.", n.toString())
        }
    }

    private fun showKeyOf(t: HubTitle): String? = t.item?.let { if (it.type == "episode" || it.type == "season") it.showKey else it.ratingKey }
    private fun showName(t: HubTitle) = t.title.substringBefore(" · ").lowercase().trim()

    /** "NEW EPISODE" when the show's next episode aired in the last 10 days; "Airs …" for the ones still to come. */
    fun upNextBadge(t: HubTitle): String? {
        if (t.subtitle.startsWith(Ui.tr("Airs"))) return t.subtitle.substringBefore(" · ")
        val k = showKeyOf(t); val n = showName(t)
        return if (hubNewEpisodes.any { (k != null && showKeyOf(it) == k) || showName(it) == n }) Ui.tr("NEW EPISODE") else null
    }

    /**
     * Up Next: Continue Watching (Trakt playback and next episodes, Plex On Deck), shows with a new episode first,
     * new episodes of other shows you follow, then episodes airing this week (open their page, nothing to play yet).
     */
    val hubUpNext: List<HubTitle> get() {
        val cont = hubContinue
        val keys = cont.mapNotNull { showKeyOf(it) }.toSet(); val names = cont.map { showName(it) }.toSet()
        fun inCont(t: HubTitle) = (showKeyOf(t)?.let { it in keys } == true) || showName(t) in names
        val (fresh, rest) = cont.partition { upNextBadge(it) != null }
        val newOthers = hubNewEpisodes.filter { it.resume && !inCont(it) }
        val soon = hubAiringSoon.filter { a -> (fresh + rest + newOthers).none { showName(it) == showName(a) } }
        return fresh + newOthers + rest + soon
    }

    private suspend fun loadEpisodeRows(key: String, token: String) {
        val fresh = io { TraktApi.newEpisodes(key, token, 10) }.getOrNull().orEmpty()
        val freshShows = io { matchAll(fresh.map { it.id }) }.getOrNull() ?: fresh.map { null }
        hubNewEpisodes = fresh.mapIndexed { i, e ->
            val ep = episodeOnPlex(freshShows.getOrNull(i), e.season, e.episode)
            HubTitle(e.title, if (ep != null) "New · S${e.season} E${e.episode}" else "S${e.season} E${e.episode} · not on Plex yet",
                e.poster ?: freshShows.getOrNull(i)?.let { poster(it) }, ep ?: freshShows.getOrNull(i), 0f, e.overview, resume = ep != null, traktId = e.id)
        }.sortedByDescending { it.resume }   // ready to watch first
        val soon = io { TraktApi.upcomingEpisodes(key, token, 14) }.getOrNull().orEmpty()
        val soonShows = io { matchAll(soon.map { it.id }) }.getOrNull() ?: soon.map { null }
        // This week's, for the end of Up Next. Shows on Plex only, one card per show.
        val week = io { TraktApi.upcomingEpisodes(key, token, 7) }.getOrNull().orEmpty()
        val weekShows = io { matchAll(week.map { it.id }) }.getOrNull() ?: week.map { null }
        hubAiringSoon = week.mapIndexedNotNull { i, e ->
            val show = weekShows.getOrNull(i) ?: return@mapIndexedNotNull null
            HubTitle(e.title, Ui.tr("Airs") + " " + (e.badge ?: "") + " · S${e.season} E${e.episode}", e.poster ?: poster(show), show, 0f, e.overview, traktId = e.id)
        }.distinctBy { it.title }
        // My List and your own lists.
        hubMyList = cards(io { TraktApi.watchlistTitles(key, token, "shows") + TraktApi.watchlistTitles(key, token, "movies") }.getOrNull().orEmpty(), max = 40, keepWatched = true)
        val own = io { TraktApi.ownLists(key, token) }.getOrNull().orEmpty().filter { it.count > 0 }.take(4)
        hubUserLists = own.mapNotNull { l ->
            cards(io { TraktApi.listItems(key, token, l.id) }.getOrNull().orEmpty(), max = 40, keepWatched = true).takeIf { it.isNotEmpty() }
                ?.let { AiRow(l.name, Ui.tr("Your Trakt list"), it) }
        }
        hubUpcoming = soon.mapIndexed { i, e ->
            HubTitle(e.title, "${e.badge ?: ""} · S${e.season} E${e.episode}", e.poster ?: soonShows.getOrNull(i)?.let { poster(it) },
                soonShows.getOrNull(i), 0f, e.overview, traktId = e.id)
        }.distinctBy { it.title + it.subtitle }
    }

    private suspend fun loadComingSoon(@Suppress("UNUSED_PARAMETER") key: String, @Suppress("UNUSED_PARAMETER") token: String?) {
        // TMDB's theatrical calendar (US), only titles still to come.
        if (!Tmdb.configured) { hubComingSoon = emptyList(); return }
        val today = day(0)
        val list = io {
            val out = ArrayList<Pair<TraktApi.Title, String>>()
            for (page in 1..3) {
                val r = Tmdb.get("/movie/upcoming?region=US&page=$page&language=" + Tmdb.lang(), 12 * 3_600_000L).optJSONArray("results") ?: break
                for (i in 0 until r.length()) {
                    val o = r.optJSONObject(i) ?: continue
                    val date = o.optString("release_date"); if (date < today || o.optBoolean("adult")) continue
                    val poster = o.optString("poster_path").ifEmpty { null }?.let { "https://image.tmdb.org/t/p/w342$it" } ?: continue
                    out += TraktApi.Title(TraktId(o.optString("title"), null, o.optLong("id").takeIf { it > 0 }?.toString(), null, false),
                        date.take(4).toIntOrNull() ?: 0, o.optString("overview").ifEmpty { null }, poster) to date
                }
            }
            out.distinctBy { it.first.id.tmdb }.sortedBy { it.second }
        }.getOrNull().orEmpty()
        val dates = list.associate { it.first.id.tmdb to it.second }
        val fmt = java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault())
        hubComingSoon = cards(list.map { it.first }, max = 40).map { c ->
            val d = dates[c.traktId?.tmdb]?.let { runCatching { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).parse(it) }.getOrNull() }
            if (d != null) c.copy(subtitle = Ui.tr("Out") + " " + fmt.format(d)) else c
        }
    }
    var hubLoading by mutableStateOf(false)
        private set
    private var hubJob: Job? = null
    private var hubListsAt = 0L
    private var hubListsSignedIn = false
    private val leavesCache = HashMap<String, List<PlexItem>>()

    /**
     * Fills the Home tab. Continue Watching is reloaded every time; the Trakt lists at most hourly
     * (or when [force] is set, or after signing in or out of Trakt).
     */
    private var hubLoadedAt = 0L
    private var hubLoadedFor = ""

    fun loadHub(force: Boolean = false) {
        // Home re-entry and the double trigger at launch used to redo every Trakt/Plex call.
        val who = "${server?.url}|${TraktAccount.signedIn}|${libraries.size}"
        if (!force && who == hubLoadedFor && System.currentTimeMillis() - hubLoadedAt < 5 * 60_000L &&
            (hubJob?.isActive == true || hubContinue.isNotEmpty() || hubSections.isNotEmpty())) return
        hubLoadedFor = who; hubLoadedAt = System.currentTimeMillis()
        hubJob?.cancel()
        hubJob = viewModelScope.launch {
            hubLoading = true
            synchronized(leavesCache) { leavesCache.clear() }   // new episodes may have been added
            try {
                val ctx = getApplication<Application>()
                val key = traktKey()
                val signedIn = TraktAccount.signedIn && key.isNotEmpty()
                val token = if (signedIn) io { TraktAccount.token(ctx) }.getOrNull() else null

                // Continue Watching
                var cw: List<HubTitle>? = null
                if (token != null) {
                    // Trakt's own Continue Watching list; if that fails, paused titles plus Up Next built here.
                    val merged = io { TraktApi.continueWatching(key, token) }.getOrNull()
                    if (merged != null) {
                        cw = matchPlayback(merged)
                    } else {
                        val paused = io { TraktApi.playback(key, token) }.getOrNull()
                        if (paused != null) {
                            cw = matchPlayback(paused)
                            hubContinueFrom = "Trakt"
                            hubContinue = cw.orEmpty()   // show paused titles while Up Next loads
                            val pausedShows = paused.filter { it.id.isShow }.map { it.id.imdb ?: it.id.tmdb ?: it.id.tvdb ?: it.id.title }.toSet()
                            val next = io { TraktApi.upNext(key, token) }.getOrNull().orEmpty()
                                .filter { (it.id.imdb ?: it.id.tmdb ?: it.id.tvdb ?: it.id.title) !in pausedShows }
                            if (next.isNotEmpty()) cw = matchPlayback((paused + next).sortedByDescending { it.pausedAt })
                        }
                    }
                }
                // Signed in to Trakt: Trakt's list only (your Plex history is synced to it, and this app scrobbles to it).
                // Plex's On Deck only without Trakt, or when Trakt can't be reached or has nothing.
                val traktCw = cw
                val s = server
                val deck = if (s == null || !traktCw.isNullOrEmpty()) emptyList() else
                    io { PlexApi.page(s, clientId, "/library/onDeck", 0, 30).items }.getOrNull().orEmpty()
                hubContinueFrom = if (traktCw.isNullOrEmpty()) "Plex" else "Trakt"
                val traktWhen = traktCw.orEmpty().associateWith { t -> traktWhen(t) }
                val deckCards = deck.map { item ->
                    HubTitle(item.displayTitle, item.displaySubtitle.orEmpty(), poster(item), item, item.progress, item.summary, resume = true) to
                        item.lastViewedAt * 1000
                }
                // One card per movie or show: the same title in 4K and HD, on two servers, or paused twice on Trakt shows once.
                fun sameTitle(t: HubTitle): String {
                    val i = t.item
                    val show = i != null && (i.type == "episode" || i.type == "season" || i.type == "show") || t.traktId?.isShow == true
                    if (show) return "s:" + (i?.showTitle ?: t.title).lowercase().replace(symbolsRx, "")
                    return "m:" + (t.traktId?.imdb ?: i?.imdb ?: t.traktId?.tmdb ?: i?.tmdb
                        ?: (t.title.lowercase().replace(symbolsRx, "") + (i?.year ?: "")))
                }
                cw = (traktCw.orEmpty().map { it to (traktWhen[it] ?: 0L) } + deckCards)
                    .sortedByDescending { it.second }
                    .distinctBy { sameTitle(it.first) }
                    .map { it.first }
                hubContinue = cw.orEmpty()

                // Only titles in your library are shown, so Continue Watching hides the rest too.
                hubContinue = cw.orEmpty().filter { it.item != null }

                // TV calendar
                if (token != null) {
                    val start = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                    val watchlist = io { TraktApi.watchlistTitles(key, token, "shows") + TraktApi.watchlistTitles(key, token, "movies") }.getOrNull().orEmpty()
                    traktFollowed = (watchlist.map { it.id.title } + cw.orEmpty().map { it.title }).distinct()
                    io { TraktApi.trackedAiring(key, token, start, 7) }.getOrNull()?.let { airing ->
                        traktFollowed = (traktFollowed + airing.map { it.show.title }).distinct()
                        val shows = io { index.matchIn(airing.map { it.show }) }.getOrNull() ?: airing.map { null }
                        hubCalendar = airing.mapIndexedNotNull { i, a ->
                            val show = shows.getOrNull(i) ?: return@mapIndexedNotNull null
                            HubTitle(a.show.title, "${airTime(a.airsAt)} · S${a.season} E${a.episode}",
                                a.poster ?: poster(show), show, 0f, a.episodeTitle)
                        }
                    }
                } else {
                    hubCalendar = emptyList()
                    traktFollowed = emptyList()
                }
                // Plex <-> Trakt watched sync once a day.
                // The first time Plex and Trakt are both signed in, your whole Plex history goes to Trakt right away; then daily.
                if (token != null && (!prefs.getBoolean("trakt_synced_v3", false) || System.currentTimeMillis() - prefs.getLong("trakt_sync_at", 0) > 24 * 3_600_000L)) syncPlexTrakt()
                // New episodes first, then what's airing soon, then movies coming soon.
                if (token != null) loadEpisodeRows(key, token) else { hubNewEpisodes = emptyList(); hubUpcoming = emptyList() }
                if (key.isNotEmpty()) { loadTrendingRows(key); loadDynamicRows(key); loadServiceRows(key); loadComingSoon(key, token) }

                // Movies, TV Shows, 4K and Spanish sections
                val stale = System.currentTimeMillis() - hubListsAt > 60 * 60 * 1000L
                // (The Movies / TV / 4K / Español sections aren't on Home any more, so they're no longer built:
                // they cost dozens of Trakt and Plex requests at start-up and slowed everything else down.)
                if (false) {
                    buildSections(key, token)
                    hubListsAt = System.currentTimeMillis()
                    hubListsSignedIn = signedIn
                }
            } finally {
                hubLoading = false
            }
        }
    }

    private fun isSpanishLib(l: PlexLibrary) = Regex("(?i)spanish|espa[nñ]ol|latino|castellano").containsMatchIn(l.title)
    private fun is4kLib(l: PlexLibrary) = Regex("(?i)\\b4k\\b|uhd|2160").containsMatchIn(l.title)

    /** Libraries with "Spanish" (or Español, Latino) in the name. */
    val spanishLibraries: List<PlexLibrary> get() = libraries.filter { isSpanishLib(it) }

    /** Turns Trakt titles into cards for titles that are in the given libraries (the rest are hidden). */
    /** Home's Trending carousel: Trakt's trending movies and shows that are in your libraries, taking turns. */
    var hubTrending by mutableStateOf<List<HubTitle>>(emptyList())
        private set

    fun loadTrending() {
        val key = traktKey().ifEmpty { return }
        viewModelScope.launch {
            suspend fun get(kind: String): List<HubTitle> {
                val acc = ArrayList<HubTitle>()
                val show = kind == "shows"
                val list = io {
                    mdbChart(if (show) listOf("Top Watched TV Shows of the Week") else listOf("Top Watched Movies of the Week"), show) +
                        tmdbList("/trending/" + (if (show) "tv" else "movie") + "/week", show, 5)
                }.getOrNull().orEmpty()
                acc += cards(list, max = 100).filter { it.item != null }
                return acc.distinctBy { it.item?.ratingKey }.filter { it.poster != null }
            }
            val movies = get("movies")
            val shows = get("shows")
            val mixed = (0 until maxOf(movies.size, shows.size)).flatMap { i -> listOfNotNull(movies.getOrNull(i), shows.getOrNull(i)) }.take(10)
            if (mixed.isNotEmpty()) { hubTrending = mixed; CardBadges.top10 = mixed.mapNotNull { it.item?.ratingKey }.take(10).toSet() }
        }
    }

    private suspend fun cards(list: List<TraktApi.Title>, only: Collection<String>? = null, skip: Collection<String> = emptyList(),
                              avoid: Collection<String> = emptyList(), max: Int = 25, keepWatched: Boolean = false): List<HubTitle> {
        val matches = io { index.matchIn(list.map { it.id }, only, skip, avoid) }.getOrNull() ?: list.map { null }
        // Titles not on your Plex stay in the row too (Watch on… / Request / add to Trakt); only library-specific rows and Kid Mode keep to Plex.
        val showMissing = only == null && skip.isEmpty() && !Profiles.kids
        // Collection first (Settings > Trakt): titles in the user's Trakt collection lead, the rest follow.
        val owned = if (TraktAccount.signedIn && Opt.bool("trakt_collection_first", true)) io { AutoCollect.collected(getApplication()) }.getOrNull().orEmpty() else emptySet()
        return list.mapIndexedNotNull { i, t ->
            val item = matches.getOrNull(i)
            if (item == null && (!showMissing || t.poster == null)) return@mapIndexedNotNull null
            HubTitle(t.id.title, t.year.takeIf { it > 0 }?.toString().orEmpty(), item?.let { poster(it) } ?: t.poster, item, 0f, t.overview, traktId = t.id, facts = t.facts)
        }.distinctBy { it.item?.ratingKey ?: ("t:" + it.title + it.subtitle) }.let { if (keepWatched) it else dropWatched(it) }
            .sortedBy { if (it.traktId?.imdb != null && it.traktId.imdb in owned) 0 else 1 }.take(max)
    }

    private suspend fun plexCards(path: String, max: Int = 25): List<HubTitle> {
        val s = server ?: return emptyList()
        return io { PlexApi.page(s, clientId, path, 0, max).items }.getOrNull().orEmpty().map { item ->
            HubTitle(item.displayTitle, item.displaySubtitle.orEmpty(), poster(item), item, item.progress, item.summary)
        }
    }

    private suspend fun buildSections(key: String, token: String?) {
        val libs = libraries
        val spanish = libs.filter { isSpanishLib(it) }.map { it.id }
        val fourK = libs.filter { is4kLib(it) && !isSpanishLib(it) }.map { it.id }
        val types = libs.map { it.type }.toSet()
        // Each Trakt list is fetched once, then matched for every section.
        val cache = HashMap<String, List<TraktApi.Title>>()
        suspend fun fetch(name: String, block: () -> List<TraktApi.Title>): List<TraktApi.Title> =
            cache[name] ?: (io(block).getOrNull().orEmpty()).also { cache[name] = it }

        suspend fun kindSection(kind: String, title: String, libType: String): HubSection? {
            if (libType !in types) return null
            val rows = ArrayList<HubRow2>()
            if (token != null) {
                // Your Trakt collection leads (Settings > Trakt > Collection first).
                if (Opt.bool("trakt_collection_first", true))
                    rows += HubRow2("From Your Collection", cards(fetch("col$kind") { TraktApi.collection(key, token, kind).shuffled() }, skip = spanish, avoid = fourK, keepWatched = true), "Trakt", keepWatched = true)
                rows += HubRow2("Recommended for You", cards(fetch("rec$kind") { TraktApi.recommended(key, token, kind, 100) }, skip = spanish, avoid = fourK), "Trakt")
                rows += HubRow2("On Your Watchlist", cards(fetch("wl$kind") { TraktApi.watchlistTitles(key, token, kind) }, skip = spanish, avoid = fourK), "Trakt")
                rows += HubRow2("Your Favorites", cards(fetch("fav$kind") { TraktApi.favorites(key, token, kind) }, skip = spanish, avoid = fourK, keepWatched = true), "Trakt", keepWatched = true)
                rows += HubRow2("You Rated Highly", cards(fetch("rated$kind") { TraktApi.ratedHigh(key, token, kind) }, skip = spanish, avoid = fourK, keepWatched = true), "Trakt", keepWatched = true)
            }
            for (lib in libs.filter { it.type == libType && it.id !in spanish && it.id !in fourK }) {
                rows += HubRow2("Recently Added in ${lib.title}", plexCards("/library/sections/${lib.id}/all?sort=addedAt:desc"))
            }
            return HubSection(title, rows.filter { it.cards.isNotEmpty() }).takeIf { it.rows.isNotEmpty() }
        }

        val sections = ArrayList<HubSection>()
        kindSection("movies", "Movies", "movie")?.let { sections += it; hubSections = sections.toList() }
        kindSection("shows", "TV Shows", "show")?.let { sections += it; hubSections = sections.toList() }

        // 4K: libraries named 4K / UHD, plus 4K movies in your other movie libraries.
        run {
            val rows = ArrayList<HubRow2>()
            if (fourK.isNotEmpty()) {
                for (kind in listOf("movies", "shows")) {
                    val word = if (kind == "movies") "Movies" else "Shows"
                    rows += HubRow2("Trending $word in 4K", cards(fetch(kind + "trending") { tmdbList("/trending/" + (if (kind == "shows") "tv" else "movie") + "/week", kind == "shows", 5) }, only = fourK), "Trakt")
                    rows += HubRow2("Popular $word in 4K", cards(fetch(kind + "popular") { tmdbList("/" + (if (kind == "shows") "tv" else "movie") + "/popular", kind == "shows", 5) }, only = fourK), "Trakt")
                }
                for (lib in libs.filter { it.id in fourK }) {
                    rows += HubRow2("Recently Added in ${lib.title}", plexCards("/library/sections/${lib.id}/all?sort=addedAt:desc"))
                }
            }
            for (lib in libs.filter { it.type == "movie" && it.id !in fourK && it.id !in spanish }) {
                rows += HubRow2("4K Movies in ${lib.title}", plexCards("/library/sections/${lib.id}/all?type=1&resolution=4k&sort=addedAt:desc"))
            }
            HubSection("4K", rows.filter { it.cards.isNotEmpty() }).takeIf { it.rows.isNotEmpty() }?.let {
                sections += it
                hubSections = sections.toList()
            }
        }

        // Spanish: Trakt lists played from your Spanish libraries.
        if (spanish.isNotEmpty()) {
            val rows = ArrayList<HubRow2>()
            for (kind in listOf("movies", "shows")) {
                val word = if (kind == "movies") "Películas" else "Series"
                if (token != null) rows += HubRow2("Recomendadas · $word", cards(fetch("rec$kind") { TraktApi.recommended(key, token, kind, 100) }, only = spanish), "Trakt")
                rows += HubRow2("Tendencias · $word", cards(fetch(kind + "trending") { tmdbList("/trending/" + (if (kind == "shows") "tv" else "movie") + "/week", kind == "shows", 5) }, only = spanish), "Trakt")
                rows += HubRow2("Populares · $word", cards(fetch(kind + "popular") { tmdbList("/" + (if (kind == "shows") "tv" else "movie") + "/popular", kind == "shows", 5) }, only = spanish), "Trakt")
                rows += HubRow2("Más vistas esta semana · $word", cards(fetch(kind + "watched/weekly") { mdbChart(if (kind == "shows") listOf("Top Watched TV Shows of the Week") else listOf("Top Watched Movies of the Week"), kind == "shows") }, only = spanish), "Trakt")
            }
            for (lib in libs.filter { it.id in spanish }) {
                rows += HubRow2("Recién agregadas en ${lib.title}", plexCards("/library/sections/${lib.id}/all?sort=addedAt:desc"))
            }
            HubSection("Español", rows.filter { it.cards.isNotEmpty() }).takeIf { it.rows.isNotEmpty() }?.let { sections += it }
        }
        hubSections = sections.toList()
    }

    private fun airTime(iso: String): String = try {
        val inFmt = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone("UTC")
        }
        val d = inFmt.parse(iso.take(19))!!
        java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault()).format(d)
    } catch (_: Exception) {
        iso.take(10)
    }

    /** True when this title should play with Spanish audio and subtitles (it's in a Spanish library). */
    /** IMDb and TMDB numbers for subtitles: a movie's own, or an episode's show (asked from Plex when needed). */
    suspend fun externalIds(media: PlexItem): Pair<String?, String?> {
        if (media.type != "episode") {
            if (media.imdb != null || media.tmdb != null) return media.imdb to media.tmdb
        }
        val s = server ?: return media.imdb to media.tmdb
        val rk = (if (media.type == "episode") media.showKey else media.ratingKey) ?: return media.imdb to media.tmdb
        val full = io { PlexApi.page(s, clientId, "/library/metadata/$rk?includeGuids=1", 0, 1).items.firstOrNull() }.getOrNull()
        return (full?.imdb ?: media.imdb) to (full?.tmdb ?: media.tmdb)
    }

    /** Puts a downloaded movie or episode into your Trakt collection. */
    fun collectOnTrakt(media: PlexItem) {
        viewModelScope.launch {
            val (imdb, tmdb) = externalIds(media)
            val ctx = getApplication<Application>()
            if (media.type == "episode") TraktCollect.add(ctx, TraktId(media.showTitle ?: media.title, imdb, tmdb, null, true), media.season, media.index)
            else if (media.type == "movie") TraktCollect.add(ctx, TraktId(media.title, imdb, tmdb, null, false))
        }
    }

    /** Favorite shows: downloads every episode that isn't downloaded yet (new ones included). Returns a summary. */
    suspend fun runAutoDownloads(only: String? = null): String {
        val ctx = getApplication<Application>()
        var started = 0
        val lines = ArrayList<String>()
        for ((rk, title) in AutoDownloads.shows().filter { only == null || it.first == only }) {
            val eps = leaves(rk, fromServer = true).orEmpty().filter { it.season > 0 }.sortedWith(compareBy({ it.season }, { it.index }))
            var n = 0
            for (ep in eps) {
                if (Downloads.isDownloaded(ep.ratingKey)) continue
                val u = streamUrl(ep) ?: continue
                if (Downloads.start(ctx, ep.copy(showTitle = ep.showTitle ?: title), u, poster(ep)).startsWith("Downloading")) { n++; collectOnTrakt(ep.copy(showTitle = ep.showTitle ?: title)) }
            }
            started += n
            lines += "$title: ${eps.size} episodes on Plex, $n new downloads"
        }
        return if (lines.isEmpty()) "No shows set to download automatically." else lines.joinToString("\n")
    }

    /** In a library for the active language mode (e.g. "Hindi Movies", "K-Drama", "Películas Latino"). */
    fun isModeLib(item: PlexItem): Boolean {
        val lib = item.sectionId ?: return false
        return libraries.any { it.id == lib && LangMode.isModeLibrary(it.title) }
    }

    fun isSpanish(item: PlexItem): Boolean {
        val lib = item.sectionId ?: return false
        return libraries.any { it.id == lib && isSpanishLib(it) }
    }

    /** Trakt's paused movies and episodes, matched to the exact Plex movie or episode. */
    /** When each Trakt Continue Watching card was last watched (to sort it among Plex's On Deck). */
    private val playbackWhen = java.util.concurrent.ConcurrentHashMap<HubTitle, Long>()
    private fun traktWhen(t: HubTitle): Long = playbackWhen[t] ?: 0L
    private fun isoMs(s: String): Long = runCatching {
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .parse(s.take(19))?.time ?: 0L
    }.getOrDefault(0L)

    private suspend fun matchPlayback(list: List<TraktApi.Playback>): List<HubTitle> {
        val matches = io { matchAll(list.map { it.id }) }.getOrNull() ?: list.map { null }
        val s = server
        return list.mapIndexed { i, p ->
            var item = matches.getOrNull(i)
            if (p.id.isShow) {
                val showRk = item?.ratingKey
                item = if (s == null || showRk == null) null else leaves(showRk)?.firstOrNull { it.season == p.season && it.index == p.episode }
            }
            // Picked up where Trakt says you stopped, if Plex itself doesn't know.
            val pct = (p.progress / 100.0).toFloat().coerceIn(0f, 1f)
            if (item != null && item.viewOffset == 0L && item.duration > 0) {
                item = item.copy(viewOffset = (item.duration * pct).toLong())
            }
            val what = if (p.id.isShow) listOfNotNull(if (p.upNext) "Up next" else null, "S${p.season} · E${p.episode}", p.episodeTitle).joinToString(" · ") else "Movie"
            HubTitle(
                title = p.id.title,
                subtitle = if (item != null) what else "$what · not in your library",
                poster = p.poster ?: item?.let { poster(it) },
                item = item,
                progress = pct,
                resume = true,
                playbackId = p.playbackId,
                traktId = p.id,
            ).also { playbackWhen[it] = isoMs(p.pausedAt) }
        }
    }

    /** From Home: plays (resumes) a Continue Watching item. Basic items are fetched in full first. */
    fun resume(item: PlexItem) {
        if (item.playable && !item.light) {
            play(item)
            return
        }
        val s = server ?: return
        val rk = item.ratingKey ?: return
        viewModelScope.launch {
            val full = io { PlexApi.page(s, clientId, "/library/metadata/$rk", 0, 1).items.firstOrNull() }.getOrNull()
            when {
                full == null -> notice = "Couldn't load that title from Plex."
                full.playable -> play(if (full.viewOffset == 0L && item.viewOffset > 0) full.copy(viewOffset = item.viewOffset) else full)
                // A show: Plex's On Deck episode, else the next unwatched one, else the first (specials skipped).
                full.type == "show" || full.type == "season" -> {
                    val ep = nextToWatch(full.ratingKey ?: rk)
                    if (ep != null) resume(ep) else openDetail(full)
                }
                else -> openDetail(full)
            }
        }
    }

    /**
     * A show's (or season's) episode to play now. 1. Plex's own On Deck (the episode in progress, with its resume
     * point, or up next). 2. From the episode list, specials (season 0) skipped: one in progress, else the first
     * unwatched after the last watched one, else the first episode.
     */
    suspend fun nextToWatch(showOrSeason: String): PlexItem? {
        val s = server ?: return null
        io { PlexApi.onDeckOf(s, clientId, showOrSeason) }.getOrNull()?.let { return it }
        val all = io { PlexApi.page(s, clientId, "/library/metadata/$showOrSeason/allLeaves", 0, 3000).items }.getOrNull().orEmpty()
        val leaves = all.filter { it.season > 0 }.ifEmpty { all }
        leaves.firstOrNull { it.viewOffset > 0 && it.viewCount == 0 }?.let { return it }
        val lastWatched = leaves.indexOfLast { it.viewCount > 0 }
        return leaves.drop(lastWatched + 1).firstOrNull() ?: leaves.firstOrNull { it.viewCount == 0 } ?: leaves.firstOrNull()
    }

    fun goHome() {
        stack.clear()
        notice = null
    }

    fun goLibraries() {
        stack.clear()
        stack.add(PlexScreen.Libraries)
        notice = null
    }

    // ------------------------------------------------------------ Library page

    private fun libBrowsePath(lib: PlexLibrary) = "/library/sections/${lib.id}/all"

    fun openLibrary(lib: PlexLibrary) {
        notice = null
        libGen++
        libLoading = false
        libTab = LibTab.RECOMMENDED
        libHubs = emptyList()
        libCollections = emptyList()
        libGenres = emptyList()
        letters = emptyList()
        lettersLib = null
        gridUnwatched = false
        stack.add(PlexScreen.Library(lib))
        loadLibTab()
    }

    fun selectLibTab(tab: LibTab) {
        if (tab == libTab) return
        libTab = tab
        notice = null
        loadLibTab()
    }

    private fun loadLibTab() {
        val lib = (stack.lastOrNull() as? PlexScreen.Library)?.lib ?: return
        val s = server ?: return
        when (libTab) {
            LibTab.RECOMMENDED -> if (Opt.str("lib_home_style", "netflix") == "netflix") { if (libOurRows.isEmpty() || ourRowsLib != lib.id) { ourRowsLib = lib.id; loadLibraryRows(lib) } } else if (libHubs.isEmpty()) loadHubs(lib, s)
            LibTab.BROWSE -> {
                startGrid(libBrowsePath(lib), true)
                loadLetters(lib, s)
            }
            LibTab.COLLECTIONS -> if (libCollections.isEmpty()) loadCollections(lib, s)
            LibTab.CATEGORIES -> if (libGenres.isEmpty()) loadGenres(lib, s)
            LibTab.TRAKT -> loadLibTrakt(lib, libTraktMenu)
        }
    }

    // ------------------------------------------------------------ Trakt menus inside a library (only titles in that library)

    /** The Trakt menus for a Movies or TV library: id to label. Your own lists only when signed in. */
    // --- Our library home: rows mixing Trakt, IMDb ratings and your Plex (Netflix-style), not Plex's defaults ---

    /** One row on a library's home. style: poster, wide (Continue Watching) or top10. */
    data class OurRow(val title: String, val note: String?, val items: List<PlexItem>, val style: String = "poster", val seeAll: String? = null)

    var libOurRows by mutableStateOf<List<OurRow>>(emptyList())
        private set
    private var ourRowsLib: String? = null
    private var ourRowsJob: Job? = null

    fun loadLibraryRows(lib: PlexLibrary) {
        val s = server ?: return
        ourRowsJob?.cancel()
        libOurRows = emptyList()
        val ctx = getApplication<Application>()
        val movies = lib.type == "movie"
        val kind = if (movies) "movies" else "shows"
        val key = traktKey()
        val slots = java.util.concurrent.ConcurrentHashMap<Int, OurRow>()
        fun publish() { libOurRows = slots.toSortedMap().values.filter { it.items.size >= 3 } }
        fun enc(x: String) = java.net.URLEncoder.encode(x, "UTF-8")
        ourRowsJob = viewModelScope.launch {
            val jobs = ArrayList<Job>()
            fun slot(i: Int, block: suspend () -> OurRow?) { jobs += launch { runCatching { block() }.getOrNull()?.let { slots[i] = it; publish() } } }
            suspend fun plex(path: String, n: Int = 40): List<PlexItem> = io { PlexApi.page(s, clientId, path, 0, n).items }.getOrNull().orEmpty()
            // Trakt list -> only what's in this library (looks deeper until it has enough).
            suspend fun fromTrakt(fetch: (Int) -> List<TraktApi.Title>, want: Int = 20): List<PlexItem> {
                val found = ArrayList<PlexItem>()
                for (page in 1..3) {
                    val list = io { fetch(page) }.getOrNull() ?: break
                    found += cards(list, only = listOf(lib.id), max = 100, keepWatched = true).mapNotNull { it.item }
                    if (found.distinctBy { it.ratingKey }.size >= want || list.size < 100) break
                }
                return found.distinctBy { it.ratingKey }.take(want)
            }
            fun entriesToTitles(l: List<TraktEntry>) = l.map { TraktApi.Title(it.id, it.year, it.overview, it.poster, it.facts) }
            val token = if (TraktAccount.signedIn) io { TraktAccount.token(ctx) }.getOrNull() else null

            slot(0) { OurRow("Continue Watching", null, plex("/library/sections/${lib.id}/onDeck", 20), "wide") }
            if (key.isNotEmpty()) {
                slot(1) {
                    // Because you watched: Trakt's "more like this" for what you watched last here.
                    val last = plex("/library/sections/${lib.id}/all?sort=lastViewedAt:desc&includeGuids=1&viewCount%3E%3E=0", 3).firstOrNull { it.imdb != null } ?: return@slot null
                    OurRow("Because You Watched ${last.displayTitle}", "Trakt", fromTrakt({ _ -> TraktApi.related(key, kind, last.imdb!!, 100) }))
                }
                // Charts from TMDB / MDBList (Trakt only for your own rows): 5 TMDB pages in one go, matched to this library.
                val tk = if (kind == "shows") "tv" else "movie"
                fun tmdbAll(path: String): (Int) -> List<TraktApi.Title> = { p -> if (p == 1) tmdbList(path, kind == "shows", 5) else emptyList() }
                slot(3) { OurRow("Top 10 in ${lib.title} Today", "TMDB", fromTrakt(tmdbAll("/trending/$tk/day"), 10), "top10") }
                if (token != null) slot(4) { OurRow("Recommended for You", "Trakt", fromTrakt({ _ -> TraktApi.recommended(key, token, kind, 100) })) }
                slot(10) { OurRow("Popular Right Now", "TMDB", fromTrakt(tmdbAll("/$tk/popular"))) }
                slot(5) { OurRow("Most Watched This Week", "MDBList", fromTrakt({ p -> if (p == 1) mdbChart(if (kind == "shows") listOf("Top Watched TV Shows of the Week") else listOf("Top Watched Movies of the Week"), kind == "shows").ifEmpty { tmdbList("/trending/$tk/week", kind == "shows", 5) } else emptyList() })) }
                if (movies) slot(6) { OurRow("In Theaters", "TMDB", fromTrakt(tmdbAll("/movie/now_playing"), 10)) }
            }
            slot(7) { OurRow("Critically Acclaimed", "IMDb · TMDB ratings", plex("/library/sections/${lib.id}/all?sort=audienceRating:desc&audienceRating>>=7.5", 40)) }
            slot(8) { OurRow("Hidden Gems You Haven't Watched", "rated 7+", plex("/library/sections/${lib.id}/all?unwatched=1&sort=audienceRating:desc&audienceRating>>=7&X-Plex-Container-Start=40", 40).shuffled().take(25)) }
            if (key.isNotEmpty()) {
                // The season's row near the top (Holiday in December, Halloween in October...).
                DynamicRows.seasonal(movies)?.let { p ->
                    slot(2) { OurRow(p.title, "this season", fromTrakt(pickSource(kind, p) { pg -> entriesToTitles(TraktApi.browse(key, kind, p.genre, p.years, p.list, 100, p.extra, pg)) })) }
                }
                // Cycling micro-genres: a different set every visit (AutoWidget-style), so the page always feels new.
                val visit = DynamicRows.nextVisit("lib_${lib.id}")
                DynamicRows.forVisit(movies, visit, 8).forEachIndexed { i, p ->
                    slot(20 + i) { OurRow(p.title, "for you today", fromTrakt(pickSource(kind, p) { pg -> entriesToTitles(TraktApi.browse(key, kind, p.genre, p.years, p.list, 100, p.extra, pg)) })) }
                }
                // Networks: TV shows by their real network on TMDB (with_networks). Movies: MDBList's curated Originals lists.
                if (!movies) Brands.networks.forEachIndexed { i, b ->
                    slot(60 + i) { OurRow(Ui.tr("{0} Originals", b.name), "TMDB", fromTrakt({ p -> if (p == 1) tmdbList(Brands.discover(b, "sort_by=popularity.desc"), true, 5) else emptyList() })) }
                }
                else listOf("Netflix", "Apple TV+", "Amazon", "Disney+", "HBO").forEachIndexed { i, n ->
                    slot(60 + i) { OurRow(Ui.tr("{0} Movies", "$n Original"), "MDBList", fromTrakt({ p -> if (p == 1) mdbChart(listOf("$n Originals", "$n Original Movies"), false) else emptyList() })) }
                }
            }
            // Studios: TMDB's production companies (with_companies), matched to this library; Plex's studio field without a TMDB key.
            if (movies && Tmdb.configured) Brands.studios.take(10).forEachIndexed { i, b ->   // the big ten here (each reads 5 TMDB pages)
                slot(70 + i) { OurRow(Ui.tr("From {0}", b.name), "TMDB", fromTrakt({ p -> if (p == 1) tmdbList(Brands.discover(b, "sort_by=popularity.desc"), false, 5) else emptyList() })) }
            }
            else if (movies) listOf("Marvel Studios", "Pixar", "Walt Disney Pictures", "Universal Pictures", "A24").forEachIndexed { i, st ->
                slot(70 + i) { OurRow("From $st", null, plex("/library/sections/${lib.id}/all?studio=${enc(st)}&sort=year:desc", 30), seeAll = "/library/sections/${lib.id}/all?studio=${enc(st)}") }
            }
            slot(90) { OurRow("Recently Added", null, plex("/library/sections/${lib.id}/all?sort=addedAt:desc", 30), seeAll = "/library/sections/${lib.id}/all?sort=addedAt:desc") }
            jobs.joinAll()
            publish()
        }
    }

    fun libTraktMenus(lib: PlexLibrary): List<Pair<String, String>> {
        val movies = lib.type == "movie"
        val public = listOf("trending" to "Trending", "popular" to "Popular", "anticipated" to "Anticipated",
            "watched/weekly" to "Most Watched This Week",
            "collected/weekly" to "Most Collected This Week", "favorited/weekly" to "Most Favorited This Week",
            "watched/all" to "Most Watched of All Time") + (if (movies) listOf("boxoffice" to "Box Office") else emptyList())
        val mine = if (TraktAccount.signedIn) listOf("my:recommended" to "Recommended for You", "my:watchlist" to "Watchlist",
            "my:favorites" to "Favorites", "my:rated" to "Rated Highly", "my:collection" to "Collection") +
            (if (!movies) listOf("my:calendar" to "Calendar") else emptyList()) else emptyList()
        return mine.take(2) + public + mine.drop(2)
    }

    var libTraktMenu by mutableStateOf("trending")
        private set
    var libTraktItems by mutableStateOf<List<HubTitle>>(emptyList())
        private set
    var libTraktLoading by mutableStateOf(false)
        private set
    /** TV network filter for show libraries (Trakt's networks), or null for all. */
    var libTraktNetwork by mutableStateOf<String?>(null)
        private set

    /** Movie studio filter for movie libraries (from Plex's own studio info), or null for all. */
    var libTraktStudio by mutableStateOf<String?>(null)
        private set

    fun selectLibStudio(n: String?) {
        val lib = (stack.lastOrNull() as? PlexScreen.Library)?.lib ?: return
        libTraktStudio = n
        if (libTraktMenu.startsWith("my:")) libTraktMenu = "trending"
        loadLibTrakt(lib, libTraktMenu)
    }

    fun selectLibNetwork(n: String?) {
        val lib = (stack.lastOrNull() as? PlexScreen.Library)?.lib ?: return
        libTraktNetwork = n
        if (libTraktMenu.startsWith("my:")) libTraktMenu = "trending"
        loadLibTrakt(lib, libTraktMenu)
    }

    fun selectLibTrakt(menu: String) {
        val lib = (stack.lastOrNull() as? PlexScreen.Library)?.lib ?: return
        libTraktMenu = menu
        loadLibTrakt(lib, menu)
    }

    private fun loadLibTrakt(lib: PlexLibrary, menu: String) {
        val gen = libGen
        val key = traktKey()
        if (key.isEmpty()) { libTraktItems = emptyList(); notice = "Trakt isn't set up."; return }
        val kind = if (lib.type == "movie") "movies" else "shows"
        libTraktLoading = true
        libTraktItems = emptyList()
        viewModelScope.launch {
            try {
                val ctx = getApplication<Application>()
                val token = if (menu.startsWith("my:")) io { TraktAccount.token(ctx) }.getOrNull() else null
                if (menu == "my:calendar") {
                    val start = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
                    val airing = token?.let { t -> io { TraktApi.myShowsAiring(key, t, start, 14) }.getOrNull() }.orEmpty()
                    val shows = io { index.matchIn(airing.map { it.show }, listOf(lib.id)) }.getOrNull().orEmpty()
                    if (gen == libGen) libTraktItems = airing.mapIndexedNotNull { i, a ->
                        val show = shows.getOrNull(i) ?: return@mapIndexedNotNull null
                        HubTitle(a.show.title, "${airTime(a.airsAt)} · S${a.season} E${a.episode}", a.poster ?: poster(show), show, 0f, a.episodeTitle)
                    }
                    return@launch
                }
                val list: List<TraktApi.Title>? = if (!menu.startsWith("my:")) null else io {
                    when (menu) {
                        "my:recommended" -> TraktApi.recommended(key, token!!, kind, 100)
                        "my:watchlist" -> TraktApi.watchlistTitles(key, token!!, kind)
                        "my:favorites" -> TraktApi.favorites(key, token!!, kind)
                        "my:rated" -> TraktApi.ratedHigh(key, token!!, kind)
                        "my:collection" -> TraktApi.collection(key, token!!, kind)
                        else -> emptyList()
                    }
                }.getOrNull().orEmpty()
                val found = if (list != null) cards(list, only = listOf(lib.id), max = 100, keepWatched = true) else {
                    // Public lists: read pages until 60 titles are in this library (up to 6 pages), filtered by TV network if one is picked.
                    val acc = ArrayList<HubTitle>()
                    // Studio picked: the library's titles from that studio (Plex), to keep only those.
                    val studio = libTraktStudio.takeIf { lib.type == "movie" }
                    val studioKeys = studio?.let { st ->
                        val sv = server ?: return@let emptySet<String>()
                        io { PlexApi.page(sv, clientId, "/library/sections/${lib.id}/all?studio=" + java.net.URLEncoder.encode(st, "UTF-8"), 0, 5000).items }
                            .getOrNull().orEmpty().mapNotNull { it.ratingKey }.toSet()
                    }
                    for (page in 1..(if (menu == "boxoffice") 1 else if (studio != null) 10 else 6)) {
                        val pageList = io { TraktApi.publicList(key, kind, menu, 100, page, libTraktNetwork.takeIf { lib.type == "show" }) }.getOrNull() ?: break
                        acc += cards(pageList, only = listOf(lib.id), max = 100, keepWatched = true).filter { studioKeys == null || it.item?.ratingKey in studioKeys }
                        if (gen == libGen) libTraktItems = acc.distinctBy { it.item?.ratingKey }
                        if (acc.size >= 60 || pageList.size < 100) break
                    }
                    acc.distinctBy { it.item?.ratingKey }
                }
                if (gen == libGen) libTraktItems = found
            } finally {
                if (gen == libGen) libTraktLoading = false
            }
        }
    }

    private fun loadHubs(lib: PlexLibrary, s: PlexServer) {
        val gen = libGen
        libLoading = true
        viewModelScope.launch {
            val r = io { PlexApi.hubs(s, clientId, "/hubs/sections/${lib.id}?count=15") }
            if (gen != libGen) return@launch
            r.getOrNull()?.let { hubs -> libHubs = hubs.map { HomeRow(it.title, it.items, it.key) } }
            if (r.isFailure) notice = "Couldn't load recommendations."
            libLoading = false
            // Then Trakt's lists, showing only titles in this library.
            if (lib.type != "movie" && lib.type != "show") return@launch
            val key = traktKey().ifEmpty { return@launch }
            val kind = if (lib.type == "movie") "movies" else "shows"
            for ((path, label) in libTraktMenus(lib).filter { !it.first.startsWith("my:") }) {
                val found = ArrayList<PlexItem>()
                for (page in 1..(if (path == "boxoffice") 1 else 3)) {
                    val list = io { TraktApi.publicList(key, kind, path, 100, page) }.getOrNull() ?: break
                    found += cards(list, only = listOf(lib.id), max = 100, keepWatched = true).mapNotNull { it.item }
                    if (found.distinctBy { it.ratingKey }.size >= 20 || list.size < 100) break
                }
                if (gen != libGen) return@launch
                val items = found.distinctBy { it.ratingKey }.take(20)
                if (items.isNotEmpty()) libHubs = libHubs + HomeRow("$label · Trakt", items)
            }
        }
    }

    private fun loadCollections(lib: PlexLibrary, s: PlexServer) {
        val gen = libGen
        libLoading = true
        viewModelScope.launch {
            val r = io { PlexApi.page(s, clientId, "/library/sections/${lib.id}/collections", 0, 300).items }
            if (gen != libGen) return@launch
            libCollections = r.getOrNull().orEmpty()
            if (r.isFailure) notice = "Couldn't load collections."
            libLoading = false
        }
    }

    /**
     * Trakt's Client ID: the one typed in Settings, else the one built into the app
     * (assets/trakt_client_id.txt), so every device gets the Trakt menus without typing anything.
     */
    private fun traktKey(): String = TraktAccount.clientId(getApplication<Application>())

    /** Trakt lists shown as categories (when a Trakt Client ID is built in or set in Settings). */
    private fun traktTiles(lib: PlexLibrary): List<PlexGenre> {
        if (traktKey().isBlank()) return emptyList()
        val kind = if (lib.type == "show") "shows" else "movies"
        return listOf(
            PlexGenre("Trending on Trakt", "trakt://$kind/trending"),
            PlexGenre("Popular on Trakt", "trakt://$kind/popular"),
            PlexGenre("Most Watched This Week", "trakt://$kind/watched/weekly"),
        )
    }

    private var traktGridGen = -1

    /** A Trakt list as a grid: only the titles of the list that are in your library, in the list's order. */
    private fun loadTraktGrid(path: String) {
        val key = traktKey()
        val spec = path.removePrefix("trakt://")             // e.g. "movies/trending"
        val kind = spec.substringBefore('/')
        val list = spec.substringAfter('/')
        val gen = gridGen
        traktGridGen = gen
        gridLoading = true
        viewModelScope.launch {
            val r = io { TraktApi.list(key, kind, list, 200) }
            if (gen != gridGen) return@launch
            val ids = r.getOrNull()
            if (ids == null) {
                notice = "Couldn't reach Trakt. Check the Client ID in Settings and your connection."
            } else {
                val items = io { index.matchExternal(ids) }.getOrNull().orEmpty()
                gridItems.addAll(items)
                gridTotal = items.size
                gridTotalItems = items.size
                notice = if (items.isEmpty()) {
                    if (indexReady) "None of this list is in your library." else
                        "Your library list is still being saved, so matches may be missing."
                } else null
            }
            gridLoading = false
        }
    }

    private fun loadGenres(lib: PlexLibrary, s: PlexServer) {
        val gen = libGen
        libLoading = true
        viewModelScope.launch {
            val r = io { PlexApi.genres(s, clientId, lib.id) }
            if (gen != libGen) return@launch
            // Plex genres only (Trakt lists are in the library's Trakt tab); skip junk tags like ";" with no letters.
            // Real genres only, like Plezy: no junk tags (";") and no combined ones ("Action;Drama") from bad metadata.
            libGenres = r.getOrNull().orEmpty().filter { g -> g.title.any { it.isLetter() } && ';' !in g.title && '|' !in g.title }
            if (r.isFailure) notice = "Couldn't load categories."
            libLoading = false
        }
    }

    // ------------------------------------------------------------ Paged grid

    private fun gridPathFor(base: String, sortable: Boolean): String {
        if (!sortable) return base
        val sep = if (base.contains('?')) "&" else "?"
        return base + sep + "sort=${gridSort.param}" + (if (gridUnwatched) "&unwatched=1" else "")
    }

    /**
     * Starts (or keeps, if it's already showing) the paged list for [base].
     * [offset] starts the list part-way through, which the A–Z jump bar uses.
     */
    private fun startGrid(base: String, sortable: Boolean, offset: Int = 0) {
        val path = gridPathFor(base, sortable)
        gridBase = base
        gridSortable = sortable
        // Coming back from a detail page: keep the items and scroll position.
        if (path == gridPath && offset == gridOffset && (gridItems.isNotEmpty() || gridLoading)) return
        gridGen++
        gridPath = path
        gridOffset = offset
        gridItems.clear()
        gridTotal = 0
        gridLoading = false
        gridState = LazyGridState()
        loadMore()
    }

    fun openGrid(title: String, path: String) {
        notice = null
        stack.add(PlexScreen.Grid(title, path))
        startGrid(path, false)
    }

    fun setSort(sort: GridSort) {
        if (sort == gridSort) return
        gridSort = sort
        val base = gridBase ?: return
        startGrid(base, gridSortable)
    }

    fun setUnwatched(on: Boolean) {
        if (on == gridUnwatched) return
        gridUnwatched = on
        val base = gridBase ?: return
        startGrid(base, gridSortable)
    }

    /** Jump to a position in the A–Z list. The list then starts there; "#" goes back to the beginning. */
    fun jumpTo(index: Int) {
        val base = gridBase ?: return
        startGrid(base, gridSortable, index)
    }

    private fun loadLetters(lib: PlexLibrary, s: PlexServer) {
        if (lettersLib == lib.id && letters.isNotEmpty()) return
        lettersLib = lib.id
        val gen = libGen
        viewModelScope.launch {
            val r = io { PlexApi.firstCharacters(s, clientId, lib.id) }
            if (gen != libGen) return@launch
            letters = r.getOrNull().orEmpty()
        }
    }

    fun loadMore() {
        val s = server ?: return
        val key = gridPath ?: return
        if (gridLoading) return
        if (key.startsWith("trakt://")) {
            if (traktGridGen != gridGen) loadTraktGrid(key)
            return
        }
        if (gridItems.isNotEmpty() && gridOffset + gridItems.size >= gridTotal) return
        val gen = gridGen
        val start = gridOffset + gridItems.size
        gridLoading = true
        viewModelScope.launch {
            val result = io { PlexApi.page(s, clientId, key, start, PAGE_SIZE) }
            if (gen != gridGen) return@launch       // the user switched list or sort meanwhile
            val pg = result.getOrNull()
            if (pg != null) {
                gridItems.addAll(pg.items)
                gridTotal = pg.total
                gridTotalItems = pg.total
                notice = null
            } else {
                notice = "Couldn't load this list. Check your connection and try again."
            }
            gridLoading = false
        }
    }

    // ------------------------------------------------------------ Search

    fun openSearch() {
        if (screen is PlexScreen.Search) return
        searchKind = section
        searchQuery = ""
        searchResults = emptyList()
        searching = false
        searchProblem = null
        notice = null
        stack.add(PlexScreen.Search)
    }

    fun updateSearch(q: String) {
        searchQuery = q
        searchJob?.cancel()
        searchProblem = null
        val s = server
        val text = q.trim()
        if (s == null || text.length < 2) {
            searchResults = emptyList()
            searching = false
            return
        }
        runSearch(s, text, delayMs = if (indexReady) 120 else 350)    // the saved copy is quick; the server waits for a pause in typing
    }

    /** Try the same search again (after a timeout). */
    fun retrySearch() {
        val s = server ?: return
        val text = searchQuery.trim()
        if (text.length < 2) return
        searchJob?.cancel()
        searchProblem = null
        runSearch(s, text, delayMs = 0, everywhere = true)
    }

    private fun runSearch(s: PlexServer, text: String, delayMs: Long, everywhere: Boolean = false) {
        searchJob = viewModelScope.launch {
            delay(delayMs)
            searching = false
            // 1. The saved copy on this device answers straight away.
            val local = io { index.search(text) }.getOrNull().orEmpty().filter(::kindOk).distinctBy { it.ratingKey ?: it.title }
            searchResults = local
            if (PlexIndex.imdbIdIn(text) != null) {
                if (local.isEmpty() && !indexReady) searchProblem = "IMDb search works from the saved list, which is still being saved (see above)."
                return@launch
            }
            // 2. With the whole library saved, the server is only asked when the saved copy finds little
            //    (or you press Search): it also finds episodes by name. New answers go after the ones shown,
            //    so the results don't jump around while you look at them.
            if (indexReady && local.size >= 6 && !everywhere) return@launch
            delay(if (indexReady) 450 else 0)   // wait for a pause in typing before asking the server
            searching = true
            val targets: List<String?> = libraries.filter { searchKind == null || it.type == searchKind }.map { it.id }.ifEmpty { listOf(null) }
            val seen = HashSet<String>(); local.forEach { it.ratingKey?.let(seen::add) }
            val extra = ArrayList<PlexItem>()
            var failed = 0
            val lock = Any()
            fun add(items: List<PlexItem>) = synchronized(lock) {
                items.filter(::kindOk).forEach { if (it.ratingKey != null && seen.add(it.ratingKey)) extra += it }
                searchResults = local + extra
            }
            kotlinx.coroutines.coroutineScope {
                val token = prefs.getString("plex_token", null)
                if (token != null && local.size < 6) launch {
                    val ids = io { PlexApi.discoverSearch(token, clientId, text) }.getOrNull()
                    if (ids != null) add(io { index.byIds(ids.imdb, ids.guids) }.getOrNull().orEmpty())
                }
                targets.forEach { id ->
                    launch {
                        val r = io { PlexApi.search(s, clientId, text, id) }
                        if (r.isSuccess) add(r.getOrThrow()) else synchronized(lock) { failed++ }
                    }
                }
            }
            searching = false
            if (failed > 0 && (searchResults.isEmpty() || !indexReady)) {
                searchProblem = if (failed == targets.size) "The server didn't answer in time."
                else "$failed of ${targets.size} libraries didn't answer in time, so results may be missing."
            }
        }
    }

    /** Search key on the keyboard: also ask the server (finds episodes by name). */
    fun searchEverywhere() {
        val s = server ?: return
        val text = searchQuery.trim()
        if (text.length < 2) return
        searchJob?.cancel(); searchProblem = null
        runSearch(s, text, delayMs = 0, everywhere = true)
    }

    // ------------------------------------------------------------ On-device title list

    /**
     * Saves every title of every library on the device, one page at a time (the same paged requests
     * Browse uses). Runs once in the background; later runs only redo a library when its size changed
     * or it is more than a day old.
     */
    /** Plex account token (what the TV Hub server checks with plex.tv). */
    fun plexAccountToken(): String? = prefs.getString("plex_account_token", null) ?: prefs.getString("plex_token", null)

    private suspend fun loadCatalogFromServer(libs: List<PlexLibrary>): Boolean {
        val s = server ?: return false
        val token = plexAccountToken() ?: return false
        indexStatus = "Getting your library from the TV Hub server…"
        val all = io { HubServer.catalog(token) }.getOrNull() ?: run { indexStatus = "TV Hub server not reachable: reading Plex instead…"; return false }
        val mine = libs.map { it.id }.toSet()
        val items = all.filter { it.lib in mine }
        if (items.isEmpty()) return false
        val stamp = System.currentTimeMillis()
        io {
            index.clear(); index.setMeta("server", serverKey(s))
            items.groupBy { it.lib }.forEach { (lib, l) -> index.upsert(lib, l.map { it.item }, stamp); index.setMeta("synced_$lib", stamp.toString()) }
        }
        HubServer.langsByKey = items.filter { it.langs.isNotEmpty() }.associate { (it.item.ratingKey ?: "") to it.langs }
        HubServer.newest = items.filter { it.langs.isNotEmpty() }.sortedByDescending { it.added }.take(3000).map { it.item to it.langs }
        catalogStudios = items.associate { (it.item.ratingKey ?: "") to (it.studio ?: "") }
        indexReady = true
        indexStatus = "Library ready · %,d titles from your TV Hub server".format(items.size)
        loadTrending()
        loadHub(force = true)
        overlayWatched(libs)
        return true
    }

    /** Studio / network per title from the server catalog (for "only PBS" and studio playlists without asking Plex). */
    var catalogStudios: Map<String, String> = emptyMap()
        private set

    /** The catalog is the same for everyone: mark what this person has watched (their own Plex account). */
    private suspend fun overlayWatched(libs: List<PlexLibrary>) {
        val s = server ?: return
        for (lib in libs.filter { it.type == "movie" || it.type == "show" }) {
            var start = 0
            val unwatched = HashMap<String, PlexItem>()
            while (true) {
                val page = io { PlexApi.page(s, clientId, "/library/sections/${lib.id}/all?unwatched=1", start, 1000) }.getOrNull() ?: break
                page.items.forEach { it.ratingKey?.let { rk -> unwatched[rk] = it } }
                start += page.items.size
                if (page.items.isEmpty() || start >= page.total) break
            }
            io { index.markWatched(lib.id, unwatched) }
        }
    }

    private var indexRetries = 0
    private var lastIndexError: String? = null

    private fun startIndexing(s: PlexServer, libs: List<PlexLibrary>) {
        indexJob?.cancel()
        indexJob = viewModelScope.launch {
            // Your TV Hub server's catalog: one download instead of reading every library.
            if (HubServer.configured && loadCatalogFromServer(libs)) return@launch
            if (io { index.getMeta("server") }.getOrNull() != serverKey(s)) {   // another server or Plex account: start over
                io { index.clear(); index.setMeta("server", serverKey(s)) }
            }
            // The list saved last time answers right away while the changes are fetched.
            if ((io { index.count() }.getOrNull() ?: 0) > 0) indexReady = true
            var allDone = true
            for (lib in libs) {
                val total = io { PlexApi.page(s, clientId, "/library/sections/${lib.id}/all", 0, 1).total }
                    .getOrNull()
                if (total == null) {
                    allDone = false
                    continue
                }
                val have = io { index.count(lib.id) }.getOrNull() ?: 0
                val last = io { index.getMeta("synced_${lib.id}") }.getOrNull()?.toLongOrNull() ?: 0L
                // Saved before: only what was added or changed since (and what was watched since), like the Plex apps.
                // The full read below only happens the first time, or when titles were removed while TV Hub was closed.
                // (A count that's a little off, say a title Plex sends oddly, doesn't force a full read more than once a week.)
                val fullAt = io { index.getMeta("full_${lib.id}") }.getOrNull()?.toLongOrNull() ?: 0L
                if (have > 0 && last > 0 && syncChanges(s, lib.id, last) &&
                    ((io { index.count(lib.id) }.getOrNull() ?: 0) == total || System.currentTimeMillis() - fullAt < 7L * 86_400_000)) continue

                val stamp = System.currentTimeMillis()
                var start = 0
                var ok = true
                while (start < total) {
                    indexStatus = "Saving ${lib.title} for fast search… " +
                        "%,d / %,d".format(start, total)
                    var page = io {
                        PlexApi.page(s, clientId, "/library/sections/${lib.id}/all?sort=titleSort&includeGuids=1$LIGHT", start, 1000, kidsFilter = false)
                    }
                    if (page.isFailure) {          // one retry
                        delay(3_000)
                        page = io {
                            PlexApi.page(s, clientId, "/library/sections/${lib.id}/all?sort=titleSort&includeGuids=1$LIGHT", start, 1000, kidsFilter = false)
                        }
                    }
                    val items = page.getOrNull()?.items
                    if (items == null || items.isEmpty()) {
                        ok = false
                        lastIndexError = "${lib.title}: " + (page.exceptionOrNull()?.message ?: "the server sent nothing at %,d".format(start))
                        break
                    }
                    io { index.upsert(lib.id, items, stamp) }
                    start += items.size
                    delay(50)                      // be gentle with the server
                }
                if (ok) {
                    io {
                        index.deleteOlder(lib.id, stamp)
                        index.setMeta("synced_${lib.id}", stamp.toString())
                        index.setMeta("full_${lib.id}", stamp.toString())
                    }
                } else {
                    allDone = false
                }
            }
            val saved = io { index.count() }.getOrNull() ?: 0
            indexReady = allDone && saved > 0
            loadTrending()
            loadHub(force = true)
            indexStatus = if (indexReady) {
                "Fast search ready · %,d titles (saved on this device; only changes are fetched)".format(saved)
            } else if (saved > 0) {
                "Saved %,d titles so far. Trying the rest again in a minute…".format(saved) + (lastIndexError?.let { "\nStopped at $it" } ?: "")
            } else {
                null
            }
            // Some libraries didn't finish (the server was slow or busy): try them again shortly, not only next launch.
            if (!allDone && indexRetries < 5) {
                indexRetries++
                delay(60_000)
                startIndexing(s, libs)
            }
        }
    }

    /** Instant search of the saved copy of your libraries (used by Home's search). */
    suspend fun quickSearch(q: String): List<PlexItem> = io { index.search(q, 40) }.getOrNull().orEmpty()

    /** Search results come from the saved copy; [open] fetches the full item before showing it. */
    fun openSearchResult(item: PlexItem) = open(item)

    // ------------------------------------------------------------ Opening items and detail page

    /** Collections open as a list of their items; everything else opens its detail page. */
    fun open(item: PlexItem) {
        when {
            item.type == "collection" -> {
                val rk = item.ratingKey ?: return
                openGrid(item.title, "/library/collections/$rk/children")
            }
            item.light -> openFromSavedCopy(item)
            else -> openDetail(item)
        }
    }

    /** Items from search and Trakt rows come from the saved copy (basic details only): fetch the full item first. */
    private fun openFromSavedCopy(item: PlexItem) {
        val s = server
        val rk = item.ratingKey
        if (s == null || rk == null) {
            openDetail(item.copy(light = false))
            return
        }
        viewModelScope.launch {
            val full = io { PlexApi.page(s, clientId, "/library/metadata/$rk", 0, 1).items.firstOrNull() }.getOrNull()
            openDetail(full ?: item.copy(light = false))
        }
    }

    // --- Trakt on the detail page ---

    /** Trakt rating, whether it's on your watchlist, and similar titles you have. */
    data class DetailTrakt(val id: TraktId, val rating: TraktApi.Rating?, val related: List<HubTitle>)

    var detailTrakt by mutableStateOf<DetailTrakt?>(null)
        private set
    /** The open title's story in the viewer's language (Spanish app, language modes), from Trakt; null = Plex's own. */
    var detailOverview by mutableStateOf<String?>(null)
        private set
    private var overviewFor: String? = null
    var onWatchlist by mutableStateOf<Boolean?>(null)
        private set
    private var watchlistKeys: Set<String>? = null
    /** In your Trakt collection? (Shows in it feed the Calendar.) */
    var inCollection by mutableStateOf<Boolean?>(null)
        private set
    private var collectionKeys: Set<String>? = null

    fun toggleCollection() {
        val add = inCollection != true
        val was = inCollection; val wasKeys = collectionKeys
        if (!traktAction(if (add) "Added to your Trakt collection." else "Removed from your Trakt collection.",
                undo = { inCollection = was; collectionKeys = wasKeys }) { k, t, id ->
            TraktApi.setCollection(k, t, id, add)
        }) return
        inCollection = add
        collectionKeys = collectionKeys?.let { keys -> detailTrakt?.id?.imdb?.let { if (add) keys + it else keys - it } ?: keys }
    }


    private fun loadDetailTrakt(item: PlexItem) {
        detailTrakt = null
        detailOverview = null
        overviewFor = item.ratingKey
        onWatchlist = null
        inCollection = null
        if (item.type != "movie" && item.type != "show") return
        val s = server ?: return
        val key = traktKey()
        if (key.isEmpty()) return
        val rk = item.ratingKey ?: return
        viewModelScope.launch {
            val full = io { PlexApi.page(s, clientId, "/library/metadata/$rk?includeGuids=1", 0, 1).items.firstOrNull() }.getOrNull() ?: return@launch
            val imdb = full.imdb ?: return@launch
            val isShow = item.type == "show"
            val kind = if (isShow) "shows" else "movies"
            LangMode.storyLang?.let { lang ->
                launch {
                    val story = io { TraktApi.overviewIn(key, kind, imdb, lang) }.getOrNull()
                    if (story != null && overviewFor == rk) detailOverview = story
                }
            }
            val id = TraktId(item.title, imdb, full.tmdb, full.tvdb, isShow)
            // Every write checks the page is still this title: opening another one quickly must not get this one's
            // Trakt data (and then rate or add the wrong title).
            val rating = io { TraktApi.rating(key, kind, imdb) }.getOrNull()
            if (overviewFor != rk) return@launch
            detailTrakt = DetailTrakt(id, rating, emptyList())
            val related = io { TraktApi.related(key, kind, imdb, 40) }.getOrNull().orEmpty()
            if (overviewFor != rk) return@launch
            detailTrakt = DetailTrakt(id, rating, cards(related, max = 20).filter { it.item?.ratingKey != rk })
            if (TraktAccount.signedIn) {
                val ctx = getApplication<Application>()
                val keys = watchlistKeys ?: io {
                    val t = TraktAccount.token(ctx) ?: return@io null
                    TraktApi.watchlistKeys(key, t)
                }.getOrNull()?.also { watchlistKeys = it }
                if (overviewFor != rk) return@launch
                onWatchlist = keys?.contains(imdb)
                val coll = collectionKeys ?: io {
                    val t = TraktAccount.token(ctx) ?: return@io null
                    TraktApi.collectionKeys(key, t)
                }.getOrNull()?.also { collectionKeys = it }
                if (overviewFor != rk) return@launch
                inCollection = coll?.contains(imdb)
            }
        }
    }

    /** False when there's no Trakt title to act on. [undo] puts the button back if Trakt says no. */
    private fun traktAction(done: String, undo: () -> Unit = {}, block: (String, String, TraktId) -> Unit): Boolean {
        val id = detailTrakt?.id ?: return false
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val r = io {
                val t = TraktAccount.token(ctx) ?: throw IllegalStateException("Sign in to Trakt in Settings.")
                block(traktKey(), t, id)
            }
            notice = if (r.isSuccess) done else "Trakt: ${r.exceptionOrNull()?.message}"
            if (r.isFailure) undo()
        }
        return true
    }

    fun toggleWatchlist() {
        val add = onWatchlist != true
        val was = onWatchlist
        if (!traktAction(if (add) "Added to your Trakt watchlist." else "Removed from your Trakt watchlist.", undo = { onWatchlist = was }) { k, t, id ->
            TraktApi.setWatchlist(k, t, id, add)
        }) return
        onWatchlist = add
        watchlistKeys = null
    }

    fun traktFavorite() { traktAction("Added to your Trakt favorites.") { k, t, id -> TraktApi.setFavorite(k, t, id, true) } }
    fun traktMarkWatched() { traktAction("Marked as watched on Trakt.") { k, t, id -> TraktApi.markWatched(k, t, id) } }
    fun traktRate(r: Int) { traktAction(if (r == 0) "Rating removed on Trakt." else "Rated $r/10 on Trakt.") { k, t, id -> TraktApi.rate(k, t, id, r) } }

    fun openDetail(item: PlexItem) {
        stack.add(PlexScreen.Detail(item))
        notice = null
        loadDetail(item)
        loadDetailTrakt(item)
        loadDetailExtras(item)
    }

    // ------------------------------------------------------------ Detail extras (cast, ratings, trailers, related)

    /** The full item (cast, genres, ratings, logo) for the open detail page. */
    var detailFull by mutableStateOf<PlexItem?>(null)
        private set
    var detailExtras by mutableStateOf<List<PlexItem>>(emptyList())
        private set
    var detailRelated by mutableStateOf<List<PlexHub>>(emptyList())
        private set
    var actorRow by mutableStateOf<Pair<String, List<PlexItem>>?>(null)
        private set
    var onPlexWatchlist by mutableStateOf<Boolean?>(null)
        private set
    /** Reviews and behind-the-scenes clips from YouTube for the open title page. */
    var detailClips by mutableStateOf<List<TubeClips.Clip>>(emptyList())
        private set

    private fun loadDetailClips(item: PlexItem) {
        detailClips = emptyList()
        if (Profiles.kids) return
        val rk = item.ratingKey
        val show = item.type != "movie"
        val title = (if (item.type == "episode" || item.type == "season") item.showTitle ?: item.title else item.title)
        val year = if (item.type == "movie" || item.type == "show") item.year else 0
        viewModelScope.launch {
            val clips = io { TubeClips.forTitle(title, year, show) }.getOrNull().orEmpty()
            if ((screen as? PlexScreen.Detail)?.item?.ratingKey == rk) detailClips = clips
        }
    }

    private fun loadDetailExtras(item: PlexItem) {
        loadDetailClips(item)
        detailFull = null; detailExtras = emptyList(); detailRelated = emptyList(); actorRow = null; onPlexWatchlist = null
        val s = server ?: return
        val rk = item.ratingKey ?: return
        viewModelScope.launch {
            val full = io { PlexApi.details(s, clientId, rk) }.getOrNull() ?: return@launch
            if ((screen as? PlexScreen.Detail)?.item?.ratingKey != rk) return@launch
            detailFull = full
            // MDBList (Settings > Services): more ratings when the server's agent has few.
            val imdb = full.imdb
            if (imdb != null && MdbList.key.isNotEmpty()) {
                io { MdbList.ratings(imdb) }.getOrNull()?.let { extra ->
                    detailFull = full.copy(ratings = (full.ratings + extra).distinctBy { it.source })
                }
            }
            detailExtras = io { PlexApi.extras(s, clientId, rk) }.getOrNull().orEmpty()
            detailRelated = io { PlexApi.related(s, clientId, rk) }.getOrNull().orEmpty()
            full.guid?.let { g -> onPlexWatchlist = plexWatchlist.any { it.guid == g } }
            val actor = full.cast.firstOrNull { it.id.isNotEmpty() }
            val sec = full.sectionId ?: item.sectionId
            if (actor != null && sec != null) {
                val titles = io { PlexApi.byActor(s, clientId, sec, actor.id) }.getOrNull().orEmpty().filter { it.ratingKey != rk }
                if (titles.isNotEmpty()) actorRow = actor.name to titles
            }
        }
    }

    /** Opens the titles of an actor (from the Cast row). */
    fun openActor(p: PlexPerson, sectionId: String?) {
        val sec = sectionId ?: return
        openGrid("More with ${p.name}", "/library/sections/$sec/all?actor=${p.id}&sort=year:desc")
    }

    fun setWatched(item: PlexItem, watched: Boolean) {
        val s = server ?: return
        val rk = item.ratingKey ?: return
        viewModelScope.launch {
            val ok = io { PlexApi.setWatched(s, clientId, rk, watched) }.isSuccess
            notice = if (!ok) "Couldn't update Plex." else if (watched) "Marked as watched" else "Marked as unwatched"
            if (ok) {
                refreshHome()
                val fresh = io { PlexApi.details(s, clientId, rk) }.getOrNull()
                if (fresh != null && (screen as? PlexScreen.Detail)?.item?.ratingKey == rk) {
                    stack[stack.lastIndex] = PlexScreen.Detail(fresh); detailFull = fresh
                }
                (screen as? PlexScreen.Detail)?.item?.let { cur -> if (cur.ratingKey != rk) refreshDetail() }
            }
        }
    }

    fun ratePlex(item: PlexItem, stars10: Int) {
        val s = server ?: return
        val rk = item.ratingKey ?: return
        viewModelScope.launch {
            notice = if (io { PlexApi.rate(s, clientId, rk, stars10) }.isSuccess) (if (stars10 > 0) "Rated $stars10/10" else "Rating cleared") else "Couldn't rate."
            detailFull = detailFull?.copy(userRating = stars10.toDouble())
        }
    }

    // ------------------------------------------------------------ Plex Watchlist

    var plexWatchlist by mutableStateOf<List<PlexItem>>(emptyList())
        private set

    fun loadPlexWatchlist() {
        val token = prefs.getString("plex_token", null) ?: return
        viewModelScope.launch { io { PlexApi.watchlist(token, clientId) }.getOrNull()?.let { plexWatchlist = it } }
    }

    /** A watchlist title in your libraries (matched by Plex's id, or title and year). */
    suspend fun findInLibrary(w: PlexItem): PlexItem? = io {
        index.search(w.title, 15).firstOrNull { (w.guid != null && it.guid == w.guid) || (it.title.equals(w.title, true) && (w.year == 0 || it.year == w.year)) }
    }.getOrNull()

    fun togglePlexWatchlist(item: PlexItem) {
        val token = prefs.getString("plex_token", null) ?: return
        val g = (detailFull ?: item).guid ?: run { notice = "This title can't be added to the Plex Watchlist."; return }
        val on = onPlexWatchlist != true
        viewModelScope.launch {
            if (io { PlexApi.setWatchlist(token, clientId, g, on) }.isSuccess) {
                onPlexWatchlist = on
                notice = if (on) "Added to your Plex Watchlist" else "Removed from your Plex Watchlist"
                loadPlexWatchlist()
            } else notice = "Couldn't update the Watchlist."
        }
    }

    // ------------------------------------------------------------ Libraries: order, hide, maintenance

    var allLibraries by mutableStateOf<List<PlexLibrary>>(emptyList())
        private set

    private fun applyLibraryPrefs() {
        Opt.init(getApplication())
        val hidden = Opt.set("plex_hidden_libs")
        val order = Opt.str("plex_lib_order", "").split(",").filter { it.isNotEmpty() }
        libraries = allLibraries.filter { it.id !in hidden }.sortedBy { l -> order.indexOf(l.id).let { if (it < 0) Int.MAX_VALUE else it } }
            .let { l -> if (LangMode.on) l.sortedBy { if (LangMode.isModeLibrary(it.title)) 0 else 1 } else l }   // Spanish mode: Spanish libraries first
    }

    fun libraryHidden(l: PlexLibrary) = l.id in Opt.set("plex_hidden_libs")

    fun toggleLibraryHidden(l: PlexLibrary) {
        val h = Opt.set("plex_hidden_libs")
        Opt.set("plex_hidden_libs", if (l.id in h) h - l.id else h + l.id)
        applyLibraryPrefs()
    }

    /** All libraries in your order (hidden ones too), for Manage Libraries. */
    val orderedLibraries: List<PlexLibrary> get() {
        val order = Opt.str("plex_lib_order", "").split(",").filter { it.isNotEmpty() }
        return allLibraries.sortedBy { l -> order.indexOf(l.id).let { if (it < 0) Int.MAX_VALUE else it } }
    }

    fun moveLibrary(l: PlexLibrary, by: Int) {
        val list = orderedLibraries.toMutableList()
        val i = list.indexOfFirst { it.id == l.id }
        val j = (i + by).coerceIn(0, list.lastIndex)
        if (i < 0 || i == j) return
        list.add(j, list.removeAt(i))
        Opt.set("plex_lib_order", list.joinToString(",") { it.id })
        applyLibraryPrefs()
    }

    fun libraryAction(l: PlexLibrary, action: String) {
        val s = server ?: return
        viewModelScope.launch {
            notice = if (io { PlexApi.libraryAction(s, clientId, l.id, action) }.isSuccess)
                "${l.title}: " + when (action) { "scan" -> "scanning files"; "refresh" -> "refreshing metadata"; "analyze" -> "analyzing"; else -> "trash emptied" }
            else "Couldn't do that (only the server's owner can)."
        }
    }

    // ------------------------------------------------------------ Plex Home profiles

    var homeUsers by mutableStateOf<List<PlexHomeUser>>(emptyList())
        private set
    val activeProfile: String? get() = prefs.getString("plex_profile", null)

    fun loadHomeUsers() {
        val token = prefs.getString("plex_account_token", null) ?: prefs.getString("plex_token", null) ?: return
        viewModelScope.launch {
            io { PlexApi.homeUsers(token, clientId) }.getOrNull()?.let { homeUsers = it }
        }
    }

    /** Switches profile (Plex Home user). [onDone] gets null on success or the problem. */
    fun switchProfile(u: PlexHomeUser, pin: String?, onDone: (String?) -> Unit) {
        val account = prefs.getString("plex_account_token", null) ?: prefs.getString("plex_token", null) ?: return
        viewModelScope.launch {
            val r = io { PlexApi.switchUser(account, clientId, u.uuid, pin) }
            val token = r.getOrNull()
            if (token == null) { onDone(if (u.protected) "Wrong PIN, or Plex couldn't switch." else (r.exceptionOrNull()?.message ?: "Couldn't switch.")); return@launch }
            prefs.edit().putString("plex_account_token", account).putString("plex_token", token).putString("plex_profile", u.title).apply()
            stack.clear()
            connect(token)
            onDone(null)
        }
    }

    private fun loadDetail(item: PlexItem) {
        seasons = emptyList()
        episodes = emptyList()
        selectedSeason = null
        val s = server ?: return
        val rk = item.ratingKey ?: return
        if (item.type != "show" && item.type != "season") return
        val gen = ++detailGen
        detailLoading = true
        viewModelScope.launch {
            if (item.type == "show") {
                val all = io { PlexApi.children(s, clientId, rk) }.getOrNull().orEmpty()
                    .filter { it.type == "season" }
                if (gen != detailGen) return@launch
                seasons = all
                val first = all.firstOrNull { it.index > 0 && !it.watched }
                    ?: all.firstOrNull { it.index > 0 }
                    ?: all.firstOrNull()
                selectedSeason = first
                val seasonKey = first?.ratingKey
                if (seasonKey != null) {
                    val eps = io { PlexApi.children(s, clientId, seasonKey) }.getOrNull().orEmpty()
                    if (gen != detailGen) return@launch
                    episodes = eps
                }
            } else {
                val eps = io { PlexApi.children(s, clientId, rk) }.getOrNull().orEmpty()
                if (gen != detailGen) return@launch
                episodes = eps
            }
            detailLoading = false
        }
    }

    fun selectSeason(season: PlexItem) {
        val s = server ?: return
        val rk = season.ratingKey ?: return
        selectedSeason = season
        episodes = emptyList()
        val gen = ++detailGen
        detailLoading = true
        viewModelScope.launch {
            val eps = io { PlexApi.children(s, clientId, rk) }.getOrNull().orEmpty()
            if (gen != detailGen) return@launch
            episodes = eps
            detailLoading = false
        }
    }

    /** After playback, refresh watch progress on the page the user returns to. */
    private fun refreshDetail() {
        val s = server ?: return
        val scr = screen as? PlexScreen.Detail ?: return
        val current = scr.item
        viewModelScope.launch {
            if (current.playable) {
                val rk = current.ratingKey ?: return@launch
                val fresh = io { PlexApi.page(s, clientId, "/library/metadata/$rk", 0, 1).items.firstOrNull() }.getOrNull()
                if (fresh != null && (screen as? PlexScreen.Detail)?.item?.ratingKey == rk) {   // still the same title
                    stack[stack.lastIndex] = PlexScreen.Detail(fresh)
                }
            } else {
                val parent = if (current.type == "season") current else selectedSeason
                val parentKey = parent?.ratingKey
                if (parentKey != null) {
                    io { PlexApi.children(s, clientId, parentKey) }.getOrNull()?.let {
                        if ((screen as? PlexScreen.Detail)?.item === current) episodes = it
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ Playback and back

    fun play(item: PlexItem) {
        AutoChannels.played(item)
        Kids.logWatch("Plex: " + item.displayTitle + (if (item.type == "episode") " S${item.season} E${item.index}" else ""))
        if (!item.playable) return
        val s = server
        val rk = item.ratingKey
        if (s == null || rk == null) {
            playing = item
            return
        }
        // Lists leave out subtitle files, intro markers and the library; fetch the full item first.
        viewModelScope.launch {
            val full = io { PlexApi.page(s, clientId, "/library/metadata/$rk?includeMarkers=1&includeChapters=1", 0, 1).items.firstOrNull() }.getOrNull()
            if (ExternalPlayer.on) {
                val it = if (full?.playable == true) full else item
                streamUrl(it)?.let { u ->
                    ExternalPlayer.toastIf(getApplication(), ExternalPlayer.play(getApplication(), android.net.Uri.parse(u), it.displayTitle, item.viewOffset))
                    return@launch
                }
            }
            playing = if (full?.playable == true) full.copy(viewOffset = item.viewOffset) else item
        }
    }

    fun showNotice(text: String) { notice = text }

    /**
     * Plex as a catch-up source: the guide programme (show + season/episode, or a movie) in your library.
     * Plays the episode or movie; opens the show when the exact episode isn't there. False when it isn't in Plex.
     */
    /** 🎲 Surprise me: a random unwatched movie or show from the saved library, rated 7+ when there are some. */
    suspend fun surprise(): PlexItem? {
        val pool = io { index.sample(false, 80) }.getOrNull().orEmpty()
        return (pool.filter { it.rating >= 7.0 }.ifEmpty { pool }).randomOrNull()
            ?: run { notice = "Nothing unwatched in your Plex library yet."; null }
    }

    /** Every episode of a show (for the "Previously on" recap). */
    suspend fun leavesOf(showKey: String): List<PlexItem> {
        val s = server ?: return emptyList()
        return io { PlexApi.page(s, clientId, "/library/metadata/$showKey/allLeaves", 0, 3000).items }.getOrNull().orEmpty()
    }

    suspend fun playProgramme(p: Programme): Boolean {
        val s = server ?: return false
        fun norm(t: String) = t.lowercase().replace(parenOrSymbolRx, "")
        val title = norm(p.title.substringBefore(" - ").substringBefore(": S").trim())
        if (title.isEmpty()) return false
        fun same(t: String) = norm(t).let { it == title || (title.length >= 5 && (it.startsWith(title) || title.startsWith(it) && it.length >= 5)) }
        // Your saved library copy first, then the server's own search.
        var hits = quickSearch(p.title).filter { same(it.title) }
        if (hits.none { it.type == "show" || it.type == "movie" }) {
            hits = io { PlexApi.search(s, clientId, p.title) }.getOrNull().orEmpty().filter { same(it.title) || same(it.showTitle.orEmpty()) }
                .map { if (it.type == "episode" && it.showKey != null) it.copy(type = "show", ratingKey = it.showKey, title = it.showTitle ?: it.title) else it }
        }
        val show = hits.firstOrNull { it.type == "show" }
        val movie = hits.filter { it.type == "movie" }.let { m -> m.firstOrNull { p.year > 0 && it.year == p.year } ?: m.firstOrNull() }
        if (show != null && (p.season > 0 || p.subTitle.isNotEmpty() || movie == null)) {
            val rk = show.ratingKey ?: return false
            val leaves = io { PlexApi.page(s, clientId, "/library/metadata/$rk/allLeaves", 0, 3000).items }.getOrNull().orEmpty()
            // 1. Season and episode from the guide.
            var ep = leaves.firstOrNull { p.season > 0 && it.season == p.season && it.index == p.episode }
            // 2. The episode's name.
            if (ep == null && p.subTitle.isNotEmpty()) ep = leaves.firstOrNull { norm(it.title) == norm(p.subTitle) }
            // 3. The guide's description against each episode's summary (most shared words).
            if (ep == null && p.desc.length > 30) {
                fun words(t: String) = t.lowercase().split(symbolsRx).filter { it.length >= 4 }.toSet()
                val want = words(p.desc)
                ep = leaves.map { it to words(it.summary.orEmpty()) }.filter { it.second.isNotEmpty() }
                    .map { (e, w) -> e to (want.intersect(w).size.toDouble() / minOf(want.size, w.size).coerceAtLeast(1)) }
                    .filter { it.second >= 0.35 }.maxByOrNull { it.second }?.first
            }
            if (ep != null) { play(ep.copy(viewOffset = 0)); return true }
            open(show)
            notice = "The guide doesn't say which episode of ${show.title} this was. Pick it here."
            return true
        }
        if (movie != null) { resume(movie.copy(viewOffset = 0)); return true }
        return false
    }

    /** A Plex title cast from a phone. Returns false when this server doesn't have it. */
    suspend fun playByKey(ratingKey: String, startMs: Long): Boolean {
        val s = server ?: return false
        val item = io { PlexApi.page(s, clientId, "/library/metadata/$ratingKey", 0, 1).items.firstOrNull() }.getOrNull() ?: return false
        if (!item.playable) { openDetail(item); return true }
        play(item.copy(viewOffset = startMs))
        return true
    }

    fun subtitleUrl(sub: PlexSubtitle): String? = server?.let { PlexApi.subtitleUrl(it, sub.key) }

    /**
     * A title for "Hey Google, play …": one whose name is exactly what was said, from the saved copy of your
     * libraries (or the only match). Null when it's unclear, so the search opens instead of a wrong guess playing.
     */
    suspend fun voiceFind(q: String): PlexItem? {
        val hits = io { index.search(q, 40) }.getOrNull().orEmpty()
            .filter { it.type == "movie" || it.type == "show" || it.type == "episode" }
            .filter { !Profiles.kids || Kids.safe(it) }
        fun n(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val want = n(q)
        return hits.filter { n(it.title) == want }.let { same -> same.firstOrNull { it.type != "episode" } ?: same.firstOrNull() }
            ?: hits.singleOrNull()
    }

    /** Movies and episodes play from where you left off; a show opens its page. */
    fun voicePlay(item: PlexItem) { if (item.type == "show") open(item) else resume(item) }

    /** The next episode after [ep] (for auto-play), or null. */
    suspend fun nextEpisode(ep: PlexItem): PlexItem? {
        val s = server ?: return null
        val show = ep.showKey ?: return null
        if (ep.type != "episode") return null
        val leaves = io { PlexApi.page(s, clientId, "/library/metadata/$show/allLeaves", 0, 3000).items }.getOrNull() ?: return null
        val i = leaves.indexOfFirst { it.ratingKey == ep.ratingKey }
        return if (i >= 0) leaves.getOrNull(i + 1) else null
    }

    /**
     * Something to watch after [item] ends (a movie or a show's last episode): the first unwatched title in Plex's
     * "related" rows for it, kid-safe on a kids profile. Null when there's nothing.
     */
    suspend fun recommendAfter(item: PlexItem): PlexItem? {
        val s = server ?: return null
        val key = (if (item.type == "episode") item.showKey else item.ratingKey) ?: return null
        val pool = io { PlexApi.related(s, clientId, key) }.getOrNull().orEmpty().flatMap { it.items }
            .filter { (it.type == "movie" || it.type == "show") && it.ratingKey != key && it.ratingKey != item.ratingKey }
            .filter { !Profiles.kids || Kids.safe(it) }
            .distinctBy { it.ratingKey }
        return pool.firstOrNull { if (it.type == "movie") it.viewCount == 0 else it.viewedLeafCount == 0 } ?: pool.firstOrNull()
    }

    /** Switches the player to another item (auto-play next). */
    fun playNow(item: PlexItem) = play(item.copy(viewOffset = 0))

    fun back() {
        if (playing != null) {
            playing = null
            hubLoadedAt = 0L   // Continue Watching changed: Home reloads it next time
            refreshHome()
            refreshDetail()
            // Refresh the Continue Watching row if we're on a library's Recommended tab.
            val lib = (screen as? PlexScreen.Library)?.lib
            val s = server
            if (lib != null && s != null && libTab == LibTab.RECOMMENDED) loadHubs(lib, s)
            return
        }
        if (stack.isEmpty()) return
        stack.removeAt(stack.lastIndex)
        notice = null
        when (val top = stack.lastOrNull()) {
            is PlexScreen.Library -> if (libTab == LibTab.BROWSE) startGrid(libBrowsePath(top.lib), true, gridOffset)
            is PlexScreen.Grid -> startGrid(top.path, false)
            else -> {}
        }
    }

    /** Is this title on Plex? Only from the catalog (TV Hub server, or the list read at start); the server isn't searched. */
    /**
     * Is this title on your Plex server? The saved list answers at once when it has it (it only speeds things up);
     * otherwise the server itself is asked: each movie or show library filtered by the name, then matched by IMDb /
     * TMDB / TVDB number, or by the same name and year. Answers are remembered while the app runs.
     */
    suspend fun findOnServer(title: String, year: Int, id: TraktId?): PlexItem? {
        id?.let { t -> io { matchAll(listOf(t)).firstOrNull() }.getOrNull() }?.let { return it }
        val s = server ?: return null
        val key = listOf(id?.imdb, id?.tmdb, title.lowercase(), year.toString(), id?.isShow?.toString()).joinToString("|")
        synchronized(serverMatches) { if (key in serverMatches) return serverMatches[key] }
        val kind = id?.isShow?.let { if (it) "show" else "movie" }
        val libs = libraries.filter { if (kind == null) it.type == "movie" || it.type == "show" else it.type == kind }
        if (libs.isEmpty()) return null
        fun norm(x: String) = java.text.Normalizer.normalize(x, java.text.Normalizer.Form.NFD).lowercase()
            .replace(marksRx, "").replace("&", "and").replace(symbolsRx, "")
        // The name up to a colon ("Mission: Impossible - ..." still finds it); Plex's title filter matches part of a name.
        val q = java.net.URLEncoder.encode(title.substringBefore(':').trim().ifEmpty { title }, "UTF-8")
        var answered = false
        val found = withContext(Dispatchers.IO) {
            libs.map { lib ->
                async {
                    runCatching {
                        PlexApi.page(s, clientId, "/library/sections/${lib.id}/all?type=${if (lib.type == "show") 2 else 1}&title=$q&includeGuids=1", 0, 60)
                            .items.map { it.copy(sectionId = lib.id) }.also { answered = true }
                    }.getOrDefault(emptyList())
                }
            }.flatMap { it.await() }
        }
        val byId = found.firstOrNull { c ->
            (id?.imdb != null && c.imdb.equals(id.imdb, true)) || (id?.tmdb != null && c.tmdb == id.tmdb) ||
                (id?.isShow == true && id.tvdb != null && c.tvdb == id.tvdb)
        }
        val byName = byId ?: found.filter { norm(it.title) == norm(title) }
            .firstOrNull { year <= 0 || it.year <= 0 || kotlin.math.abs(it.year - year) <= 1 }
        // Only remember "not there" when the server actually answered (a timeout shouldn't hide it for the whole run).
        if (byName != null || answered) synchronized(serverMatches) { serverMatches[key] = byName }
        return byName
    }
    private val serverMatches = HashMap<String, PlexItem?>()

    /**
     * Matches titles from any list (Trakt, IMDb, Cinemeta, TVDB) to the saved Plex list by IMDb, TMDB or TVDB
     * number. Titles that came with only an IMDb number and didn't match get their other numbers from the ID
     * crosswalk (kept for good), then are tried again: a show Plex knows by its TVDB number still matches.
     * Blocking: call it off the main thread.
     */
    private fun matchAll(ids: List<TraktId>): List<PlexItem?> {
        val first = index.matchEach(ids)
        val key = traktKey()
        val gaps = ids.indices.filter { i -> first[i] == null && ids[i].imdb != null && ids[i].tmdb == null && ids[i].tvdb == null }.take(60)
        if (gaps.isEmpty()) return first
        // Several at once (each is asked once ever, then kept), so a new list doesn't wait on them one by one.
        val filled = kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            gaps.chunked(8).flatMap { part ->
                part.map { i ->
                    async {
                        runCatching { TraktApi.idsForImdb(key, ids[i].imdb!!) }.getOrNull()?.let { full -> i to ids[i].copy(tmdb = full.tmdb, tvdb = full.tvdb, isShow = full.isShow) }
                    }
                }.map { it.await() }
            }.filterNotNull()
        }
        if (filled.isEmpty()) return first
        val again = index.matchEach(filled.map { it.second })
        val out = first.toMutableList()
        filled.forEachIndexed { j, (i, _) -> again[j]?.let { out[i] = it } }
        return out
    }

    /** For custom channels: Trakt titles that are on this Plex server. */
    fun onPlex(ids: List<TraktId>): List<PlexItem> = matchAll(ids).filterNotNull().distinctBy { it.ratingKey }
    /** One answer per id (null = not in your library). */
    fun onPlexEach(ids: List<TraktId>): List<PlexItem?> = matchAll(ids)

    /** For custom channels: a Plex listing (blocking, up to [max] items). */
    fun listing(path: String, max: Int = 500): List<PlexItem> {
        val s = server ?: return emptyList()
        return runCatching { PlexApi.page(s, clientId, path, 0, max).items }.getOrDefault(emptyList())
    }

    fun streamUrl(item: PlexItem): String? =
        server?.let { s -> item.partKey?.let { PlexApi.streamUrl(s, it) } }

    // ------------------------------------------------------------ Pictures

    /** Episodes with Christmas words in their name across your TV libraries, mixed so one show doesn't fill the row. */
    private fun holidayEpisodes(): List<HubTitle> =
        episodesNamed(listOf("christmas", "xmas", "santa", "holiday", "grinch", "navidad", "noel", "hanukkah", "scrooge", "mistletoe", "reindeer"))

    /**
     * Episodes whose name has one of [words], across your TV libraries (kids: only their allowed shows), shows taking turns.
     * Each card plays that exact episode.
     */
    private fun episodesNamed(words: List<String>, onlyShows: Set<String>? = null, max: Int = 80): List<HubTitle> {
        val s = server ?: return emptyList()
        val found = LinkedHashMap<String, PlexItem>()
        val libs = libraries.filter { it.type == "show" && !isSportsLibrary(it) }
        (if (Profiles.kids) libs.filter { Kids.libraryAllowed(it, libraries.filter { l -> l.type == "movie" || l.type == "show" }) } else libs).forEach { lib ->
            words.forEach { w ->
                runCatching { PlexApi.filtered(s, clientId, "/library/sections/${lib.id}/all?type=4&title=" + java.net.URLEncoder.encode(w, "UTF-8"), 120) }
                    .getOrNull().orEmpty().forEach { e -> e.ratingKey?.let { found.putIfAbsent(it, e) } }
            }
        }
        val byShow = found.values.filter { (!Profiles.kids || Kids.ratingOk(it.contentRating)) && (onlyShows == null || it.showKey in onlyShows || it.showTitle in onlyShows) }
            .groupBy { it.showTitle ?: "" }.values.map { it.toMutableList() }
        val mixed = ArrayList<PlexItem>()
        while (mixed.size < max && byShow.any { it.isNotEmpty() }) byShow.forEach { l -> if (l.isNotEmpty()) mixed += l.removeAt(0) }
        return mixed.map { e ->
            HubTitle((e.showTitle?.let { "$it · " } ?: "") + e.title, if (e.season > 0) "S${e.season} E${e.index}" else "",
                poster(e), e, overview = e.summary, resume = true)
        }
    }

    /** A title's poster: TMDB's (fast worldwide image network) for movies and shows, the Plex server's otherwise or as a fallback. */
    fun poster(item: PlexItem, width: Int = 360): String? {
        val plex = server?.let { s -> (item.posterThumb ?: item.thumb)?.let { PlexApi.imageUrl(s, it, width, width * 3 / 2) } }
        // Episodes and seasons show their show's poster. Lists like Home and Recently Added often come without the
        // TMDB/IMDb numbers, so they're taken from the library copy.
        val (isShow, key) = when (item.type) {
            "movie" -> false to item.ratingKey
            "show" -> true to item.ratingKey
            "episode" -> true to item.showKey
            "season" -> true to item.showKey
            else -> return plex
        }
        val own = item.type == "movie" || item.type == "show"
        val ids = index.ids(key)
        return TmdbPosters.url(isShow, (if (own) item.tmdb else null) ?: ids?.first, (if (own) item.imdb else null) ?: ids?.second, width, plex)
    }

    /** The poster for a banner that writes the title itself: TMDB's without lettering, or null when it has none. */
    suspend fun plainPoster(isShow: Boolean, tmdb: String?, imdb: String?, ratingKey: String?): String? {
        if (!Tmdb.configured) return null
        val ids = index.ids(ratingKey)
        return kotlinx.coroutines.withTimeoutOrNull(2_500) { runCatching { Tmdb.art(isShow, imdb ?: ids?.second, tmdb ?: ids?.first)?.plain }.getOrNull() }
    }

    fun landscape(item: PlexItem, width: Int = 720): String? =
        server?.let { s ->
            val path = if (item.type == "episode") item.thumb ?: item.art else item.art ?: item.thumb
            path?.let { PlexApi.imageUrl(s, it, width, width * 9 / 16) }
        }

    /** A background picture for a genre tile: the art of one title in it (cached). */
    private val genreArtCache = HashMap<String, String?>()
    suspend fun genreArt(path: String): String? {
        synchronized(genreArtCache) { if (genreArtCache.containsKey(path)) return genreArtCache[path] }
        val s = server ?: return null
        val sep = if ('?' in path) "&" else "?"
        val item = io { PlexApi.page(s, clientId, path + sep + "sort=random", 0, 1).items.firstOrNull() }.getOrNull()
        val art = item?.let { backdrop(it) }
        synchronized(genreArtCache) { genreArtCache[path] = art }
        return art
    }

    /** Any picture from the server (or a full web address), resized. */
    fun image(path: String, w: Int, h: Int): String? =
        if (path.startsWith("http")) path else server?.let { s -> PlexApi.imageUrl(s, path, w, h) }

    /** A title's big background: TMDB's for movies and shows (fast), the Plex server's otherwise or as a fallback. */
    fun backdrop(item: PlexItem): String? {
        val plex = server?.let { s -> (item.art ?: item.thumb)?.let { PlexApi.imageUrl(s, it, 1920, 1080) } }
        if (item.type != "movie" && item.type != "show") return plex
        val ids = index.ids(item.ratingKey)
        return TmdbPosters.url(item.type == "show", item.tmdb ?: ids?.first, item.imdb ?: ids?.second, 1280, plex, backdrop = true)
    }

    fun report(item: PlexItem, state: String, timeMs: Long, durationMs: Long) {
        val s = server ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                PlexApi.reportTimeline(s, clientId, item, state, timeMs, durationMs)
            } catch (_: Throwable) {
            }
            // Your viewing habits (on this device) teach AI picks what you finish and what you drop.
            if (state == "stopped" && durationMs > 0 && Profiles.kids && timeMs >= 120_000L) runCatching { kidWatched(item) }
            if (state == "stopped" && durationMs > 0) runCatching {
                Habits.record(item.title, if (item.type == "episode") "episode" else "movie", item.genres, timeMs, durationMs, item.showTitle.orEmpty())
            }
            // Watched to the end: count it for "add what I watch often" to the Trakt collection.
            if (state == "stopped" && durationMs > 0 && timeMs * 100 / durationMs >= 85 && TraktAccount.signedIn) {
                runCatching { val (imdb, tmdb) = externalIds(item); AutoCollect.finished(getApplication(), item, imdb, tmdb) }
            }
            if (state == "stopped" && durationMs > 0 && timeMs * 100 / durationMs >= 85 && item.type == "episode") runCatching { autoWatchlist(item) }
            // Scrobble to Trakt (start / pause / stop) when signed in.
            if (TraktAccount.signedIn && TraktAccount.scrobbleOn && durationMs > 0) {
                try {
                    val media = traktMedia(s, item) ?: return@launch
                    TraktAccount.scrobble(getApplication<Application>(), item.ratingKey ?: "", state,
                        timeMs * 100.0 / durationMs, media)
                } catch (_: Throwable) {
                }
            }
        }
    }

    /**
     * Binged shows go on your Trakt watchlist by themselves (Plex only; Live TV never counts): 2 episodes of a show
     * finished within 7 days (or 3 in all, in Settings › Trakt). Each show is added once, so removing it later sticks.
     */
    private suspend fun autoWatchlist(ep: PlexItem) {
        if (!Opt.bool(AUTO_WL, true) || !TraktAccount.signedIn || Profiles.kids) return
        val show = ep.showKey ?: return
        val done = Opt.str("auto_wl_done", "").split(",").filter { it.isNotEmpty() }.toSet()
        if (show in done) return
        val log = runCatching { JSONObject(Opt.str("auto_wl_eps", "{}")) }.getOrDefault(JSONObject())
        val eps = log.optJSONObject(show) ?: JSONObject()
        eps.put(ep.ratingKey ?: return, System.currentTimeMillis())
        log.put(show, eps); Opt.set("auto_wl_eps", log.toString())
        val now = System.currentTimeMillis()
        val times = eps.keys().asSequence().map { eps.optLong(it) }.toList()
        val hit = if (Opt.str(AUTO_WL_RULE, "2in7") == "3") times.size >= 3 else times.count { now - it < 7 * 86_400_000L } >= 2
        if (!hit) return
        val ctx = getApplication<Application>()
        val token = TraktAccount.token(ctx) ?: return
        val key = traktKey()
        val showItem = runCatching { listing("/library/metadata/$show", 1).firstOrNull() }.getOrNull() ?: return
        val (imdb, tmdb) = externalIds(showItem)
        if (imdb == null && tmdb == null) return
        // A show you dropped is never added back.
        val dropped = Opt.str("auto_wl_dropped", "").split(",").toSet()
        if (imdb in dropped || tmdb in dropped) return
        val id = TraktId(showItem.title, imdb, tmdb, null, true)
        Opt.set("auto_wl_done", (done + show).joinToString(","))
        // Already on the watchlist, or hidden from progress on trakt.tv: nothing to do.
        // Already in your Collection, or hidden on trakt.tv: nothing to do. (Trakt takes a show off the Watchlist as soon
        // as you watch an episode, so a show you're bingeing goes into the Collection, where it stays for future seasons.)
        val inCollection = runCatching { TraktApi.collection(key, token, "shows").any { (imdb != null && it.id.imdb == imdb) || (tmdb != null && it.id.tmdb == tmdb) } }.getOrDefault(false)
        val hidden = runCatching { TraktApi.isHidden(key, token, id) }.getOrDefault(false)
        if (inCollection || hidden) return
        runCatching {
            TraktApi.setCollection(key, token, id, true)   // stays tracked for future seasons
            runCatching { TraktApi.setWatchlist(key, token, id, true) }   // Trakt may take it off again after the next episode
        }.onSuccess {
            TraktApi.forgetTracked()
            withContext(Dispatchers.Main) { Alerts.post("✓", Ui.tr("Auto-added {0} to your tracked shows").replace("{0}", showItem.title), Ui.tr("You've been watching it a lot."), seconds = 6) }
        }
    }

    private val traktIds = HashMap<String, JSONObject>()

    /** The Trakt body for a movie or episode, from the IDs Plex has for it (IMDb, TMDB, TVDB). */
    private fun traktMedia(s: PlexServer, item: PlexItem): JSONObject? {
        val rk = item.ratingKey ?: return null
        synchronized(traktIds) { traktIds[rk]?.let { return it } }
        val full = PlexApi.page(s, clientId, "/library/metadata/$rk?includeGuids=1", 0, 1).items.firstOrNull() ?: item
        val ids = JSONObject()
        full.imdb?.let { ids.put("imdb", it) }
        full.tmdb?.toIntOrNull()?.let { ids.put("tmdb", it) }
        full.tvdb?.toIntOrNull()?.let { ids.put("tvdb", it) }
        if (ids.length() == 0) return null
        val kind = if (full.type == "episode") "episode" else if (full.type == "movie") "movie" else return null
        val media = JSONObject().put(kind, JSONObject().put("ids", ids))
        synchronized(traktIds) { traktIds[rk] = media }
        return media
    }

    // ------------------------------------------------------------ Trakt page (needs Trakt sign-in)

    var traktTab by mutableStateOf(TraktTab.NEW_EPISODES)
        private set
    /** Each Trakt entry with the matching Plex item, when it's in your library. */
    var traktEntries by mutableStateOf<List<Pair<TraktEntry, PlexItem?>>>(emptyList())
        private set
    var traktLoading by mutableStateOf(false)
        private set
    private var traktPageJob: Job? = null

    fun openTrakt() {
        if (screen is PlexScreen.Trakt) return
        stack.add(PlexScreen.Trakt)
        loadTraktTab()
    }

    fun selectTraktTab(t: TraktTab) {
        traktTab = t
        traktListOpen = null
        loadTraktTab()
    }

    /** Lists shown on the Lists tabs; picking one shows its titles. */
    var traktLists by mutableStateOf<List<TraktApi.UserList>>(emptyList())
        private set
    var traktListOpen by mutableStateOf<TraktApi.UserList?>(null)
        private set

    private fun titleEntry(t: TraktApi.Title) =
        TraktEntry(t.id.title, listOfNotNull(t.year.takeIf { it > 0 }?.toString(), if (t.id.isShow) "Show" else "Movie").joinToString(" · "),
            t.id, t.poster, t.overview, t.year)

    fun openTraktList(l: TraktApi.UserList?) {
        traktListOpen = l
        loadTraktTab()
    }

    // Genres tab: movies or shows, a genre and a decade.
    var traktGenreKind by mutableStateOf("movies")
        private set
    var traktGenre by mutableStateOf<String?>("action")
        private set
    var traktDecade by mutableStateOf<String?>(null)
        private set
    fun setTraktGenre(kind: String = traktGenreKind, genre: String? = traktGenre, decade: String? = traktDecade) {
        traktGenreKind = kind; traktGenre = genre; traktDecade = decade
        loadTraktTab()
    }
    /** What to search for on the Search tab (titles) and the list tabs (lists by name). */
    var traktQuery by mutableStateOf("")
        private set
    fun searchTrakt(q: String) {
        traktQuery = q.trim()
        traktListOpen = null
        loadTraktTab()
    }
    /** Hide titles that aren't on your Plex server. */
    var traktOnlyPlex by mutableStateOf(prefs.getBoolean("trakt_only_plex", false))
        private set
    fun toggleTraktOnlyPlex() {
        traktOnlyPlex = !traktOnlyPlex
        prefs.edit().putBoolean("trakt_only_plex", traktOnlyPlex).apply()
        loadTraktTab()
    }

    private fun loadTraktTab() {
        val ctx = getApplication<Application>()
        val tab = traktTab
        val list0 = traktListOpen
        val query = traktQuery
        traktPageJob?.cancel()
        traktEntries = emptyList()
        val listTabs = setOf(TraktTab.LISTS, TraktTab.POPULAR_LISTS, TraktTab.TRENDING_LISTS, TraktTab.MDBLIST)
        if (tab !in listTabs) traktLists = emptyList()
        notice = null
        traktLoading = true
        traktPageJob = viewModelScope.launch {
            // Lists found on the background thread are shown here, on the main thread, and only if this load is
            // still the current one (switching tabs quickly could show the old tab's lists).
            var foundLists: List<TraktApi.UserList>? = null
            val r = io {
                val id = TraktAccount.clientId(ctx)
                val token = TraktAccount.token(ctx)
                fun signed() = token ?: throw IllegalStateException("Sign in to Trakt (Settings > Trakt) to see this.")
                fun both(path: (String) -> String) = TraktApi.entries(id, path("movies"), "movies", signed()) + TraktApi.entries(id, path("shows"), "shows", signed())
                when (tab) {
                    TraktTab.NEW_EPISODES -> TraktApi.newEpisodes(id, signed())
                    TraktTab.UPCOMING -> TraktApi.upcomingEpisodes(id, signed())
                    TraktTab.COMING_SOON -> TraktApi.comingSoon(id, token)
                    TraktTab.NEW_SHOWS -> TraktApi.newShows(id)
                    TraktTab.WATCHLIST -> both { "/sync/watchlist/$it/added?extended=full,images" }
                    TraktTab.RECOMMENDED -> both { "/recommendations/$it?limit=60&ignore_collected=false&extended=full,images" }
                    TraktTab.FAVORITES -> both { "/users/me/favorites/$it?extended=full,images" }
                    TraktTab.RATED -> both { "/sync/ratings/$it/10,9,8?extended=full,images" }
                    TraktTab.COLLECTION -> both { "/sync/collection/$it?extended=full,images" }
                    TraktTab.GENRES -> TraktApi.browse(id, traktGenreKind, traktGenre, traktDecade)
                    TraktTab.SEARCH -> if (query.isEmpty()) emptyList() else TraktApi.searchTitles(id, query)
                    TraktTab.LISTS, TraktTab.POPULAR_LISTS, TraktTab.TRENDING_LISTS -> {
                        if (list0 != null) {
                            if (list0.owner == "mdblist") MdbList.items(list0.id) else
                            TraktApi.listItems(id, token, list0.id).map { titleEntry(it) }
                        } else {
                            foundLists = when {
                                query.isNotEmpty() && tab != TraktTab.LISTS -> TraktApi.searchLists(id, query)
                                tab == TraktTab.LISTS -> TraktApi.myLists(id, signed())
                                tab == TraktTab.TRENDING_LISTS -> TraktApi.trendingLists(id)
                                else -> TraktApi.popularLists(id, 30)
                            }
                            emptyList()
                        }
                    }
                    TraktTab.HISTORY -> TraktApi.historyEntries(id, signed(), 100)
                    TraktTab.MDBLIST -> {
                        if (MdbList.key.isEmpty()) throw IllegalStateException("Add your free MDBList API key in Settings > Services to see your MDBList lists.")
                        if (list0 != null) MdbList.items(list0.id)
                        else { foundLists = MdbList.myLists() + MdbList.topLists(); emptyList() }
                    }
                }
            }
            foundLists?.let { traktLists = it }
            val list = r.getOrNull()
            if (list == null) {
                notice = r.exceptionOrNull()?.message?.let { if (it.startsWith("Sign in") || it.startsWith("Add your") || it.startsWith("Your Trakt") || it.startsWith("Trakt sign-in")) it else "Couldn't load from Trakt: $it" }
            } else {
                val matches = io { matchAll(list.map { it.id }) }.getOrNull() ?: list.map { null }
                // Everything is shown; what's on your Plex server is marked and opens there (like Umbrella's library links).
                traktEntries = list.zip(matches).filter { !traktOnlyPlex || it.second != null }
                    .distinctBy { (it.second?.ratingKey ?: it.first.id.imdb ?: it.first.title) + it.first.subtitle }
                val listsTab = tab in listTabs
                if (traktEntries.isEmpty() && !(listsTab && list0 == null)) notice = when (tab) {
                    TraktTab.NEW_EPISODES -> "No new episodes of your shows in the last 10 days. Shows you watch, collect or add to your watchlist show up here."
                    TraktTab.UPCOMING -> "Nothing from your shows airing in the next month."
                    TraktTab.SEARCH -> if (query.isEmpty()) "Search Trakt for any movie or show." else "Nothing found for \"$query\"."
                    TraktTab.HISTORY -> "Nothing watched yet."
                    else -> if (traktOnlyPlex) "None of these are on your Plex server." else "Nothing here yet."
                }
                if (listsTab && list0 == null && traktLists.isEmpty()) notice = if (query.isNotEmpty()) "No lists found for \"$query\"." else "No lists yet."
            }
            traktLoading = false
        }
    }

    // --- Trakt actions on any title (also ones not on your Plex server) ---

    /** Runs a Trakt change for [id] and shows [done] (or the error). */
    fun traktDo(id: TraktId, done: String, after: () -> Unit = {}, block: (String, String, TraktId) -> Unit) {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val r = io {
                val t = TraktAccount.token(ctx) ?: throw IllegalStateException("Sign in to Trakt in Settings.")
                block(traktKey(), t, id)
            }
            notice = if (r.isSuccess) done else "Trakt: ${r.exceptionOrNull()?.message}"
            if (r.isSuccess) { watchlistKeys = null; collectionKeys = null; after() }
        }
    }

    /** The AI playlist builder's progress, or the result ("Made "Halloween binge" with 18 titles."). */
    var aiListStatus by mutableStateOf<String?>(null)
        private set
    var aiListBusy by mutableStateOf(false)
        private set
    var showAiList by mutableStateOf(false)

    /**
     * "Generate with AI": the AI names 15-25 real titles for [request] ("90s nostalgic action movies"), each is looked up on
     * Trakt (title and year must match), and they're saved as a new private Trakt list, which shows on Home.
     */
    fun aiPlaylist(request: String) {
        val ctx = getApplication<Application>()
        if (request.isBlank() || aiListBusy) return
        aiListBusy = true; aiListStatus = Ui.tr("Asking AI…")
        viewModelScope.launch {
            val r = io {
                val token = TraktAccount.token(ctx) ?: throw IllegalStateException(Ui.tr("Sign in to Trakt first."))
                val key = traktKey()
                val schema = com.anthropic.models.messages.JsonOutputFormat.Schema.builder()
                    .putAdditionalProperty("type", com.anthropic.core.JsonValue.from("object"))
                    .putAdditionalProperty("properties", com.anthropic.core.JsonValue.from(mapOf(
                        "name" to mapOf("type" to "string"),
                        "items" to mapOf("type" to "array", "items" to mapOf("type" to "object", "properties" to mapOf(
                            "title" to mapOf("type" to "string"), "year" to mapOf("type" to "integer"),
                            "type" to mapOf("type" to "string", "enum" to listOf("movie", "show"))),
                            "required" to listOf("title", "year", "type"), "additionalProperties" to false)))))
                    .putAdditionalProperty("required", com.anthropic.core.JsonValue.from(listOf("name", "items")))
                    .putAdditionalProperty("additionalProperties", com.anthropic.core.JsonValue.from(false)).build()
                val params = com.anthropic.models.messages.MessageCreateParams.builder().forTask(AiModels.Task.PICKS).maxTokens(3000L)
                    .outputConfig(com.anthropic.models.messages.OutputConfig.builder()
                        .format(com.anthropic.models.messages.JsonOutputFormat.builder().schema(schema).build()).build())
                    .system("You build a watch list for one viewer from their request. Give a short list name (in the request's language) and " +
                        "15-25 real, well-known movies or TV series that fit, best first, with their original title and release year. Only titles " +
                        "you are sure exist.")
                    .addUserMessage(request.trim()).build()
                val o = JSONObject(Ai.text(params, route = FreeAi.Route.SEARCH))
                val arr = o.optJSONArray("items") ?: org.json.JSONArray()
                aiListStatus = Ui.tr("Checking {0} titles…", "${arr.length()}")
                // Every AI title must resolve to a real catalog entry (TMDB first, Trakt search without a TMDB key); the rest are dropped.
                val ids = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.mapNotNull { e ->
                    val title = e.optString("title"); val year = e.optInt("year"); val show = e.optString("type") == "show"
                    tmdbResolve(title, year, show) ?: runCatching { TraktApi.searchTitles(key, title) }.getOrNull().orEmpty()
                        .filter { it.id.isShow == show }
                        .firstOrNull { (year == 0 || kotlin.math.abs(it.year - year) <= 1) && it.id.title.equals(title, true) }
                        ?.id
                }.distinctBy { (if (it.isShow) "s" else "m") + (it.imdb ?: it.tmdb ?: it.title) }
                if (ids.isEmpty()) throw IllegalStateException(Ui.tr("None of AI's titles could be found. Try other words."))
                val name = o.optString("name").ifBlank { request.trim() }.take(60)
                val list = TraktApi.createList(key, token, name)
                TraktApi.addManyToList(key, token, list.id, ids)
                name to ids.size
            }
            aiListBusy = false
            aiListStatus = r.fold({ (n, c) -> Ui.tr("Made \"{0}\" with {1} titles. It's on Home and in your Trakt lists.", n, "$c") },
                { it.message ?: Ui.tr("Couldn't make the list.") })
            if (r.isSuccess) { ownTraktLists = null; loadHub(force = true) }
        }
    }

    /** Looks an AI-suggested title up on TMDB: same kind, release year within one, title match. Null when not found. */
    private fun tmdbResolve(title: String, year: Int, show: Boolean): TraktId? {
        if (!Tmdb.configured || title.isBlank()) return null
        val q = java.net.URLEncoder.encode(title, "UTF-8")
        val path = if (show) "/search/tv?query=$q" + (if (year > 0) "&first_air_date_year=$year" else "")
                   else "/search/movie?query=$q" + (if (year > 0) "&year=$year" else "")
        val res = runCatching { Tmdb.get(path, 7 * 86_400_000L).optJSONArray("results") }.getOrNull() ?: return null
        fun norm(t: String) = t.lowercase().replace(symbolsRx, "")
        for (i in 0 until minOf(res.length(), 5)) {
            val r = res.optJSONObject(i) ?: continue
            val names = listOf(r.optString(if (show) "name" else "title"), r.optString(if (show) "original_name" else "original_title"))
            val y = r.optString(if (show) "first_air_date" else "release_date").take(4).toIntOrNull() ?: 0
            if (names.none { norm(it) == norm(title) }) continue
            if (year > 0 && y > 0 && kotlin.math.abs(y - year) > 1) continue
            return TraktId(names.first().ifBlank { title }, null, r.optLong("id").toString(), null, show)
        }
        return null
    }

    fun traktSetWatchlist(id: TraktId, add: Boolean) = traktDo(id, if (add) "Added to your Trakt watchlist." else "Removed from your Trakt watchlist.") { k, t, i -> TraktApi.setWatchlist(k, t, i, add) }
    fun traktSetCollection(id: TraktId, add: Boolean) = traktDo(id, if (add) "Added to your Trakt collection." else "Removed from your Trakt collection.") { k, t, i -> TraktApi.setCollection(k, t, i, add) }
    fun traktSetFavorite(id: TraktId, add: Boolean) = traktDo(id, if (add) "Added to your Trakt favorites." else "Removed from your Trakt favorites.") { k, t, i -> TraktApi.setFavorite(k, t, i, add) }
    fun traktUnwatch(id: TraktId) = traktDo(id, "Removed from your Trakt history.", { if (traktTab == TraktTab.HISTORY) loadTraktTab() }) { k, t, i -> TraktApi.unwatch(k, t, i) }
    /**
     * Saves an AI row as one of your private Trakt lists. Connect that list in MDBList as a source and MDBList keeps it
     * tidy for you (drops what you've watched, sorts by score), and the app can show it without asking the AI again.
     */
    fun saveRowAsTraktList(title: String, cards: List<HubTitle>) {
        val ids = cards.mapNotNull { c -> c.traktId ?: c.item?.let { i -> if (i.imdb == null && i.tmdb == null) null else TraktId(i.title, i.imdb, i.tmdb, i.tvdb, i.type != "movie") } }
            .distinctBy { it.imdb ?: it.tmdb }
        if (ids.isEmpty()) { notice = Ui.tr("These titles have no IDs Trakt can use."); return }
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val r = io {
                val token = TraktAccount.token(ctx) ?: throw IllegalStateException(Ui.tr("Sign in to Trakt first (Settings › Trakt)."))
                val key = traktKey()
                val name = title.removePrefix("✨ ").take(48)
                // Saved before (or pressed twice): add to that list instead of making a second one with the same name.
                val list = runCatching { TraktApi.ownLists(key, token) }.getOrNull().orEmpty().firstOrNull { it.name.equals(name, true) }
                    ?: TraktApi.createList(key, token, name)
                TraktApi.addManyToList(key, token, list.id, ids)
            }
            notice = r.fold({ Ui.tr("Saved \"{0}\" to your Trakt lists ({1} titles).", title.removePrefix("✨ "), ids.size.toString()) },
                { it.message ?: Ui.tr("Couldn't save the list.") })
        }
    }

    /** Dropping a show also stops the binge tracker from ever adding it back. */
    private fun neverAutoAdd(id: TraktId) {
        val keys = listOfNotNull(id.imdb, id.tmdb).toSet()
        val shows = (kidsShows + hubContinue.mapNotNull { it.item }).filter { it.imdb in keys || it.tmdb in keys }.mapNotNull { it.showKey ?: it.ratingKey }
        if (shows.isNotEmpty()) Opt.set("auto_wl_done", (Opt.str("auto_wl_done", "").split(",").filter { it.isNotEmpty() } + shows).distinct().joinToString(","))
        Opt.set("auto_wl_dropped", (Opt.str("auto_wl_dropped", "").split(",").filter { it.isNotEmpty() } + keys).distinct().joinToString(","))
    }
    fun traktDrop(id: TraktId) = neverAutoAdd(id).let { traktDo(id, "Dropped: ${id.title} won't show in Up Next or New Episodes any more.", { refreshHome() }) { k, t, i -> TraktApi.dropShow(k, t, i) } }
    fun traktAddToList(id: TraktId, list: TraktApi.UserList) = traktDo(id, "Added to \"${list.name}\".") { k, t, i -> TraktApi.addToList(k, t, list.id, i) }
    fun traktRemoveFromList(id: TraktId, list: TraktApi.UserList) = traktDo(id, "Removed from \"${list.name}\".", { loadTraktTab() }) { k, t, i -> TraktApi.removeFromList(k, t, list.id, i) }
    fun traktCreateListAndAdd(id: TraktId, name: String) = traktDo(id, "Made the list \"$name\" and added ${id.title}.") { k, t, i ->
        val l = TraktApi.createList(k, t, name); TraktApi.addToList(k, t, l.id, i)
    }

    /** Your own Trakt lists, for "Add to list". */
    var ownTraktLists by mutableStateOf<List<TraktApi.UserList>?>(null)
        private set
    fun loadOwnTraktLists() {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            ownTraktLists = io { TraktApi.ownLists(traktKey(), TraktAccount.token(ctx) ?: return@io emptyList()) }.getOrNull().orEmpty()
        }
    }

    /** Removes a paused title from Continue Watching (on Trakt) and refreshes Home. */
    fun clearContinueWatching(title: HubTitle) {
        val ctx = getApplication<Application>()
        val pid = title.playbackId
        viewModelScope.launch {
            val r = io {
                val t = TraktAccount.token(ctx) ?: throw IllegalStateException("Sign in to Trakt in Settings.")
                if (pid > 0) TraktApi.clearPlayback(traktKey(), t, pid)
            }
            title.item?.ratingKey?.let { rk -> io { server?.let { PlexApi.removeFromContinueWatching(it, clientId, rk) } } }
            notice = if (r.isSuccess) "Removed from Continue Watching." else "Trakt: ${r.exceptionOrNull()?.message}"
            refreshHome()
        }
    }

    companion object {
        const val AI_QUALITY = "ai_quality_gate"
        const val AI_MIN_IMDB = "ai_min_imdb"
        const val AUTO_WL = "auto_watchlist_binged"
        const val AUTO_WL_RULE = "auto_watchlist_rule"   // "2in7" (default) or "3"
        const val PAGE_SIZE = 60
        /**
         * For reading titles into the saved list: leave out what it doesn't keep (file and stream details, cast, crew,
         * summaries), so a 80,000-title library comes over in far fewer, smaller pages. The IDs (Guid) stay.
         */
        const val LIGHT = "&excludeFields=summary,tagline,file&excludeElements=Media,Genre,Country,Director,Writer,Role,Producer,Collection,Label,Similar,Mood,Field,UltraBlurColors"
    }

    // Last, so every property above is ready before it runs.
    init {
        prefs.getString("plex_token", null)?.let { connect(it) }
        // Favorite shows: new episodes download by themselves (a minute after start, then every 6 hours).
        viewModelScope.launch {
            delay(60_000)
            while (true) {
                if (server != null && AutoDownloads.shows().isNotEmpty()) runCatching { runAutoDownloads() }
                delay(6 * 3_600_000L)
            }
        }
    }
}
