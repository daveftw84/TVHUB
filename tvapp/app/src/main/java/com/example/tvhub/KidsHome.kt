package com.example.tvhub

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.onFocusChanged

val KidColors = listOf(Color(0xFFFF6B6B), Color(0xFFFFB347), Color(0xFF4ECDC4), Color(0xFF6C5CE7), Color(0xFF00B894), Color(0xFFFD79A8))

/** Themed shelves made from the kids' Plex shows and movies (title and summary words), shown when 3+ titles fit. */
/** A themed shelf: titles whose name or summary matches [re], or with one of [genres] (Plex's genre tags). */
private class Shelf(val name: String, val re: Regex?, val genres: Set<String> = emptySet())

private fun rx(s: String) = Regex(s, RegexOption.IGNORE_CASE)

private val KidShelves = listOf(
    Shelf("🦸 Heroes vs. villains", rx("super ?hero|spider|batman|superman|avenger|marvel|justice|hero|villain|power ranger|pj masks|ninja|turtles|miraculous|incredibles")),
    Shelf("🐾 All the animals", rx("animal|dog|puppy|cat\\b|kitten|bear|lion|tiger|panda|bunny|rabbit|pig|peppa|bluey|paw|zoo|jungle|wild|grizzly|madagascar")),
    Shelf("🦖 Prehistoric playground", rx("dino|jurassic|t-?rex|prehistoric|ice age|land before time|fossil|caveman|croods")),
    Shelf("👽 Aliens, robots & strange worlds", rx("alien|robot|space|planet|galaxy|outer|ufo|transform|cyber|mech|lilo|wall-?e|strange world|monster")),
    Shelf("🕵️ Secrets & mysteries", rx("mystery|mysteries|detective|secret|scooby|clue|spy|case of|haunted|unfortunate")),
    Shelf("🚗 Things that go", rx("\\bcars?\\b|truck|train|thomas|plane|rocket|race|racing|blaze|vehicle|tractor|speed")),
    Shelf("👑 Princesses & magic", rx("princess|frozen|fairy|magic|wizard|witch|unicorn|mermaid|castle|kingdom|dragon|enchant")),
    Shelf("🎵 Turn up the music!", rx("sing|music|song|dance|band|trolls|pop star|rock|karaoke|musical"), setOf("Music", "Musical")),
    Shelf("🤝 Besties & buddies", rx("friend|buddy|buddies|pals|besties|together|team|club")),
    Shelf("🎓 Learn & explore", rx("learn|abc|alphabet|number|count|science|school|explore|curious|sesame|numberblock|alphablock|word|reading|nature"), setOf("Educational", "Documentary")),
    Shelf("😂 Laugh out loud", rx("funny|silly|laugh|joke|prank|minion|sponge|looney|goofy|wacky"), setOf("Comedy")),
    Shelf("🌊 Adventure calls!", rx("adventure|quest|journey|island|ocean|sea|pirate|treasure|explorer|moana|nemo"), setOf("Adventure")),
    Shelf("👨‍👩‍👧 Fun for the whole family", null, setOf("Family")),
    Shelf("✏️ Animation", null, setOf("Animation", "Anime")),
)

/** Christmas words: the "Christmas fun" shelf, November and December. */
private val HolidayRx = rx("christmas|xmas|santa|grinch|holiday|elf\\b|snowman|reindeer|scrooge|nutcracker|polar express|klaus|navidad")

private fun greeting(): Pair<String, String> {
    val h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
    return when (h) {
        in 5..11 -> "Good morning" to "☀️"
        in 12..16 -> "Good afternoon" to "🌈"
        in 17..19 -> "Good evening" to "🌙"
        else -> "Sleepy time soon" to "⭐"
    }
}

/**
 * Kid mode's home: a cheerful greeting, giant bouncy buttons, their own favorites channel, cartoons on TV right now,
 * themed shelves (superheroes, animals, things that go...), movies, Story Time books and approved videos.
 */
