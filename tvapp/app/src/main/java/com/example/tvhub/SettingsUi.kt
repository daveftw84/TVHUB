package com.example.tvhub

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** App options (one place, read anywhere). */
object Opt {
    private lateinit var p: SharedPreferences
    /** Bumped on every change so screens that read options redraw. */
    var version by mutableStateOf(0)
        private set

    fun init(ctx: Context) { if (!::p.isInitialized) p = ctx.applicationContext.getSharedPreferences("tvhub", Context.MODE_PRIVATE); BuiltInKeys.load(ctx) }
    fun prefs(): SharedPreferences? = if (::p.isInitialized) p else null

    // Each option has its own change counter: a screen redraws when an option it read changes, not on every write
    // anywhere (the tab you're on, a minute of kids time…), which redrew the whole app on slow TV boxes.
    private val keyVersions = java.util.concurrent.ConcurrentHashMap<String, androidx.compose.runtime.MutableIntState>()
    private var allVersion by androidx.compose.runtime.mutableIntStateOf(0)
    private fun watch(key: String) { allVersion; keyVersions.getOrPut(key) { androidx.compose.runtime.mutableIntStateOf(0) }.intValue }
    fun bool(key: String, def: Boolean): Boolean { watch(key); return p.getBoolean(key, def) }
    fun str(key: String, def: String): String { watch(key); return p.getString(key, def) ?: def }
    fun int(key: String, def: Int): Int { watch(key); return p.getInt(key, def) }
    fun float(key: String, def: Float): Float { watch(key); return p.getFloat(key, def) }
    fun set(key: String, v: Any?) {
        p.edit().apply {
            when (v) {
                is Boolean -> putBoolean(key, v)
                is String -> putString(key, v)
                is Int -> putInt(key, v)
                is Float -> putFloat(key, v)
                is Set<*> -> putStringSet(key, v.map { it.toString() }.toSet())
                null -> remove(key)
            }
            // Remember which keys are app options, so "Reset Settings" can clear just those.
            if (key != "opt_keys") putStringSet("opt_keys", (p.getStringSet("opt_keys", emptySet()) ?: emptySet()) + key)
        }.apply()
        keyVersions[key]?.let { it.intValue++ }
        version++
    }

    /** Redraw screens after settings were written behind Opt's back (restores, the PC hub). */
    fun bump() { version++; allVersion++ }

    /** Settings > Advanced > Reset Settings: every option back to its default (playlists, logins and favorites stay). */
    fun resetAll() {
        val keys = p.getStringSet("opt_keys", emptySet()).orEmpty()
        p.edit().apply { keys.forEach { remove(it) }; remove("opt_keys") }.apply()
        version++
    }

    /** All settings as JSON, without logins, passwords, keys or tokens. */
    fun exportJson(): String {
        val o = org.json.JSONObject()
        val secret = Regex("token|secret|pass|_pin$|playlists|_key|account|reminders|downloads|crash|device_id|pc_hub_id|sync_targets|rec_scheduled", RegexOption.IGNORE_CASE)
        p.all.forEach { (k, v) ->
            if (secret.containsMatchIn(k)) return@forEach
            val t = when (v) { is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is String -> "s"; is Set<*> -> "set"; else -> return@forEach }
            o.put(k, org.json.JSONObject().put("t", t).put("v", if (v is Set<*>) org.json.JSONArray(v.toList()) else v))
        }
        return o.toString(2)
    }

    /** Restores settings saved by [exportJson]. Returns how many were restored. */
    fun importJson(json: String): Int {
        val o = org.json.JSONObject(json)
        var n = 0
        p.edit().apply {
            o.keys().forEach { k ->
                val e = o.optJSONObject(k) ?: return@forEach
                when (e.optString("t")) {
                    "b" -> putBoolean(k, e.optBoolean("v"))
                    "i" -> putInt(k, e.optInt("v"))
                    "l" -> putLong(k, e.optLong("v"))
                    "f" -> putFloat(k, e.optDouble("v").toFloat())
                    "s" -> putString(k, e.optString("v"))
                    "set" -> e.optJSONArray("v")?.let { a -> putStringSet(k, (0 until a.length()).map { a.optString(it) }.toSet()) }
                    else -> return@forEach
                }
                n++
            }
        }.apply()
        version++
        return n
    }
    fun set(key: String): Set<String> { watch(key); return p.getStringSet(key, emptySet())?.toSet() ?: emptySet() }

    // Names used across the app
    const val START_TAB = "start_tab"
    const val LIVE_RECONNECT = "live_reconnect"
    const val FORCE_HLS = "force_hls"
    const val FREEZE_IMAGE = "freeze_image"
    const val ALWAYS_CC = "always_cc"
    const val SUB_SIZE = "sub_size"
    const val SUB_BG = "sub_bg"
    const val CATCHUP = "catchup_source"
    const val VOD_RESUME = "vod_resume"         // off, dialog, auto
    const val SKIP_INTRO = "skip_intro"         // off, button, auto
    const val REC_START = "rec_start_offset"    // minutes
    const val REC_END = "rec_end_offset"
    const val REMIND = "remind_offset"
    const val REMIND2 = "remind2"
    const val REMIND2_OFFSET = "remind2_offset"
    const val MV_MUTE_NEW = "mv_mute_new"
    const val MV_HIDE_MUTED = "mv_hide_muted"
    const val MV_HIDE_AUDIO = "mv_hide_audio"
    const val MV_DOUBLE = "mv_double_tap"       // fullscreen, sound, none
    const val MV_UP = "mv_swipe_up"             // resize, none
    const val MV_DOWN = "mv_swipe_down"         // close, none
    const val HOME_HIDDEN = "home_hidden"
    fun navHidden(tab: String) = "hide_nav_$tab"
}

