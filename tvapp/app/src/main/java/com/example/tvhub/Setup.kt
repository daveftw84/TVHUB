package com.example.tvhub

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

/**
 * Setup: every account TV Hub can use, in one place. The wizard walks through them one at a time after the welcome
 * tips (each step says what it adds and what you need, and every step can be skipped); the Setup page lists them all
 * with what's connected. Leaving the wizard with neither Live TV nor Plex added lands on the Setup page, and so does
 * every start until one of them is added. Never shown to kids profiles.
 */
object SetupUi {
    var wizard by mutableStateOf(false)
    var page by mutableStateOf(false)
    var step by mutableStateOf(SetupStep.WELCOME)
    /** Screenshot tests: show every section even with nothing signed in. */
    var showAll = false

    /** Live TV has a playlist (Xtream Codes, M3U link or file). */
    val hasLive: Boolean get() = showAll || Playlists.all.isNotEmpty()

    fun open(at: SetupStep = SetupStep.WELCOME) { step = at; wizard = true }
}

enum class SetupStep(val icon: String, val title: String, val what: String, val need: String) {
    WELCOME("👋", "Let's set up TV Hub",
        "TV Hub plays your own things: your IPTV provider's channels, your Plex server, your game library. Connect what you use; each step says what it adds.",
        "Skip anything you don't use. You can come back any time from Settings › Setup."),
    LIVE("📺", "Live TV",
        "Your IPTV provider's channels with a TV guide, catch-up, recordings, MultiView and the Sports tab.",
        "Your provider's Xtream Codes login (server, username and password) or an M3U playlist link. Live TV, the Guide and Sports appear once one is added."),
    PLEX("🎬", "Plex · Movies & TV shows",
        "Your Plex server's movies and shows: Continue Watching, rows of what's on your server, skip intro, downloads and profiles.",
        "A Plex account. You sign in on your phone with a 4-letter code, so TV Hub never sees your password. Movies & TV shows appear once you're signed in."),
    TRAKT("✔", "Trakt",
        "Remembers what you watch everywhere: Up Next, a calendar of new episodes, your watchlist and recommendations, across Plex, Live TV and streaming apps.",
        "A free trakt.tv account. Sign in with a code on your phone."),
    ROMM("🕹", "RomM · Games",
        "Your RomM game library on the TV: browse by console, download and play, with saves synced back to RomM.",
        "Your RomM server's address and a pairing code from RomM › Client API Tokens."),
    YOUTUBE("▶", "YouTube",
        "Brings your subscriptions, liked videos and playlists into the YouTube tab. Videos play without ads either way.",
        "A Google account (read-only). Optional: you can follow channels inside TV Hub with no account."),
    AI("✨", "Claude AI",
        "Ask TV Hub anything, AI Picks rows on Home, live translation, Story Time for kids and smarter sports channel matching.",
        "Your own Anthropic API key from console.anthropic.com › API keys (usage is billed to you, usually cents). Not needed if TV Hub for Windows is paired: the PC's key is used."),
    EXTRAS("⇄", "Requests & ratings",
        "Request missing movies and shows (Seerr), more ratings (MDBList), better artwork (Fanart.tv, TMDB) and Twitch.",
        "Each service's own free key. All optional."),
    TASTE("❤", "Pick 3 you like",
        "Choose a few movies and shows you love. Your Movies, TV Shows and Home rows are built around them from the start: Top picks for you, and Because you picked…",
        "Pick 3 or more. Signed in to Trakt, they're rated there too. Change them any time with Your picks in Movies or TV Shows."),
    DONE("✓", "You're all set",
        "Everything you connected now has its own section. Sections for things you skipped stay hidden until you add them.",
        "Change any of these later in Settings › Setup."),
}

/** Whether [step]'s account is connected. */
@Composable
private fun connected(step: SetupStep, plex: PlexViewModel, games: GamesViewModel): Boolean = when (step) {
    SetupStep.LIVE -> Playlists.all.isNotEmpty()
    SetupStep.PLEX -> plex.hasAccount
    SetupStep.TRAKT -> TraktAccount.signedIn
    SetupStep.ROMM -> games.rommConnected
    SetupStep.YOUTUBE -> GoogleAccount.signedIn
    SetupStep.AI -> Opt.str("anthropic_key", "").isNotBlank() || PcHub.paired
    SetupStep.EXTRAS -> listOf("seerr_url", "mdblist_key", Fanart.KEY, Tmdb.KEY).any { Opt.str(it, "").isNotBlank() }
    SetupStep.TASTE -> Taste.picked
    else -> false
}