@Composable
fun KidsHome(
    live: LiveViewModel, plex: PlexViewModel, tube: YouTubeViewModel,
    onWatchChannel: (Channel) -> Unit, onOpenPlex: (PlexItem) -> Unit, onOpenTube: (TubeVideo) -> Unit, onGoTab: (String) -> Unit,
    onSwitchProfile: () -> Unit,
) {
    val tv = rememberIsTv()
    LaunchedEffect(plex.server, plex.libraries) { plex.loadKids() }
    LaunchedEffect(Unit) { if ("youtube" in Kids.allowed) tube.loadFeed() }
    val pad = if (tv) 40.dp else 16.dp
    val chans = remember(live.channels) { live.channels.distinctBy { it.key }.sortedByDescending { it.name.contains("kid", true) }.take(40) }
    val everything = remember(plex.kidsShows, plex.kidsMovies) { plex.kidsShows + plex.kidsMovies }
    val shelves = remember(everything) {
        val month = java.util.Calendar.getInstance().get(java.util.Calendar.MONTH)
        val themed = KidShelves.map { sh ->
            Ui.tr(sh.name) to everything.filter { m ->
                (sh.re != null && (sh.re.containsMatchIn(m.title) || sh.re.containsMatchIn(m.summary.orEmpty()))) || m.genres.any { it in sh.genres }
            }.take(40)
        }.filter { it.second.size >= 3 }
            // A different order each day, so Home feels new.
            .shuffled(java.util.Random(java.time.LocalDate.now().toEpochDay()))
        val short = everything.filter { it.duration in 1..25 * 60_000L }.shuffled(java.util.Random(java.time.LocalDate.now().toEpochDay())).take(40)
        val movies90 = plex.kidsMovies.filter { it.duration in 60 * 60_000L..96 * 60_000L }.take(40)
        val holiday = if (month >= 10) everything.filter { HolidayRx.containsMatchIn(it.title) || HolidayRx.containsMatchIn(it.summary.orEmpty()) }.take(40) else emptyList()
        listOfNotNull(
            (Ui.tr("🎄 Christmas fun") to holiday).takeIf { holiday.size >= 3 },
            (Ui.tr("⏱ 20 minutes or less") to short).takeIf { short.size >= 3 },
            (Ui.tr("🍿 Movie night: 90 minutes or less") to movies90).takeIf { movies90.size >= 3 },
        ) + themed
    }
    // Their own Top 10: what this kid watches most.
    val top10 = remember(everything) { everything.filter { it.viewCount + it.viewedLeafCount > 0 }.sortedByDescending { it.viewCount + it.viewedLeafCount }.take(10) }
    // Newest on the server: they get a "New" label.
    val fresh = remember(plex.kidsShows, plex.kidsMovies) { (plex.kidsShows.take(12) + plex.kidsMovies.take(12)).mapNotNull { it.ratingKey }.toSet() }
    val smartChannel = MyChannels.all.firstOrNull { it.id == SmartChannels.kidsId() }
    val favChannel = smartChannel ?: MyChannels.all.firstOrNull { it.id == "fav_" + AutoChannels.profileId() }
    val favShows = MyChannels.all.firstOrNull { it.id == "fav_" + AutoChannels.profileId() }
    // Favourite characters: the shows they watch most, each a big round button that opens everything with that character.
    val characters = remember(plex.kidsShows) { plex.kidsShows.sortedByDescending { it.viewedLeafCount + it.viewCount }.take(10) }
    var hub by remember { mutableStateOf<PlexItem?>(null) }
    val toBed = KidsGuard.minutesToBed()
    val calmShows = remember(everything, toBed != null) { if (toBed != null) everything.filter { KidsGuard.isCalm(it) }.take(30) else emptyList() }
    val books = remember(KidsAi.open) { if (KidsAi.available) KidsAi.shelf().take(12) else emptyList() }
    // 🎤 Say a show: what they say becomes one of their own shows, movies or channels, and it starts.
    val scope = rememberCoroutineScope()
    var heard by remember { mutableStateOf<String?>(null) }
    val listen = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        val said = r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return@rememberLauncherForActivityResult
        heard = Ui.tr("🔎 Looking for \"{0}\"…").replace("{0}", said)
        scope.launch {
            val hit = KidsVoice.find(said, if ("plex" in Kids.allowed) everything else emptyList(), if ("live" in Kids.allowed) chans else emptyList())
            when (hit) {
                is KidsVoice.Hit.Plex -> { heard = null; plex.resume(hit.item); onGoTab("LIBRARY") }
                is KidsVoice.Hit.Live -> { heard = null; onWatchChannel(hit.ch) }
                null -> heard = Ui.tr("🙈 I couldn't find that one. Try saying it again!")
            }
        }
    }
    val canTalk = "plex" in Kids.allowed || "live" in Kids.allowed
    var picking by remember { mutableStateOf(false) }
    if (picking) { KidPicker(plex, everything, tv) { picking = false }; return }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF3A1C8C), Color(0xFF1E4D9B), Color(0xFF0E3A5C))))) {
        KidSky()
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp)) {
            item {
                val (hello, sky) = greeting()
                Row(Modifier.fillMaxWidth().padding(horizontal = pad, vertical = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Bouncy(sky, if (tv) 56.sp else 42.sp)
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text("$hello${Profiles.active?.name?.let { ", $it" } ?: ""}!", color = Color.White, fontSize = if (tv) 40.sp else 28.sp, fontWeight = FontWeight.Black)
                        Text("What do you want to do today?", color = Color(0xDDFFFFFF), fontSize = if (tv) 20.sp else 16.sp)
                    }
                    if (canTalk) Text(Ui.tr("🎤 Say a show"), color = Color(0xFF3A1C00), fontWeight = FontWeight.Black, fontSize = if (tv) 20.sp else 16.sp,
                        modifier = Modifier.padding(end = 10.dp).focusRing(RoundedCornerShape(50), 1.1f).clip(RoundedCornerShape(50)).background(Color(0xFFFFE066))
                            .clickable { runCatching { listen.launch(android.content.Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                .putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, Ui.tr("What do you want to watch?"))) }
                                .onFailure { heard = Ui.tr("This TV can't listen. Ask a grown-up to help!") } }
                            .padding(horizontal = 18.dp, vertical = 10.dp))
                    if ("plex" in Kids.allowed && everything.size >= 6) Text(if (plex.kidSeeds.size >= 3) "❤" else "❤ " + Ui.tr("Pick favorites"),
                        color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 10.dp).focusRing(RoundedCornerShape(50), 1.08f)
                            .clip(RoundedCornerShape(50)).background(Color(0x55E53950)).clickable { picking = true }.padding(horizontal = 18.dp, vertical = 10.dp))
                    Text("🙂 Switch", color = Color.White, fontWeight = FontWeight.Bold, modifier = Modifier.focusRing(RoundedCornerShape(50), 1.08f).clip(RoundedCornerShape(50))
                        .background(Color(0x33FFFFFF)).clickable(onClick = onSwitchProfile).padding(horizontal = 18.dp, vertical = 10.dp))
                }
            }
            heard?.let { h -> item {
                Text(h, color = Color.White, fontWeight = FontWeight.Bold, fontSize = if (tv) 22.sp else 17.sp,
                    modifier = Modifier.padding(horizontal = pad, vertical = 4.dp).clip(RoundedCornerShape(22.dp)).background(Color(0x55101040))
                        .padding(horizontal = 20.dp, vertical = 12.dp))
            } }
            if (toBed != null) item {
                Row(Modifier.padding(horizontal = pad, vertical = 6.dp).clip(RoundedCornerShape(22.dp)).background(Color(0x55101040))
                    .padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("🌙", fontSize = if (tv) 34.sp else 26.sp)
                    Text(Ui.tr("Bedtime in {0} minutes. Time for something calm!").replace("{0}", "$toBed"), color = Color.White,
                        fontWeight = FontWeight.Bold, fontSize = if (tv) 22.sp else 17.sp, modifier = Modifier.padding(start = 12.dp))
                }
            }
            if (calmShows.size >= 3) item {
                KidRow(Ui.tr("🌙 Calm shows before bed"), pad) { items(calmShows) { m -> KidPoster(plex.poster(m), m.displayTitle, tv) { onOpenPlex(m) } } }
            }
            // Giant buttons for what they're allowed to use, with how much is in each.
            item {
                val tiles = listOfNotNull(
                    KidTileDef("📺", "Cartoons on TV", if (chans.isNotEmpty()) "${chans.size} channels" else "", "LIVE").takeIf { "live" in Kids.allowed },
                    KidTileDef("🗺", "What's on TV", "Pictures of every show", "KIDS:guide").takeIf { "live" in Kids.allowed },
                    KidTileDef("🍿", "Shows", if (plex.kidsShows.isNotEmpty()) "${plex.kidsShows.size} shows" else "", "LIBRARY").takeIf { "plex" in Kids.allowed },
                    KidTileDef("🎬", "Movies", if (plex.kidsMovies.isNotEmpty()) "${plex.kidsMovies.size} movies" else "", "LIBRARY").takeIf { "plex" in Kids.allowed },
                    KidTileDef("▶️", "Videos", "", "YOUTUBE").takeIf { "youtube" in Kids.allowed },
                    KidTileDef("🎮", "Games", "", "GAMES").takeIf { "games" in Kids.allowed },
                    KidTileDef("🎵", "Music", "Sing along", "MUSIC").takeIf { "music" in Kids.allowed },
                    KidTileDef("📚", "Story Time", "Make a book", "AI:story").takeIf { KidsAi.available },
                    KidTileDef("🦉", "Ask me anything", "Why is the sky blue?", "AI:ask").takeIf { KidsAi.available },
                )
                LazyRow(contentPadding = PaddingValues(horizontal = pad, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    items(tiles.size) { i ->
                        val t = tiles[i]
                        KidTile(t, KidColors[i % KidColors.size], tv) { when {
                            t.go.startsWith("AI:") -> KidsAi.open = t.go.removePrefix("AI:")
                            t.go == "KIDS:guide" -> KidsTv.guideOpen = true
                            t.go == "YOUTUBE" -> KidsTv.tubeOpen = true
                            else -> onGoTab(t.go) } }
                    }
                }
            }
            // Their own channel: the shows they watch most, playing like real TV.
            if (favChannel != null && "plex" in Kids.allowed) item {
                Row(Modifier.padding(horizontal = pad, vertical = 14.dp).fillMaxWidth().focusRing(RoundedCornerShape(26.dp), 1.03f).clip(RoundedCornerShape(26.dp))
                    .background(Brush.horizontalGradient(listOf(Color(0xFFFF6B6B), Color(0xFFFFB347), Color(0xFFFFE066))))
                    .clickable { MyChannels.watchFromLive?.invoke(favChannel) }.padding(horizontal = 24.dp, vertical = if (tv) 20.dp else 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Bouncy("⭐", if (tv) 46.sp else 36.sp)
                    Column(Modifier.weight(1f).padding(start = 16.dp)) {
                        Text(favChannel.name, color = Color(0xFF3A1C00), fontWeight = FontWeight.Black, fontSize = if (tv) 26.sp else 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (favChannel == smartChannel) "Your shows, non-stop, picked for this time of day" else "Your favorite shows, playing one after another", color = Color(0xCC3A1C00), fontSize = if (tv) 16.sp else 13.sp)
                    }
                    Text("▶ Watch", color = Color.White, fontWeight = FontWeight.Black, fontSize = if (tv) 22.sp else 17.sp,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(Color(0xFF3A1C8C)).padding(horizontal = 18.dp, vertical = 8.dp))
                }
            }
            if (characters.size >= 3 && "plex" in Kids.allowed) item {
                KidRow(Ui.tr("⭐ Your favorite characters"), pad) {
                    items(characters) { m ->
                        Column(Modifier.width(if (tv) 150.dp else 110.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(if (tv) 140.dp else 100.dp).focusRing(androidx.compose.foundation.shape.CircleShape, 1.12f)
                                .clip(androidx.compose.foundation.shape.CircleShape).background(Color(0x33FFFFFF)).clickable { hub = m }) {
                                plex.poster(m)?.let { AsyncImage(model = it, contentDescription = m.displayTitle, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                            }
                            Text(m.displayTitle, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                }
            }
            if ("live" in Kids.allowed) item {
                KidRow(if (Kids.focus.isNotEmpty()) "📺 ${Kids.focus} on TV right now" else Ui.tr("📺 Cartoons On Now"), pad) {
                    // Their own channel first, then the picture guide.
                    if (smartChannel != null && "plex" in Kids.allowed) item {
                        KidPoster(null, smartChannel.name, tv, wide = true) { MyChannels.watchFromLive?.invoke(smartChannel) }
                    }
                    if (favShows != null && "plex" in Kids.allowed) item {
                        KidPoster(null, "⭐ " + favShows.name, tv, wide = true) { MyChannels.watchFromLive?.invoke(favShows) }
                    }
                    if (chans.isNotEmpty()) item { KidPoster(null, "🗺 " + Ui.tr("See all"), tv, wide = true) { KidsTv.guideOpen = true } }
                    if (chans.isEmpty()) item { KidEmpty(when {
                        live.allChannels.isNotEmpty() -> "No kids channels found in your playlist."
                        live.loadState == "failed" -> "Couldn't load the channels. A grown-up can check Settings › Playlists."
                        Playlists.active == null -> "A grown-up needs to add a playlist first."
                        else -> "Loading channels…" }) }
                    items(chans) { ch -> KidChannelCard(live, ch, tv) { onWatchChannel(ch) } }
                }
            }
            if ("plex" in Kids.allowed) {
                val f = Kids.focus.takeIf { it.isNotEmpty() }?.let { "$it " } ?: ""
                item { KidRow("🍿 ${f}Cartoons & Shows", pad) { if (plex.kidsShows.isEmpty()) item { KidEmpty("No ${f}shows for this age on Plex yet.") }; items(plex.kidsShows.take(60)) { m -> KidPoster(plex.poster(m), m.displayTitle, tv) { onOpenPlex(m) } } } }
                if (top10.size >= 3) item {
                    KidRow(Ui.tr("🏆 Your Top 10"), pad) {
                        items(top10.size) { i -> val m = top10[i]
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text("${i + 1}", color = Color.White, fontWeight = FontWeight.Black, fontSize = if (tv) 90.sp else 64.sp, modifier = Modifier.padding(end = 2.dp))
                                KidPoster(plex.poster(m), m.displayTitle, tv) { onOpenPlex(m) }
                            }
                        }
                    }
                }
                // Rows of real episodes (Christmas, birthdays, pranks…): OK plays that episode.
                plex.kidsEpisodeRows.forEach { (name, eps) -> item {
                    KidRow(name, pad) { items(eps) { t -> t.item?.let { e ->
                        KidPoster(plex.landscape(e, 480) ?: t.poster, t.title, tv, wide = true, badge = t.subtitle.ifEmpty { null }) { plex.resume(e); onGoTab("LIBRARY") }
                    } } }
                } }
                plex.kidsAiRows.forEach { (name, list) -> item { KidRow(name, pad) { items(list) { m ->
                    KidPoster(plex.poster(m), m.displayTitle, tv) { onOpenPlex(m) }
                } } } }
                plex.kidsMdbRows.forEach { (name, list) -> item { KidRow(name, pad) { items(list) { m ->
                    KidPoster(plex.poster(m), m.displayTitle, tv) { onOpenPlex(m) }
                } } } }
                shelves.forEach { (name, list) -> item { KidRow(name, pad) { items(list) { m ->
                    KidPoster(plex.poster(m), m.displayTitle, tv, badge = if (m.ratingKey in fresh) Ui.tr("Recently added") else null) { onOpenPlex(m) }
                } } } }
                item { KidRow("🎬 ${f}Movies", pad) { if (plex.kidsMovies.isEmpty()) item { KidEmpty("No ${f}movies for this age on Plex yet.") }; items(plex.kidsMovies.take(60)) { m -> KidPoster(plex.poster(m), m.displayTitle, tv) { onOpenPlex(m) } } } }
            }
            if (books.isNotEmpty()) item {
                KidRow("📖 My story books", pad) {
                    items(books.size) { i ->
                        val b = books[i]
                        Column(Modifier.width(if (tv) 170.dp else 130.dp).height(if (tv) 200.dp else 160.dp).focusRing(RoundedCornerShape(18.dp), 1.1f).clip(RoundedCornerShape(18.dp))
                            .background(Brush.verticalGradient(listOf(KidColors[(i + 2) % KidColors.size], KidColors[(i + 3) % KidColors.size])))
                            .clickable { KidsAi.open = "story" }.padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
                            Text("📖", fontSize = 40.sp)
                            Text(b.title, color = Color.White, fontWeight = FontWeight.Black, maxLines = 3, overflow = TextOverflow.Ellipsis, fontSize = if (tv) 18.sp else 15.sp)
                        }
                    }
                }
            }
            if ("youtube" in Kids.allowed) item {
                KidRow(Ui.tr("▶️ YouTube Kids"), pad) {
                    if (tube.feed.isNotEmpty()) item { KidPoster(null, "▶️ " + Ui.tr("See all"), tv, wide = true) { KidsTv.tubeOpen = true } }
                    if (tube.feed.isEmpty()) item { KidEmpty(if (Kids.activeTube.isEmpty()) "A grown-up can pick video channels in Settings > Kid Mode." else "Loading videos…") }
                    items(tube.feed.take(40)) { v -> TubeCard(v, if (tv) 260.dp else 200.dp) { onOpenTube(v) } }
                }
            }
        }
        if (KidsTv.guideOpen) KidsGuideScreen(live, onWatch = { KidsTv.guideOpen = false; onWatchChannel(it) }) { KidsTv.guideOpen = false }
        if (KidsTv.tubeOpen) KidsTubeHub(tube, onOpen = { KidsTv.tubeOpen = false; onOpenTube(it) }) { KidsTv.tubeOpen = false }
        LaunchedEffect(Unit) { if ("youtube" in Kids.allowed) KidsTv.seedDefaults() }
        hub?.let { show -> CharacterHub(show, everything, chans, live, plex, tv, onClose = { hub = null },
            onOpenPlex = { hub = null; onOpenPlex(it) }, onWatchChannel = { hub = null; onWatchChannel(it) }) }
    }
}

/**
 * One character's world in big buttons: their show, every movie with them in the title, and any kids channel showing
 * them right now. For kids who can't read the rows yet.
 */
@Composable
private fun CharacterHub(show: PlexItem, everything: List<PlexItem>, chans: List<Channel>, live: LiveViewModel, plex: PlexViewModel, tv: Boolean,
                         onClose: () -> Unit, onOpenPlex: (PlexItem) -> Unit, onWatchChannel: (Channel) -> Unit) {
    val name = show.displayTitle.substringBefore(":").substringBefore(" (").trim()
    val word = Regex("(?i)\\b" + Regex.escape(name) + "\\b")
    val more = remember(show, everything) { everything.filter { it.ratingKey != show.ratingKey && word.containsMatchIn(it.title) } }
    val onTv = remember(show, chans) { chans.filter { ch -> live.nowNext(ch).first?.title?.let { word.containsMatchIn(it) } == true } }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF3A1C8C), Color(0xFF1E4D9B)))).padding(if (tv) 40.dp else 18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, color = Color.White, fontSize = if (tv) 40.sp else 28.sp, fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
                Text("✕", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black, modifier = Modifier.focusRing(androidx.compose.foundation.shape.CircleShape)
                    .clip(androidx.compose.foundation.shape.CircleShape).background(Color(0x33FFFFFF)).clickable(onClick = onClose).padding(horizontal = 16.dp, vertical = 6.dp))
            }
            LazyRow(contentPadding = PaddingValues(vertical = 20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                item { KidPoster(plex.poster(show), Ui.tr("All episodes"), tv) { onOpenPlex(show) } }
                items(onTv) { ch -> KidChannelCard(live, ch, tv) { onWatchChannel(ch) } }
                items(more) { m -> KidPoster(plex.poster(m), m.displayTitle, tv) { onOpenPlex(m) } }
            }
            if (onTv.isEmpty() && more.isEmpty()) Text(Ui.tr("Pick the big picture to watch!"), color = Color(0xCCFFFFFF), fontSize = 18.sp)
        }
    }
}