// ---------------------------------------------------------------- Building blocks (iMPlayer-style grouped cards)

@Composable
fun SettingsHeader(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = Color(0xFFAAAAAA), modifier = Modifier.padding(start = 8.dp, top = 18.dp, bottom = 8.dp))
}

@Composable
fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Color(0xFF2A2A2D)), content = content)
}

@Composable
private fun RowBase(title: String, subtitle: String?, note: String?, onClick: (() -> Unit)?, trailing: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.focusRing().clickable(onClick = onClick) else Modifier)
        .padding(horizontal = 22.dp, vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFAAAAAA))
            }
            trailing()
        }
        if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = Color(0xFF999999), modifier = Modifier.padding(top = 10.dp))
    }
}

@Composable
fun SettingsDivider() = Box(Modifier.fillMaxWidth().padding(horizontal = 22.dp).height(1.dp).background(Color(0xFF3A3A3D)))

/** A row that opens a list of choices (radio buttons). */
@Composable
fun ChoiceRow(title: String, key: String, def: String, options: List<Pair<String, String>>, note: String? = null, onChange: (String) -> Unit = {}) {
    var open by remember { mutableStateOf(false) }
    val cur = Opt.str(key, def)
    RowBase(title, options.firstOrNull { it.first == cur }?.second ?: cur, note, { open = true }) { Text("›", style = MaterialTheme.typography.titleLarge) }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    options.forEach { (value, label) ->
                        Row(Modifier.fillMaxWidth().selectable(value == cur) { Opt.set(key, value); onChange(value); open = false }.padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = value == cur, onClick = null)
                            Spacer(Modifier.width(16.dp))
                            Text(label, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Cancel") } },
        )
    }
}

@Composable
fun SwitchRow(title: String, key: String, def: Boolean, subtitle: String? = null, note: String? = null, onChange: (Boolean) -> Unit = {}) {
    val on = Opt.bool(key, def)
    RowBase(title, subtitle, note, { Opt.set(key, !on); onChange(!on) }) {
        Switch(checked = on, onCheckedChange = null)   // the row toggles it: one focus stop per setting on TV
    }
}

@Composable
fun MinutesRow(title: String, key: String, def: Int, choices: List<Int>, note: String? = null) {
    ChoiceRow(title, key + "_s", def.toString(), choices.map { it.toString() to "$it Minutes" }, note) { Opt.set(key, it.toInt()) }
}

// ---------------------------------------------------------------- The settings pages from the screenshots

@Composable
fun AppBehaviorSettings() {
    SettingsHeader("App")
    SettingsCard {
        ChoiceRow("App language", Ui.KEY, "auto", listOf("auto" to "Same as the device (Spanish in Spanish mode)", "en" to "English", "es" to "Español"),
            note = "Menus, settings and messages in Spanish. Titles, channel names and descriptions stay as your sources send them.") { Ui.changed() }
        SettingsDivider()
        SwitchRow("AI for untranslated menu text", "ui_ai", false, "Menus come translated in the app; this only covers text added since (uses your AI key, Haiku)") { Ui.changed() }
        SettingsDivider()
        ChoiceRow("On app load open", Opt.START_TAB, "HOME", listOf("HOME" to "Home", "LIVE" to "Live TV", "GUIDE" to "Guide",
            "MOVIES" to "Movies", "SHOWS" to "TV Shows", "SPORTS" to "Sports", "YOUTUBE" to "YouTube", "MUSIC" to "Music", "GAMES" to "Games", "LAST" to "Where I left off"))
        SettingsDivider()
        ChoiceRow("On app minimize", "minimize", "pip", listOf("pip" to "Go to PiP mode", "none" to "Do nothing")) {
            Opt.set("auto_pip", it == "pip")
        }
    }
    SettingsHeader("Bottom Menu (phones)")
    SettingsCard {
        listOf("HOME" to "Hide Home", "LIVE" to "Hide Live TV", "MOVIES" to "Hide Movies", "SHOWS" to "Hide TV Shows").forEachIndexed { i, (t, label) ->
            if (i > 0) SettingsDivider()
            SwitchRow(label, Opt.navHidden(t), false)
        }
    }
}