private val Bg = Color(0xFF0B0B0C)
private val Card = Color(0xFF18181B)
private val Dim = Color(0xFFA3A3A8)
private val Ok = Color(0xFF8BC34A)

/** Closing the wizard (finished or cancelled): the Setup page unless Live TV or Plex was added. */
private fun leaveWizard(plex: PlexViewModel) {
    SetupUi.wizard = false
    Opt.set("setup_seen", true)
    if (!SetupUi.hasLive && !plex.hasAccount) SetupUi.page = true
}

@Composable
fun SetupWizard(live: LiveViewModel, plex: PlexViewModel) {
    val ctx = LocalContext.current
    val tv = rememberIsTv()
    val games: GamesViewModel = viewModel()
    remember { TraktAccount.load(ctx); GoogleAccount.load(ctx); true }
    val steps = SetupStep.values()
    val step = SetupUi.step
    val i = step.ordinal
    fun go(to: Int) { SetupUi.step = steps[to.coerceIn(0, steps.lastIndex)] }
    BackHandler { if (i > 0) go(i - 1) else leaveWizard(plex) }
    val first = remember { FocusRequester() }
    val next = remember { FocusRequester() }
    val scroll = rememberScrollState()
    LaunchedEffect(step) {
        scroll.scrollTo(0)
        kotlinx.coroutines.delay(200)
        if (runCatching { first.requestFocus() }.isFailure) runCatching { next.requestFocus() }
    }
    val done = connected(step, plex, games)
    Box(Modifier.fillMaxSize().background(Bg)) {
        Column(Modifier.fillMaxSize()) {
            // Where you are: one dot per step, the current one wide.
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Setup", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Color.White)
                if (i in 1 until steps.lastIndex) Text("   " + Ui.tr("Step {0} of {1}", "$i", "${steps.size - 2}"), color = Dim)
                Spacer(Modifier.weight(1f))
                steps.forEachIndexed { n, _ ->
                    Box(Modifier.padding(3.dp).height(8.dp).width(if (n == i) 24.dp else 8.dp).clip(RoundedCornerShape(50))
                        .background(if (n <= i) Color(0xFFE53950) else Color(0xFF3A3A3F)))
                }
                Spacer(Modifier.width(16.dp))
                TextButton(onClick = { leaveWizard(plex) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Exit setup", color = Dim) }
            }
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(horizontal = if (tv) 64.dp else 20.dp)) {
                val head: @Composable (Modifier) -> Unit = { m ->
                    Column(m) {
                        Box(Modifier.size(if (tv) 96.dp else 72.dp).clip(RoundedCornerShape(24.dp)).background(Color(0xFF26272B)), contentAlignment = Alignment.Center) {
                            Text(step.icon, style = MaterialTheme.typography.displaySmall)
                        }
                        Spacer(Modifier.height(16.dp))
                        Text(step.title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = Color.White)
                        if (done) Text("✓ Connected", color = Ok, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                        Spacer(Modifier.height(12.dp))
                        Text(step.what, style = MaterialTheme.typography.titleMedium, color = Color.White)
                        Spacer(Modifier.height(10.dp))
                        Text(step.need, style = MaterialTheme.typography.bodyMedium, color = Dim)
                    }
                }
                val body: @Composable (Modifier) -> Unit = { m ->
                    Column(m, verticalArrangement = Arrangement.spacedBy(10.dp)) { StepBody(step, live, plex, games, first) }
                }
                if (tv) Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(48.dp)) {
                    head(Modifier.weight(0.42f))
                    body(Modifier.weight(0.58f))
                } else Column(Modifier.padding(bottom = 24.dp)) {
                    head(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(20.dp))
                    body(Modifier.fillMaxWidth())
                }
            }
            Row(Modifier.fillMaxWidth().background(Color(0xFF121214)).padding(horizontal = 24.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (i > 0) OutlinedButton(onClick = { go(i - 1) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Back") }
                Spacer(Modifier.weight(1f))
                when (step) {
                    SetupStep.WELCOME -> Button(onClick = { go(i + 1) }, modifier = Modifier.focusRequester(next).focusRing(ButtonShape)) { Text("Start") }
                    SetupStep.DONE -> Button(onClick = { leaveWizard(plex) }, modifier = Modifier.focusRequester(next).focusRing(ButtonShape)) { Text("Start using TV Hub") }
                    else -> Button(onClick = { go(i + 1) }, modifier = Modifier.focusRequester(next).focusRing(ButtonShape)) {
                        Text(if (done) "Next" else "Skip")
                    }
                }
            }
        }
    }
}

/** What each step lets you do: the sign-in itself, right there. [first] goes on the step's main button. */
@Composable
private fun StepBody(step: SetupStep, live: LiveViewModel, plex: PlexViewModel, games: GamesViewModel, first: FocusRequester) {
    val ctx = LocalContext.current
    when (step) {
        SetupStep.WELCOME -> {
            Text("Choose one to jump to it, or press Start to go through them in order.", style = MaterialTheme.typography.bodySmall, color = Dim)
            listOf(SetupStep.LIVE, SetupStep.PLEX, SetupStep.TRAKT, SetupStep.ROMM, SetupStep.YOUTUBE, SetupStep.AI, SetupStep.EXTRAS, SetupStep.TASTE).forEach { s ->
                // Each one opens its own step.
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).focusRing(RoundedCornerShape(12.dp))
                    .clickable { SetupUi.step = s }.padding(horizontal = 14.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(s.icon, modifier = Modifier.width(40.dp), style = MaterialTheme.typography.titleLarge)
                    Column(Modifier.weight(1f)) {
                        Text(s.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = Color.White)
                        Text(s.what, style = MaterialTheme.typography.bodySmall, color = Dim, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
            }
        }
        SetupStep.LIVE -> {
            // The same playlist manager as Settings: type it here, or scan the QR code and type it on your phone.
            Column(Modifier.focusRequester(first)) { PlaylistsManager(live, compact = true) }
        }
        SetupStep.PLEX -> PlexStep(plex, first)
        SetupStep.TRAKT -> {
            val scope = rememberCoroutineScope()
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { TraktAccountSection(scope) }
        }
        SetupStep.ROMM -> {
            var url by remember { mutableStateOf(games.rommUrl) }
            var code by remember { mutableStateOf("") }
            if (games.rommConnected) {
                Text("Connected to ${games.rommUrl}", color = Ok)
                OutlinedButton(onClick = { games.disconnectRomm() }, modifier = Modifier.focusRequester(first).focusRing(ButtonShape)) { Text("Disconnect") }
            } else {
                Text("In RomM's web page open Client API Tokens, create a token (read permissions, plus assets.write, roms.user.write, " +
                    "collections.write and devices.write for save sync), choose Pair and type the 8-digit code here within 5 minutes.",
                    style = MaterialTheme.typography.bodySmall, color = Dim)
                OutlinedTextField(url, { url = it }, singleLine = true, label = { Text("RomM address, e.g. http://192.168.1.50:8080") },
                    modifier = Modifier.fillMaxWidth().focusRequester(first))
                OutlinedTextField(code, { code = it }, singleLine = true, label = { Text("Pairing code") }, modifier = Modifier.fillMaxWidth())
                Button(onClick = { games.connectRomm(url, code) }, enabled = !games.rommBusy, modifier = Modifier.focusRing(ButtonShape)) {
                    Text(if (games.rommBusy) "Connecting…" else "Connect")
                }
            }
            games.notice?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Dim) }
            Text("No RomM? The Games tab also plays game files on this device and has cloud gaming.", style = MaterialTheme.typography.bodySmall, color = Dim)
        }
        SetupStep.YOUTUBE -> {
            val tube: YouTubeViewModel = viewModel()
            var open by remember { mutableStateOf(false) }
            if (GoogleAccount.signedIn) Text("Signed in" + (GoogleAccount.name?.let { " as $it" } ?: ""), color = Ok)
            Button(onClick = { open = true }, modifier = Modifier.focusRequester(first).focusRing(ButtonShape)) {
                Text(if (GoogleAccount.signedIn) "Manage YouTube account" else "Sign in with Google")
            }
            if (open) GoogleSignInDialog(tube) { open = false }
        }
        SetupStep.AI -> {
            var key by remember { mutableStateOf(Opt.str("anthropic_key", "")) }
            if (PcHub.paired) Text("TV Hub for Windows is paired: its key is used, so you can skip this.", color = Ok)
            OutlinedTextField(key, { key = it; Opt.set("anthropic_key", it.trim()) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), label = { Text("Anthropic API key") },
                modifier = Modifier.fillMaxWidth().focusRequester(first))
            Text("Only titles and viewing habits are sent, never your sign-ins. A Claude.ai chat subscription can't be used by other apps, so it's an API key.",
                style = MaterialTheme.typography.bodySmall, color = Dim)
        }
        SetupStep.EXTRAS -> {
            Column(Modifier.focusRequester(first)) { ServicesPage { SetupUi.step = SetupStep.TRAKT } }
        }
        SetupStep.TASTE -> {
            val who = Profiles.active?.name?.takeIf { it.isNotBlank() }
            Text(if (who != null) Ui.tr("{0}, select 3 or more you like.", who) else Ui.tr("Select 3 or more you like."),
                style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = Color.White)
            Text(Ui.tr("This helps us find TV shows and movies you'll love. Select the ones you like."), color = Dim)
            TastePicker(plex, if (rememberIsTv()) 4 else 3) { SetupUi.step = SetupStep.DONE }
        }
        SetupStep.DONE -> {
            SetupStep.values().filter { it != SetupStep.WELCOME && it != SetupStep.DONE }.forEach { s ->
                val on = connected(s, plex, games)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).focusRing(RoundedCornerShape(12.dp))
                    .clickable { SetupUi.step = s }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(s.icon, modifier = Modifier.width(40.dp), style = MaterialTheme.typography.titleLarge)
                    Text(s.title, style = MaterialTheme.typography.titleSmall, color = Color.White, modifier = Modifier.weight(1f))
                    Text(if (on) "✓ Connected" else "Skipped", color = if (on) Ok else Dim, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/** Plex sign-in with the 4-letter code at plex.tv/link (the password never touches TV Hub). */
@Composable
private fun PlexStep(plex: PlexViewModel, first: FocusRequester) {
    val ctx = LocalContext.current
    val tv = rememberIsTv()
    when (val s = plex.state) {
        is PlexState.WaitingForCode -> {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                val qr = remember { SetupServer.qr("https://plex.tv/link") }
                Image(qr, contentDescription = "QR code for plex.tv/link", modifier = Modifier.size(170.dp).clip(RoundedCornerShape(10.dp)))
                Column {
                    Text("1. Scan with your phone, or go to")
                    Text("plex.tv/link", style = MaterialTheme.typography.headlineSmall, color = Color(0xFFE5A00D), fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("2. Enter this code")
                    Text(s.code, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Black, color = Color.White)
                    Text("This page continues by itself once you're in.", style = MaterialTheme.typography.bodySmall, color = Dim)
                }
            }
            if (!tv) Button(onClick = {
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Plex code", s.code))
                runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://plex.tv/link"))) }
            }, modifier = Modifier.focusRequester(first).focusRing(ButtonShape)) { Text("Copy code & open Plex") }
            else OutlinedButton(onClick = { plex.signIn() }, modifier = Modifier.focusRequester(first).focusRing(ButtonShape)) { Text("Get a new code") }
        }
        PlexState.Loading -> Text("Connecting to your Plex server…")
        PlexState.Ready -> {
            Text("Signed in · ${plex.server?.name ?: "Plex"}", color = Ok, style = MaterialTheme.typography.titleMedium)
            Text("Pick a different server or Plex Home user any time in Settings › Plex Server.", style = MaterialTheme.typography.bodySmall, color = Dim)
            OutlinedButton(onClick = { plex.signOut() }, modifier = Modifier.focusRequester(first).focusRing(ButtonShape)) { Text("Sign out") }
        }
        is PlexState.Failed -> {
            Text(s.message, color = Color(0xFFFFB4AB))
            Button(onClick = { plex.retry() }, modifier = Modifier.focusRequester(first).focusRing(ButtonShape)) { Text("Try again") }
        }
        PlexState.SignedOut -> Button(onClick = { plex.signIn() }, modifier = Modifier.focusRequester(first).focusRing(ButtonShape)) { Text("Sign in to Plex") }
    }
}

/**
 * The Setup page: every account with what's connected, a way into the wizard at any step, and two optional PayPal
 * tips (movies, TV shows). Shown when the wizard is left with nothing to watch yet, on each start until Live TV or
 * Plex is added, and from Settings › Setup.
 */
@Composable
fun SetupPage(plex: PlexViewModel) {
    val ctx = LocalContext.current
    val tv = rememberIsTv()
    val games: GamesViewModel = viewModel()
    remember { TraktAccount.load(ctx); GoogleAccount.load(ctx); true }
    var qr by remember { mutableStateOf<Pair<String, String>?>(null) }   // tip label, url
    BackHandler { SetupUi.page = false }
    val start = remember { FocusRequester() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(200); runCatching { start.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Bg)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = if (tv) 64.dp else 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Setup", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = Color.White)
            Text(if (!SetupUi.hasLive && !plex.hasAccount) "Add Live TV or Plex to start watching. Each account you connect adds its own section to TV Hub."
                else "Each account you connect adds its own section to TV Hub.", style = MaterialTheme.typography.bodyMedium, color = Dim)
            Button(onClick = { SetupUi.open() }, modifier = Modifier.focusRequester(start).focusRing(ButtonShape)) { Text("Run the setup wizard") }
            Spacer(Modifier.height(4.dp))
            SetupStep.values().filter { it != SetupStep.WELCOME && it != SetupStep.DONE }.forEach { s ->
                val on = connected(s, plex, games)
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Card).focusRing(RoundedCornerShape(14.dp))
                    .clickable { SetupUi.open(s) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(s.icon, modifier = Modifier.width(48.dp), style = MaterialTheme.typography.headlineSmall)
                    Column(Modifier.weight(1f)) {
                        Text(s.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Color.White)
                        Text(s.what, style = MaterialTheme.typography.bodySmall, color = Dim, maxLines = 2)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(if (on) "✓ Connected" else "Set up ›", color = if (on) Ok else Color(0xFF7FA6FF), style = MaterialTheme.typography.labelLarge)
                }
            }
            // Optional tips. Unlock nothing; kids never see this page.
            if (Donate.configured(ctx)) {
                Spacer(Modifier.height(10.dp))
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Card).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Support TV Hub (optional)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Text("TV Hub is free and always will be. If you enjoy your movies and shows here, you can leave a tip through PayPal. It unlocks nothing.",
                        style = MaterialTheme.typography.bodySmall, color = Dim)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf("🎬  Movies" to "Movies", "📺  TV Shows" to "TV Shows").forEach { (label, feature) ->
                            OutlinedButton(onClick = {
                                if (tv) qr = feature to (Donate.url(ctx, feature) ?: "").also { Donate.tap(feature) } else Donate.open(ctx, feature)
                            }, modifier = Modifier.focusRing(ButtonShape)) { Text(label) }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = { SetupUi.page = false }, modifier = Modifier.focusRing(ButtonShape)) { Text("Continue to TV Hub  ▸") }
        }
    }
    qr?.let { (label, url) ->
        AlertDialog(onDismissRequest = { qr = null },
            confirmButton = { TextButton(onClick = { qr = null }, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") } },
            title = { Text("Tip for $label") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val img = remember(url) { runCatching { SetupServer.qr(url, 420) }.getOrNull() }
                    if (img != null) Image(img, contentDescription = "Scan to donate", modifier = Modifier.size(220.dp).clip(RoundedCornerShape(8.dp)))
                    Spacer(Modifier.height(8.dp))
                    Text("Scan with your phone's camera to tip with PayPal. Thank you!", style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                }
            })
    }
}