private data class KidTileDef(val icon: String, val label: String, val sub: String, val go: String)

/** A giant colourful button; its picture wiggles when it's selected. */
@Composable
private fun KidTile(t: KidTileDef, color: Color, tv: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val wiggle = rememberInfiniteTransition(label = "wiggle")
    val angle by wiggle.animateFloat(-8f, 8f, infiniteRepeatable(tween(260), RepeatMode.Reverse), label = "a")
    Column(Modifier.size(if (tv) 210.dp else 150.dp, if (tv) 180.dp else 132.dp)
        .onFocusChanged { focused = it.hasFocus }
        .focusRing(RoundedCornerShape(28.dp), 1.12f).clip(RoundedCornerShape(28.dp))
        .background(Brush.linearGradient(listOf(color, color.copy(red = color.red * 0.75f, green = color.green * 0.75f, blue = (color.blue * 0.75f + 0.2f).coerceAtMost(1f)))))
        .clickable(onClick = onClick).padding(12.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(t.icon, fontSize = if (tv) 64.sp else 46.sp, modifier = Modifier.graphicsLayer { rotationZ = if (focused) angle else 0f; scaleX = if (focused) 1.15f else 1f; scaleY = scaleX })
        Text(t.label, color = Color.White, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, fontSize = if (tv) 22.sp else 16.sp, maxLines = 2)
        if (t.sub.isNotEmpty()) Text(t.sub, color = Color(0xE6FFFFFF), fontSize = if (tv) 14.sp else 12.sp, textAlign = TextAlign.Center, maxLines = 1)
    }
}

/** An emoji that gently bobs up and down. */
@Composable
private fun Bouncy(emoji: String, size: androidx.compose.ui.unit.TextUnit) {
    val t = rememberInfiniteTransition(label = "bob")
    val y by t.animateFloat(0f, -10f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "y")
    Text(emoji, fontSize = size, modifier = Modifier.graphicsLayer { translationY = y })
}

/** Faint stars and clouds drifting behind everything. */
@Composable
private fun KidSky() {
    val t = rememberInfiniteTransition(label = "sky")
    val drift by t.animateFloat(0f, 1f, infiniteRepeatable(tween(24_000, easing = LinearEasing), RepeatMode.Reverse), label = "d")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = maxWidth; val h = maxHeight
        listOf(Triple("⭐", 0.08f, 0.18f), Triple("☁️", 0.62f, 0.08f), Triple("✨", 0.88f, 0.42f), Triple("🌟", 0.30f, 0.70f), Triple("☁️", 0.80f, 0.85f), Triple("⭐", 0.50f, 0.50f)).forEachIndexed { i, (e, x, y) ->
            Text(e, fontSize = 48.sp, modifier = Modifier.offset(x = w * (x + (if (i % 2 == 0) drift else -drift) * 0.05f), y = h * y).graphicsLayer { alpha = 0.12f })
        }
    }
}