@Composable
fun LibraryLookSettings() {
    SettingsHeader("Library")
    SettingsCard {
        ChoiceRow("Device power for games", "game_tier", "auto", listOf("auto" to "Automatic (${BuiltinCores.tier(androidx.compose.ui.platform.LocalContext.current)})",
            "high" to "High (Shield, flagship phones)", "mid" to "Medium", "low" to "Low (Fire TV Stick)"),
            note = "Sets how sharp emulated games render (higher = upscaled for big TVs). Lower it if games run slow.")
        SettingsDivider()
        SwitchRow("Upscale games", "game_upscale", true, "Render 3D games above their original resolution when the device can")
        SettingsDivider()
        ChoiceRow("Game picture", "player_picture", "Auto", listOf("Auto" to "Automatic", "Upscale" to "Upscale (FSR-style, sharp edges)", "Sharp" to "Sharp pixels",
            "Default" to "Original", "CRT" to "CRT TV", "LCD" to "Handheld LCD"), note = "Also in the game menu (Picture). Applies to the next game.")
        SettingsDivider()
        ChoiceRow("Live TV on a TV", "tv_live_layout", "full", listOf("full" to "Full screen, like a cable box (◀ opens channels)", "split" to "Channel list beside the picture"))
        SettingsDivider()
        ChoiceRow("Library home", "lib_home_style", "netflix", listOf("netflix" to "Netflix style (billboard and rows)", "list" to "Simple list of libraries"))
    }
    val lctx = androidx.compose.ui.platform.LocalContext.current
    SettingsHeader("AI")
    SettingsCard {
        val plexAi: PlexViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
        var key by remember { mutableStateOf(Opt.str("anthropic_key", "")) }
        Column(Modifier.padding(horizontal = 22.dp, vertical = 12.dp)) {
            Text("✨ AI Picks: Claude builds personal rows from what you watch (your viewing habits on this TV, Trakt history and ratings, " +
                "Continue Watching, your Live TV shows, the time and season) and from what's trending online today (it searches the web and " +
                "social media twice a day), choosing only titles on your Plex server, each with a reason. The rows rebuild every 12 hours, " +
                "or sooner after you've watched 5 more things.", style = MaterialTheme.typography.bodySmall)
            Text("Uses your own Anthropic API key (console.anthropic.com > API keys; usage is billed to you, well under a cent per refresh). " +
                "Only titles and viewing habits are sent, never sign-ins. Claude.ai chat subscriptions can't be used by other apps, so it's an API key. " +
                "Paired with TV Hub for Windows, the PC's key is used and this TV needs none.",
                style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA), modifier = Modifier.padding(top = 4.dp))
            androidx.compose.material3.OutlinedTextField(key, { key = it; Opt.set("anthropic_key", it.trim()) }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                label = { Text("Anthropic API key") }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = Ai.any, onClick = { plexAi.loadAiPicks(emptyList(), force = true) }, modifier = Modifier.focusRing()) { Text("✨ Refresh AI rows now") }
                TextButton(onClick = { key = ""; Opt.set("anthropic_key", "") }, modifier = Modifier.focusRing()) { Text("Remove key") }
            }
            plexAi.aiStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        SettingsDivider()
        // No Anthropic key? Free AI: the keys built into the app, or your own key for another provider (tried first).
        Column(Modifier.padding(horizontal = 22.dp, vertical = 8.dp)) {
            Text("Free AI and other providers", style = MaterialTheme.typography.labelMedium)
            Text("Without an Anthropic key, text jobs (AI rows, Ask, recaps, playlists, translations, sorting) use free AI: your own key " +
                "below first, then the free Gemini, Groq and OpenRouter keys built into the app, each taking over when the one before is busy. " +
                "Web searches (trending today, live scores), game help from screenshots, the assistant, Story Time and kids' questions stay on Claude.",
                style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
            val names = remember(Opt.version) { FreeAi.chainNames() }
            Text(if (Ai.claude) Ui.tr("Now answering: Claude") + (if (names.isNotEmpty()) " · " + Ui.tr("backup: {0}", names.joinToString(" › ")) else "")
                else if (names.isNotEmpty()) Ui.tr("Now answering: {0}", names.joinToString(" › ")) else Ui.tr("No AI set up yet."),
                style = MaterialTheme.typography.bodySmall, color = Color(0xFF9FD3FF), modifier = Modifier.padding(top = 4.dp))
            FreeAi.lastUsed?.let { Text(Ui.tr("Last answer from {0}", it), style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA)) }
        }
        ChoiceRow("Your own AI provider", FreeAi.PROVIDER, "", listOf("" to "None") + FreeAi.PROVIDERS.map { it.id to it.label })
        if (Opt.str(FreeAi.PROVIDER, "").isNotEmpty()) Column(Modifier.padding(horizontal = 22.dp, vertical = 4.dp)) {
            val prov = FreeAi.PROVIDERS.firstOrNull { it.id == Opt.str(FreeAi.PROVIDER, "") }
            var pk by remember { mutableStateOf(Opt.str(FreeAi.KEY, "")) }
            var pm by remember { mutableStateOf(Opt.str(FreeAi.MODEL, "")) }
            var pu by remember { mutableStateOf(Opt.str(FreeAi.URL, "")) }
            if (prov?.id == "custom") androidx.compose.material3.OutlinedTextField(pu, { pu = it; Opt.set(FreeAi.URL, it.trim()) }, singleLine = true,
                label = { Text("Address, e.g. http://192.168.1.20:11434/v1") }, modifier = Modifier.fillMaxWidth())
            androidx.compose.material3.OutlinedTextField(pk, { pk = it; Opt.set(FreeAi.KEY, it.trim()) }, singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                label = { Text(if (prov?.id == "custom") "API key (blank for Ollama)" else "API key") }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            androidx.compose.material3.OutlinedTextField(pm, { pm = it; Opt.set(FreeAi.MODEL, it.trim()) }, singleLine = true,
                label = { Text(Ui.tr("Model (blank: {0})", prov?.model?.ifEmpty { "-" } ?: "-")) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        }
        SettingsDivider()
        SwitchRow("Learn from what I watch", Habits.LEARN, true, "Keeps a log on this TV of what you finish, drop and binge, and when you watch, so AI picks follow your taste. Never leaves the TV except as a short summary for AI picks.")
        var learned by remember { mutableStateOf(Habits.summary()) }
        Column(Modifier.padding(horizontal = 22.dp, vertical = 8.dp)) {
            if (learned.isNotEmpty()) {
                Text("What it has learned so far", style = MaterialTheme.typography.labelMedium)
                Text(learned, style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
            }
            TextButton(onClick = { Habits.forget(); learned = "" }, modifier = Modifier.focusRing()) { Text("Forget my viewing habits") }
        }
        SettingsDivider()
        // Re-tune taste: run "Pick 3 you like" again, starting from your current picks or from nothing.
        var picking by remember { mutableStateOf(false) }
        Column(Modifier.padding(horizontal = 22.dp, vertical = 8.dp)) {
            Text("Your picks", style = MaterialTheme.typography.labelMedium)
            Text(if (Taste.picked) Taste.seeds().joinToString(", ") { it.title } else Ui.tr("None yet."), style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
            Row {
                TextButton(onClick = { picking = true }, modifier = Modifier.focusRing()) { Text("Pick 3 again") }
                TextButton(onClick = { plexAi.toggleHideWatchedMenus() }, modifier = Modifier.focusRing()) {
                    Text((if (plexAi.hideWatchedMenus) "✓ " else "") + Ui.tr("Hide watched on all menus"))
                }
                TextButton(onClick = { plexAi.toggleHideWatchedAi() }, modifier = Modifier.focusRing()) {
                    Text((if (plexAi.hideWatchedAi) "✓ " else "") + Ui.tr("Hide watched in AI rows"))
                }
                if (Taste.picked) TextButton(onClick = { plexAi.resetTaste(); picking = true }, modifier = Modifier.focusRing()) { Text("Reset taste and start over") }
            }
            // Titles hidden from the long-press menu.
            if (plexAi.hidden.isNotEmpty()) TextButton(onClick = { plexAi.unhideAll() }, modifier = Modifier.focusRing()) { Text("Show hidden titles again") }
        }
        SettingsDivider()
        SwitchRow("Filter low-rated AI picks", PlexViewModel.AI_QUALITY, true, "With an MDBList key: AI rows and Ask leave out titles below the IMDb score you pick (unless you ask for guilty pleasures), and cards show IMDb and Rotten Tomatoes scores")
        SettingsDivider()
        ChoiceRow("Minimum IMDb score", PlexViewModel.AI_MIN_IMDB, "6.0", listOf("6.0" to "6.0+", "6.5" to "6.5+", "7.0" to "7.0+", "7.5" to "7.5+"))
        if (picking) androidx.compose.ui.window.Dialog(onDismissRequest = { picking = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            TasteScreen(plexAi) { picking = false }
        }
        SettingsDivider()
        // Every step that builds the Movies and TV Shows rows, and whether it's working.
        Column(Modifier.padding(horizontal = 22.dp, vertical = 8.dp)) {
            Text("Where your rows come from", style = MaterialTheme.typography.labelMedium)
            plexAi.pipelineStatus().forEach { (ok, line) ->
                Text((if (ok) "✓ " else "✗ ") + line, style = MaterialTheme.typography.bodySmall, color = if (ok) Color(0xFF8BD18B) else Color(0xFFE0A060))
            }
        }
        SettingsDivider()
        // Makes the AI visible: what it reads, what's buzzing online, and every request it made.
        Column(Modifier.padding(horizontal = 22.dp, vertical = 8.dp)) {
            Text("What AI picks reads", style = MaterialTheme.typography.labelMedium)
            Text(plexAi.aiInputs ?: Ui.tr("Nothing yet: it reads your history the next time it makes picks."), style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
            val trends = remember { Trends.cached() }
            val at = remember { Trends.scannedAt() }
            var social by remember { mutableStateOf(Trends.social) }
            Text(if (at == 0L) Ui.tr("Trending: not checked yet") else Ui.tr(if (social) "Trending (TMDB, web and social media, checked {0})" else "Trending (TMDB today, checked {0})",
                android.text.format.DateUtils.getRelativeTimeSpanString(at).toString()), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp))
            TextButton(onClick = { social = !social; Trends.social = social }, modifier = Modifier.focusRing()) {
                Text((if (social) "✓ " else "") + Ui.tr("Also scan the web and social media with Claude (your Anthropic key)"))
            }
            trends.take(12).forEach { t ->
                Text("• " + t.title + (if (t.buzz.isNotEmpty()) " — " + t.buzz else ""), style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
            }
            var log by remember { mutableStateOf(AiLog.recent().take(25)) }
            Text("What AI did lately", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 10.dp))
            if (log.isEmpty()) Text(Ui.tr("No AI requests yet."), style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
            val fmt = remember { java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault()) }
            log.forEach { e ->
                Text(fmt.format(java.util.Date(e.at)) + " · " + Ui.tr(e.feature) + (if (e.text.isNotEmpty()) ": " + e.text else ""),
                    style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
            }
            if (log.isNotEmpty()) TextButton(onClick = { AiLog.clear(); log = emptyList() }, modifier = Modifier.focusRing()) { Text("Clear this list") }
        }
    }
    PopupSettings()
    AiModelSettings()
    SettingsHeader("Your TV Hub server")
    SettingsCard {
        var srv by remember { mutableStateOf(Opt.str("game_server", "")) }
        Column(Modifier.padding(horizontal = 22.dp, vertical = 12.dp)) {
            Text("The server you run from the server folder: online game lobbies, friends, the Minecraft realm, and (unless you set them separately) AI dubbing, translation and the catalog.", style = MaterialTheme.typography.bodySmall)
            androidx.compose.material3.OutlinedTextField(srv, { srv = it; Opt.set("game_server", it.trim()) }, singleLine = true,
                label = { Text("Server address") }, placeholder = { Text(OnlineRooms.server(lctx).ifEmpty { "myserver.example.com" }) }, modifier = Modifier.fillMaxWidth())
        }
    }
    SettingsHeader("Launcher")
    SettingsCard {
        var on by remember { mutableStateOf(AppLauncher.enabled(lctx)) }
        var msg by remember { mutableStateOf<String?>(null) }
        RowBase("Use TV Hub as the home screen", msg ?: "The Home button opens TV Hub; your apps are in an Apps row on Home",
            "Great with Kid Mode: kids can't press Home to leave.", { on = !on; msg = AppLauncher.set(lctx, on) }) {
            Switch(checked = on, onCheckedChange = null)
        }
        SettingsDivider()
        SwitchRow("Rows on the TV's home screen", TvHomeRows.ENABLED, true,
            subtitle = "Continue Watching, your Live TV channels and what's trending, as rows on the Google TV / Android TV home screen (like Kodi and Plex). Pick which ones show in the TV's Settings > Customize channels.")
        SettingsDivider()
        SwitchRow("Show my apps on Home", AppLauncher.SHOW_ROW, false,
            subtitle = "An Apps row with every installed app (and All apps: search, games, favorites, hide, uninstall), even when TV Hub isn't the home screen.")
        SettingsDivider()
        val helper = AppLauncher.homeButtonOn(lctx)
        RowBase("Home button helper" + if (helper) " ✓ on" else "", if (AppLauncher.isFireTv()) "Needed on Fire TV Stick / Cube" else if (AppLauncher.isGoogleTv(lctx)) "Needed on Google TV" else "For devices that won't let you change the home screen",
            "Opens Accessibility: turn on \"TV Hub Home button\". Then the remote's Home button opens TV Hub. It only watches which app opens.",
            { AppLauncher.openAccessibility(lctx) }) {}
    }
    val plex: PlexViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    SettingsHeader("Your Home rows")
    SettingsCard {
        if (plex.customRows.isEmpty()) RowBase("No pinned rows yet", null,
            "Open Library > Trakt, pick a list, genre, watchlist or MDBList list, and press 📌 Pin to Home. It shows as its own row on Home. Mark several as Rotate and they take turns in one row, a different one each visit.", null) {}
        plex.customRows.forEachIndexed { i, row ->
            if (i > 0) SettingsDivider()
            RowBase(row.name, when (row.type) { "mdblist" -> "MDBList list"; "trakt_list" -> "Trakt list"; "genre" -> "Genre"; else -> "Trakt" }, null, null) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { plex.toggleRotate(row) }, modifier = Modifier.focusRing()) { Text(if (row.rotate) "🔄 Rotating" else "Rotate") }
                    TextButton(onClick = { plex.moveRow(row, -1) }, modifier = Modifier.focusRing()) { Text("▲") }
                    TextButton(onClick = { plex.moveRow(row, 1) }, modifier = Modifier.focusRing()) { Text("▼") }
                    TextButton(onClick = { plex.unpinRow(row) }, modifier = Modifier.focusRing()) { Text("Remove") }
                }
            }
        }
    }
}

@Composable
fun NetworkSettings() {
    SettingsHeader("Network")
    SettingsCard {
        SwitchRow("Cloudflare DNS (1.1.1.1)", Net.CLOUDFLARE, false,
            "Encrypted DNS for streams, playlists and guides",
            note = "Looks up server names with Cloudflare instead of your internet provider. Helps when channels or guides won't load or start slowly because of your provider's DNS. Restart TV Hub after changing it.")
        SettingsDivider()
        var result by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        RowBase("Test DNS speed", result ?: "Times a lookup with the current setting", null, {
            result = "Testing…"
            scope.launch { result = withContext(Dispatchers.IO) { runCatching { Net.testLookup() }.getOrElse { "Failed: ${it.message}" } } }
        }) {}
        SettingsDivider()
        var hub by remember { mutableStateOf(Opt.str("hub_server", "")) }
        Column(Modifier.padding(horizontal = 22.dp, vertical = 10.dp)) {
            Text("Your TV Hub server's catalog: the Plex library with IMDb / TVDB / Trakt IDs and audio languages, and online subtitles. Nothing is saved on this device. Restart TV Hub after changing it.",
                style = MaterialTheme.typography.bodySmall)
            androidx.compose.material3.OutlinedTextField(hub, { hub = it; Opt.set("hub_server", it.trim()) }, singleLine = true,
                label = { Text("TV Hub server (catalog)") }, placeholder = { Text(serverHint(8792)) }, modifier = Modifier.fillMaxWidth())
        }
    }
    PcHubSettings()
    DoorbellSettings()
    WebHostSettings()
}

@Composable
fun DoorbellSettings() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    SettingsHeader("Doorbell")
    SettingsCard {
        SwitchRow("🔔 Ring doorbell", RingDoor.KEY, true, if (PcHub.paired) "Pause and show the camera when someone rings" else "Needs TV Hub for Windows (Settings › PC hub)",
            note = "Sign in to Ring once in TV Hub for Windows (Doorbell page). When someone rings, this TV or phone pauses whatever is playing, even in other apps, and shows the door camera live on top. Closing it resumes what you were watching.") {
            if (it) RingDoor.start(ctx)
        }
        SettingsDivider()
        ChoiceRow("How it shows", RingDoor.STYLE, "full", listOf("full" to "Full screen, pause what's playing", "corner" to "Corner pop-up, keep playing"),
            note = "Corner pop-up works while TV Hub is open; in other apps the full screen camera is used.")
        SettingsDivider()
        SwitchRow("Also for motion", RingDoor.MOTION, false, "Show the camera when it sees movement, not only when the bell rings")
        SettingsDivider()
        SwitchRow("Resume after closing", RingDoor.RESUME, true, "Start the video or music again when the camera closes")
        SettingsDivider()
        ChoiceRow("Close the camera after", RingDoor.AUTO_CLOSE + "_s", "90", listOf("30" to "30 seconds", "60" to "1 minute", "90" to "90 seconds", "180" to "3 minutes", "600" to "10 minutes")) {
            Opt.set(RingDoor.AUTO_CLOSE, it.toInt())
        }
        if (android.os.Build.VERSION.SDK_INT >= 29 && !android.provider.Settings.canDrawOverlays(ctx)) {
            SettingsDivider()
            RowBase("Allow showing over other apps", "So the camera opens even while you're in Netflix or YouTube",
                "Without it you get a notification instead when TV Hub isn't open (unless TV Hub is the home screen).", {
                    runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + ctx.packageName))
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }) {}
        }
        SettingsDivider()
        var msg by remember { mutableStateOf<String?>(null) }
        RowBase("Test the doorbell", msg ?: RingDoor.hubStatus?.let { "Ring on the PC: $it" } ?: "Pretend someone rang", null, {
            msg = "Asking the PC…"; scope.launch { msg = RingDoor.test() }
        }) {}
    }
}

@Composable
fun PlayerBehaviorSettings() {
    SettingsHeader("Player Behavior")
    SettingsCard {
        ChoiceRow("Video player", ExternalPlayer.KEY, "off", ExternalPlayer.choices,
            note = "Plex, Stremio and your own files open in VLC, Nova, Just (Video) Player or MX Player when one is picked here (install it first).")
        SettingsDivider()
        SwitchRow("Use that player for Live TV too", ExternalPlayer.LIVE, false, "Channels you pick open in the other player")
        SettingsDivider()
        SwitchRow("Auto stream failover", Opt.LIVE_RECONNECT, true, "Buffering over 7 seconds or a frozen picture switches to the channel's next link (or reloads it)")
        SettingsDivider()
        ChoiceRow("Pause and rewind live TV", TimeShift.KEY, "30", listOf("0" to "Off", "15" to "15 minutes", "30" to "30 minutes", "60" to "1 hour", "120" to "2 hours"),
            note = "Keeps the last part of the channel you're watching on this device (less when it's short on space). ⏪ and ⏩ on the remote move 30 seconds.")
        SettingsDivider()
        SwitchRow("Autoplay next episode", "auto_next", true, "A 10 second countdown when the credits start. Off: playback stops at the credits")
        SettingsDivider()
        SwitchRow("Ask \"Are you still watching?\"", Binge.STILL, true, "After 3 episodes in a row or 90 minutes without pressing a button")
        SettingsDivider()
        SwitchRow("Recommend what to watch next", Binge.RECS, true, "When a movie or a show's last episode ends, a similar title starts after 15 seconds unless you press Back")
        SettingsDivider()
        SwitchRow("Autoplay previews", Binge.PREVIEWS, true, "Trailers play in the Library billboard as you rest on a title")
        SettingsDivider()
        SwitchRow("Preview sound", Binge.PREVIEW_SOUND, false, "Previews start muted unless this is on")
        SettingsDivider()
        SwitchRow("Background motion", SportsCenter.MOTION, true, "A slow zoom on game cards' stadium photos while they're selected. Off keeps cards still")
        SettingsDivider()
        SwitchRow("Prefer 4K versions", DeviceCaps.PREFER_4K, true, "Plex titles with several versions play the best one this TV handles without transcoding: " + DeviceCaps.summary())
        SettingsDivider()
        SwitchRow("Force HLS format", Opt.FORCE_HLS, false, "Xtream Codes: use HLS (.m3u8) streams when possible (reload channels)")
        SettingsDivider()
        SwitchRow("On channel change, freeze image", Opt.FREEZE_IMAGE, false)
        SettingsDivider()
        SwitchRow("Always show \"Closed Captions\"", Opt.ALWAYS_CC, false)
        SettingsDivider()
        ChoiceRow("Subtitle size", Opt.SUB_SIZE + "_s", "1.0", listOf("0.75" to "Small", "1.0" to "Normal", "1.25" to "Large", "1.5" to "Extra large")) {
            Opt.set(Opt.SUB_SIZE, it.toFloat())
        }
        SettingsDivider()
        SwitchRow("Subtitle background", Opt.SUB_BG, true, "A dark box behind subtitles and captions")
        SettingsDivider()
        ChoiceRow("Translation engine", ClaudeTranslate.ENGINE, "auto", ClaudeTranslate.engines,
            note = "Claude uses your Anthropic key (Settings > App Behavior > AI) straight from this device, no server: whole subtitle files are translated when none exist in your language. Automatic uses Claude for files and the on-device translator for live captions (faster).")
        SettingsDivider()
        ChoiceRow("AI dub (voice) to", "ai_dub", "off", AiDub.languages,
            note = "Movies, shows and live TV are spoken in this language. With your TV Hub server's dubbing service (Plex only) a natural AI voice is made as you watch; otherwise the TV's own text-to-speech voice reads the translated subtitles, with the original sound lowered.")
        SettingsDivider()
        ChoiceRow("AI voice made by", VoiceDub.ENGINE, "auto", VoiceDub.engines,
            note = "Automatic: your server when one is set up, else this device. This device needs subtitles or captions on the video (they're turned on for you) and works offline with the on-device translator.")
        SettingsDivider()
        var dubs by remember { mutableStateOf(Opt.str("dub_server", "")) }
        Column(Modifier.padding(horizontal = 22.dp, vertical = 10.dp)) {
            androidx.compose.material3.OutlinedTextField(dubs, { dubs = it; Opt.set("dub_server", it.trim()) }, singleLine = true,
                label = { Text("AI dubbing server (optional)") }, placeholder = { Text(serverHint(8791)) }, modifier = Modifier.fillMaxWidth())
        }
        SettingsDivider()
        ChoiceRow("AI translate subtitles to", "translate_to", "off", LiveTranslate.languages,
            note = "Plex subtitles and live TV captions are translated as you watch. On the device (free, offline after a one-time ~30 MB download per language); on Fire TV through your server's LibreTranslate.")
        SettingsDivider()
        var trs by remember { mutableStateOf(Opt.str("translate_server", "")) }
        Column(Modifier.padding(horizontal = 22.dp, vertical = 10.dp)) {
            androidx.compose.material3.OutlinedTextField(trs, { trs = it; Opt.set("translate_server", it.trim()) }, singleLine = true,
                label = { Text("LibreTranslate server (optional)") }, placeholder = { Text(serverHint(5000)) }, modifier = Modifier.fillMaxWidth())
        }
        SettingsDivider()
        SwitchRow("Auto frame rate (AFR)", Afr.KEY, false, "Match the TV's refresh rate to the video",
            note = "Smoother motion: 50 Hz for UK channels, 60 Hz for US, 24 Hz for films. The screen may go black for a second when it switches.")
        SettingsDivider()
        SwitchRow("Select surround audio track by default", "prefer_surround", false, "Dolby Digital / 5.1 when the stream has it (restart)")
        SettingsDivider()
        SwitchRow("Stats for nerds", PlayerExtras.STATS, false, "A small box over Live TV and Plex video: resolution, frame rate, codecs, bitrate, network speed, buffer and dropped frames")
        SettingsDivider()
        SwitchRow("Tunneled playback", "tunneling", false, "Video straight to the TV's video chip: smoother on Shield and Fire TV (restart)",
            note = "Turn off if a channel shows no picture or subtitles stop working. On a Shield, its AI upscaling works with either setting.")
        SettingsDivider()
        ChoiceRow("Video decoder", "video_decoder", "hw", listOf("hw" to "Hardware (best for most)", "sw" to "Software first (try if streams stutter)"),
            note = "Takes effect after restarting TV Hub.")
    }
    SettingsHeader("Catch-Up")
    SettingsCard {
        ChoiceRow("Set Catch-up source", Opt.CATCHUP, "auto", listOf("auto" to "Automatic", "xc" to "Xtream Codes (XC)",
            "m3u" to "Playlist (catchup-source)", "plex" to "Plex (play the same show or movie from your library)", "off" to "Off"),
            note = "Watch past programmes from the guide. Automatic plays your own Plex copy first when you have it (marked PLEX in the guide: no ads, and it doesn't use a provider connection), then the provider's archive.")
    }
}