@Composable
private fun KidChannelCard(live: LiveViewModel, ch: Channel, tv: Boolean, onClick: () -> Unit) {
    GuideOnDemand(live, ch)
    val (now, next) = live.nowNext(ch)
    Column(Modifier.width(if (tv) 240.dp else 180.dp).focusRing(RoundedCornerShape(20.dp), 1.08f).clip(RoundedCornerShape(20.dp))
        .background(Color(0x2EFFFFFF)).clickable(onClick = onClick).padding(10.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)).background(Color.White), contentAlignment = Alignment.Center) {
            if (ch.logo != null) AsyncImage(model = ch.logo, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(12.dp))
            else Text(live.nameOf(ch), color = Color.Black, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text("● LIVE", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black, modifier = Modifier.align(Alignment.TopStart).padding(6.dp)
                .clip(RoundedCornerShape(50)).background(Color(0xFFE53935)).padding(horizontal = 7.dp, vertical = 2.dp))
        }
        Text(now?.title ?: live.nameOf(ch), color = Color.White, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp))
        if (next != null) Text("Next: ${next.title}", color = Color(0xB3FFFFFF), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun KidRow(title: String, pad: androidx.compose.ui.unit.Dp, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    Column(Modifier.padding(top = 20.dp)) {
        Text(title, color = Color.White, fontWeight = FontWeight.Black, fontSize = 26.sp, modifier = Modifier.padding(horizontal = pad))
        LazyRow(contentPadding = PaddingValues(horizontal = pad, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun KidEmpty(text: String) {
    Text(text, color = Color(0xCCFFFFFF), modifier = Modifier.padding(8.dp))
}

@Composable
private fun KidPoster(img: String?, title: String, tv: Boolean, wide: Boolean = false, badge: String? = null, onClick: () -> Unit) {
    val w = if (wide) (if (tv) 300.dp else 220.dp) else if (tv) 160.dp else 118.dp
    Column(Modifier.width(w)) {
        Box(Modifier.width(w).aspectRatio(if (wide) 16f / 9f else 2f / 3f).focusRing(RoundedCornerShape(22.dp), 1.12f).clip(RoundedCornerShape(22.dp))
            .background(Color(0x33FFFFFF)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
            Text(title, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(6.dp))
            if (img != null) AsyncImage(model = img, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            if (wide) Text("▶", color = Color.White, fontSize = 28.sp, modifier = Modifier.clip(RoundedCornerShape(50)).background(Color(0x88000000)).padding(horizontal = 14.dp, vertical = 4.dp))
            badge?.let { Text(it, color = Color.White, fontWeight = FontWeight.Black, fontSize = 12.sp, maxLines = 1,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFFE53950)).padding(horizontal = 8.dp, vertical = 2.dp)) }
        }
        Text(title, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 12.dp))
    }
}

/**
 * "Pick your favorites" for a child: posters of shows and movies already allowed for them, tap to choose (3 or more).
 * Saved for this child on this device only (never sent to Trakt); their AI rows are built from it.
 */
@Composable
private fun KidPicker(plex: PlexViewModel, all: List<PlexItem>, tv: Boolean, onClose: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onClose)
    val chosen = remember { mutableStateListOf<String>().apply { addAll(plex.kidSeeds) } }
    val pool = remember(all) { all.filter { Kids.safe(it) }.distinctBy { it.ratingKey }.take(120) }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF3A1C8C), Color(0xFF1E4D9B))))) {
        Column(Modifier.fillMaxSize().padding(horizontal = if (tv) 40.dp else 16.dp)) {
            Text(Ui.tr("Pick your favorites!"), color = Color.White, fontWeight = FontWeight.Black, fontSize = if (tv) 36.sp else 26.sp,
                modifier = Modifier.padding(top = 20.dp))
            Text(Ui.tr("Tap 3 or more shows and movies you love."), color = Color(0xDDFFFFFF), fontSize = if (tv) 18.sp else 15.sp,
                modifier = Modifier.padding(bottom = 12.dp))
            androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                androidx.compose.foundation.lazy.grid.GridCells.Adaptive(if (tv) 150.dp else 105.dp), Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(bottom = 90.dp)) {
                items(pool.size, key = { pool[it].ratingKey?.let { k -> "k:$k" } ?: "i:$it" }) { i ->   // a position "3" could equal a Plex ID "3"
                    val m = pool[i]; val k = m.ratingKey ?: return@items
                    val on = k in chosen
                    Box(Modifier.aspectRatio(2f / 3f).focusRing(RoundedCornerShape(18.dp), 1.08f).clip(RoundedCornerShape(18.dp))
                        .background(Color(0x33FFFFFF)).clickable { if (on) chosen.remove(k) else chosen.add(k) }, contentAlignment = Alignment.Center) {
                        Text(m.displayTitle, color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(6.dp))
                        plex.poster(m)?.let { AsyncImage(model = it, contentDescription = m.displayTitle, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
                        if (on) Box(Modifier.fillMaxSize().background(Color(0x66E53950)), contentAlignment = Alignment.Center) { Text("❤", fontSize = 40.sp) }
                    }
                }
            }
        }
        val ready = chosen.size >= 3
        Text(if (ready) Ui.tr("Done") + " ❤ ${chosen.size}" else Ui.tr("Pick {0} more").replace("{0}", "${3 - chosen.size}"),
            color = if (ready) Color(0xFF3A1C00) else Color.White, fontWeight = FontWeight.Black, fontSize = if (tv) 22.sp else 18.sp,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 20.dp).focusRing(RoundedCornerShape(50), 1.08f).clip(RoundedCornerShape(50))
                .background(if (ready) Color(0xFFFFE066) else Color(0x55FFFFFF))
                .clickable { if (ready) { plex.saveKidSeeds(chosen.toList()); onClose() } }.padding(horizontal = 30.dp, vertical = 14.dp))
    }
}