@Composable
fun VodPlaybackSettings() {
    SettingsHeader("Playback (Plex and YouTube)")
    SettingsCard {
        ChoiceRow("VOD auto resume behavior", Opt.VOD_RESUME, "dialog", listOf("off" to "OFF", "dialog" to "Dialog", "auto" to "Auto"),
            note = "Start from the beginning, show the resume dialog, or automatically continue from your saved position.")
    }
    SettingsHeader("Next Episode")
    SettingsCard {
        val p = remember { Opt }
        SwitchRow("Disable auto play next episode", "auto_next_off", false) { off -> p.set("auto_next", !off) }
    }
    SettingsHeader("Skip Intros")
    SettingsCard {
        ChoiceRow("Skip behavior", Opt.SKIP_INTRO, "button", listOf("off" to "Disabled", "button" to "Show Skip Button", "auto" to "Automatically Skip"),
            note = "Control how the player reacts to intros and credits Plex detected.")
    }
}

@Composable
fun RecordingsRemindersSettings() {
    SettingsHeader("Recordings")
    SettingsCard {
        MinutesRow("Recordings start offset", Opt.REC_START, 0, listOf(0, 1, 2, 5, 10))
        SettingsDivider()
        MinutesRow("Recordings end offset", Opt.REC_END, 2, listOf(0, 2, 5, 10, 15, 30))
    }
    SettingsHeader("Reminders")
    SettingsCard {
        MinutesRow("Default reminder offset", Opt.REMIND, 1, listOf(0, 1, 5, 10, 15, 30),
            note = "When a reminder notification is shown before the event starts (guide or sport event)")
        SettingsDivider()
        SwitchRow("Second default reminder", Opt.REMIND2, false, note = "Adds a second notification for each reminder using the offset below")
        if (Opt.bool(Opt.REMIND2, false)) {
            SettingsDivider()
            MinutesRow("Second reminder offset", Opt.REMIND2_OFFSET, 10, listOf(5, 10, 15, 30, 60))
        }
    }
}

@Composable
fun MultiViewSettings() {
    SettingsHeader("MultiView (corner windows)")
    SettingsCard {
        SwitchRow("Mute new screens", Opt.MV_MUTE_NEW, true)
    }
    SettingsHeader("Audio indicators")
    SettingsCard {
        SwitchRow("Hide muted icon", Opt.MV_HIDE_MUTED, false)
        SettingsDivider()
        SwitchRow("Hide audio-on icon", Opt.MV_HIDE_AUDIO, false)
    }
    SettingsHeader("Screen gestures")
    SettingsCard {
        ChoiceRow("Double tap", Opt.MV_DOUBLE, "fullscreen", listOf("fullscreen" to "Fullscreen (swap with the main picture)", "sound" to "Sound on / off", "none" to "Nothing"))
        SettingsDivider()
        ChoiceRow("Swipe up", Opt.MV_UP, "resize", listOf("resize" to "Enlarge / shrink screen", "none" to "Nothing"))
        SettingsDivider()
        ChoiceRow("Swipe down", Opt.MV_DOWN, "close", listOf("close" to "Close screen", "none" to "Nothing"))
        SettingsDivider()
        RowBase("Restore default settings", null, null, {
            listOf(Opt.MV_MUTE_NEW, Opt.MV_HIDE_MUTED, Opt.MV_HIDE_AUDIO, Opt.MV_DOUBLE, Opt.MV_UP, Opt.MV_DOWN).forEach { Opt.set(it, null) }
        }) { Text("›", style = MaterialTheme.typography.titleLarge) }
    }
}

/** "Visible Home Categories" (phones): which rows Home shows. */
@Composable
fun HomeCategoriesDialog(onClose: () -> Unit) {
    var hidden by remember { mutableStateOf(Opt.set(Opt.HOME_HIDDEN)) }
    var all by remember { mutableStateOf(Opt.bool(HOME_ALL, false)) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Visible Home Categories") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // Off (the default): Home is a short landing page with only what's going on now.
                Row(Modifier.fillMaxWidth().focusRing().clickable { all = !all }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = all, onCheckedChange = null)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text("Show every row", style = MaterialTheme.typography.bodyLarge)
                        Text("Off: Home shows only what's going on now (continue watching, new episodes, live TV, YouTube, games, music).",
                            style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
                    }
                }
                androidx.compose.material3.HorizontalDivider(Modifier.padding(vertical = 6.dp))
                HomeCategory.values().filter { all || it in LANDING }.forEach { c ->
                    Row(Modifier.fillMaxWidth().focusRing().clickable { hidden = if (c.name in hidden) hidden - c.name else hidden + c.name }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = c.name !in hidden, onCheckedChange = null)   // the row is the one focus stop
                        Spacer(Modifier.width(12.dp))
                        Text(c.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { Opt.set(Opt.HOME_HIDDEN, hidden); Opt.set(HOME_ALL, all); onClose() }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } },
    )
}

/** Settings > Playback applied to a player view: subtitle size and background, freezing the picture on channel change. */
fun androidx.media3.ui.PlayerView.applyOptions(): androidx.media3.ui.PlayerView {
    // AI translation shows its own subtitles, so the player's are hidden.
    if (LiveTranslate.on) subtitleView?.visibility = android.view.View.GONE
    val size = Opt.float(Opt.SUB_SIZE, 1f)
    subtitleView?.setFractionalTextSize(androidx.media3.ui.SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * size)
    subtitleView?.setStyle(
        androidx.media3.ui.CaptionStyleCompat(
            android.graphics.Color.WHITE,
            if (Opt.bool(Opt.SUB_BG, true)) 0xAA000000.toInt() else android.graphics.Color.TRANSPARENT,
            android.graphics.Color.TRANSPARENT,
            androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE,
            android.graphics.Color.BLACK,
            null,
        )
    )
    setKeepContentOnPlayerReset(Opt.bool(Opt.FREEZE_IMAGE, false))
    return this
}

/** Rows on the phone Home screen (Settings: Visible Home Categories, the ⚙ on Home). */
enum class HomeCategory(val label: String) {
    TRENDING("Trending V.O.D"),
    TRENDING_ROWS("Trending Movies & TV Shows"),
    CONTINUE_MOVIES("Continue Watching Movies"),
    CONTINUE_SHOWS("Continue Watching TV Shows"),
    NEW_EPISODES("New Episodes"),
    UPCOMING_EPISODES("Upcoming Episodes"),
    MY_LIST("My List"),
    MY_LISTS("Your Trakt Lists"),
    COMING_SOON("Coming Soon Movies"),
    UP_NEXT("TV Calendar"),
    AI_PICKS("✨ AI Picks (Claude)"),
    APPS("Apps"),
    STREAMING("Streaming Apps"),
    SERVICE_ROWS("New & Popular on Netflix, Hulu, Prime Video, Disney+"),
    SHOWS_ON_NOW("Your Shows on Live TV"),
    USUAL_NOW("Usually Watched Now"),
    LAST_CHANNELS("Last Watched Channels"),
    TOP10_CHANNELS("Top 10 Watched Channels"),
    FAVORITE_CHANNELS("Favorite Channels"),
    RECENT_LIVE("Recently Added Live TV"),
    SPORTS_NOW("Live Sports"),
    FOLLOWED_TEAMS("Followed Sport Teams"),
    GAMES("Games"),
}

/** What an empty server field falls back to: the paired PC, else your TV Hub server's address on [port]. */
fun serverHint(port: Int): String {
    if (PcHub.paired && port != 8792) return "Empty: uses your paired PC"
    val host = Opt.str("game_server", "").trim().substringAfter("://").substringBefore("/").substringBefore(":")
    return if (host.isEmpty()) "Empty: uses your TV Hub server (set it above)" else "Empty: uses http://$host:$port"
}

/** App Behavior > Pop-ups: friends' messages, and phones' notifications on the TV. */
@Composable
fun PopupSettings() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val tv = rememberIsTv()
    SettingsHeader("Pop-ups")
    SettingsCard {
        SwitchRow("Chat bubbles from friends", Friends.MSG_POPUPS, true, "A friend's message shows in the corner for a few seconds, even during a video (not in Kid Mode)")
        SettingsDivider()
        if (tv) {
            SwitchRow("Notifications from phones", PhoneNotify.SHOW, true, "Messages and calls from phones with TV Hub on this Wi-Fi that turned it on",
                note = "On the phone: TV Hub > Settings > App Behavior > Pop-ups > Send my notifications to the TV.")
        } else {
            SwitchRow("Send my notifications to the TV", PhoneNotify.ON, false, "Messages and calls from the apps below pop up on the TV running TV Hub on this Wi-Fi",
                note = "Only the app and who it's from show on the TV, unless you turn on the message text. Needs notification access (the switch below asks).")
            if (Opt.bool(PhoneNotify.ON, false)) {
                if (!MusicApps.hasAccess(ctx)) {
                    SettingsDivider()
                    RowBase("Allow notification access", "TV Hub needs it to see your messages", "Turn on TV Hub in the list that opens.", { MusicApps.openAccessSettings(ctx) }) {}
                }
                SettingsDivider()
                SwitchRow("Include the message text", PhoneNotify.TEXT, false, "Off: just \"WhatsApp · Mom\". Others watching the TV can read it.")
                val chosen = PhoneNotify.chosen()
                PhoneNotify.apps.filter { CallApps.installed(ctx, it.first) }.forEach { (pkg, name) ->
                    SettingsDivider()
                    val on = pkg in chosen
                    RowBase(name, null, null, { PhoneNotify.toggle(pkg) }) { Switch(checked = on, onCheckedChange = null) }
                }
            }
        }
    }
}
