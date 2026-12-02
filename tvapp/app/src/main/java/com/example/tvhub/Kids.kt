package com.example.tvhub

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Kid mode (a Kids profile): what kids can watch, set by a grown-up in Settings > Kid Mode.
 * - Age level: Little kids (up to 5), Kids (up to 8), Preteen (up to 12) or Teen (up to 15). Plex titles and
 *   live channels are limited to ratings for that age.
 * - Sources: Plex, Live TV (kids channels only), YouTube (approved channels only), Games, Music.
 * - A PIN to leave kid mode (switching profile or opening Settings).
 * Shared by every profile, so a parent sets it once.
 */
object Kids {
    data class Age(val id: String, val label: String, val movie: Set<String>, val tv: Set<String>)

    val ages = listOf(
        Age("little", "Little kids (up to 5)", setOf("G"), setOf("TV-Y", "TV-G")),
        Age("kids", "Kids (up to 8)", setOf("G"), setOf("TV-Y", "TV-Y7", "TV-Y7-FV", "TV-G")),
        Age("preteen", "Preteen (up to 12)", setOf("G", "PG"), setOf("TV-Y", "TV-Y7", "TV-Y7-FV", "TV-G", "TV-PG")),
        Age("teen", "Teen (up to 15)", setOf("G", "PG", "PG-13"), setOf("TV-Y", "TV-Y7", "TV-Y7-FV", "TV-G", "TV-PG", "TV-14")),
    )
    val sources = listOf("plex" to "Plex movies and shows", "live" to "Live TV (kids channels)", "youtube" to "YouTube (approved channels)",
        "games" to "Games", "music" to "Music")

    private fun p(): android.content.SharedPreferences? = Opt.prefs()

    var age by mutableStateOf("kids")
        private set
    var allowed by mutableStateOf(setOf("plex", "live", "youtube", "games", "music"))
        private set
    /** YouTube channels kids may watch (a grown-up approves them). */
    var tubeChannels by mutableStateOf<List<TubeChannel>>(emptyList())
        private set

    fun load(ctx: Context) {
        val s = ctx.getSharedPreferences("tvhub", Context.MODE_PRIVATE)
        age = s.getString("kids_age", "kids") ?: "kids"
        focus = s.getString("kids_focus", "") ?: ""
        allowed = s.getStringSet("kids_sources", null) ?: setOf("plex", "live", "youtube", "games", "music")
        tubeChannels = try {
            val a = JSONArray(s.getString("kids_tube", null) ?: "[]")
            (0 until a.length()).map { a.getJSONObject(it) }.map { TubeChannel(it.getString("url"), it.optString("name"), it.optString("avatar").ifEmpty { null }) }
        } catch (_: Exception) { emptyList() }
    }

    fun chooseAge(v: String) { age = v; p()?.edit()?.putString("kids_age", v)?.apply() }
    fun toggleSource(id: String) {
        allowed = if (id in allowed) allowed - id else allowed + id
        p()?.edit()?.putStringSet("kids_sources", allowed)?.apply()
    }
    fun isApproved(url: String?) = url != null && tubeChannels.any { it.url == url }
    fun toggleTube(c: TubeChannel) {
        tubeChannels = if (isApproved(c.url)) tubeChannels.filter { it.url != c.url } else tubeChannels + c.copy(subscribers = -1)
        val a = JSONArray()
        tubeChannels.forEach { a.put(JSONObject().put("url", it.url).put("name", it.name).put("avatar", it.avatar ?: "")) }
        p()?.edit()?.putString("kids_tube", a.toString())?.apply()
    }

    /** Well-known kids channels a parent can approve with one tap (found on YouTube by name). */
    val suggestedTube = listOf("Sesame Street", "PBS KIDS", "Blippi", "Cocomelon - Nursery Rhymes", "Peppa Pig - Official Channel",
        "Bluey - Official Channel", "National Geographic Kids", "Super Simple Songs", "Ms Rachel - Toddler Learning Videos",
        "Numberblocks", "Pinkfong Baby Shark", "SciShow Kids", "Mark Rober", "Nick Jr.", "Disney Junior")

    // --- What the kids watched (for parents; the assistant can read it) ---
    fun logWatch(what: String) {
        if (!Profiles.kids) return
        val p = p() ?: return
        val a = runCatching { JSONArray(p.getString("kids_log", "[]")) }.getOrDefault(JSONArray())
        a.put(java.text.SimpleDateFormat("EEE MMM d, h:mm a", java.util.Locale.getDefault()).format(java.util.Date()) + " · " + what)
        val trimmed = JSONArray(); for (i in maxOf(0, a.length() - 150) until a.length()) trimmed.put(a.get(i))
        p.edit().putString("kids_log", trimmed.toString()).apply()
    }
    fun activity(): List<String> = runCatching { val a = JSONArray(p()?.getString("kids_log", "[]")); (0 until a.length()).map { a.getString(it) } }.getOrDefault(emptyList())

    // --- PIN to leave kid mode ---
    fun exitPinSet(): Boolean = !p()?.getString("kids_exit_pin", null).isNullOrEmpty()
    fun setExitPin(pin: String?) { p()?.edit()?.putString("kids_exit_pin", pin?.takeIf { it.length == 4 }?.let { Profiles.hash(it) } ?: "")?.apply() }
    fun exitPinOk(pin: String) = !exitPinSet() || p()?.getString("kids_exit_pin", "") == Profiles.hash(pin)

    // --- What's allowed ---
    private val level get() = ages.firstOrNull { it.id == age } ?: ages[1]

    /** Ratings for the age level, for Plex's filter. */
    fun ratingCsv(): String = (level.movie + level.tv).joinToString(",")

    /** Plex titles: only ratings for the age level (unrated titles are left out). */
    fun ratingOk(contentRating: String?): Boolean {
        val r = contentRating?.trim()?.uppercase()?.removePrefix("US/") ?: return false
        return r in level.movie || r in level.tv
    }

    private val kidsWords = Regex("(?i)\\b(kids?|junior|jr\\.?|cartoons?|toon|disney\\s*(channel|junior|xd)?|nick(elodeon|\\s*jr)?|nicktoons|boomerang|baby\\s*tv|babyfirst|pbs\\s*kids|cbeebies|cbbc|citv|pop|tiny\\s*pop|universal\\s*kids|duck\\s*tv|discovery\\s*family|family|animation|anime\\s*kids)\\b")
    private val adultWords = Regex("(?i)\\b(adult|xxx|18\\+|porn|playboy|hustler|for\\s*men)\\b")

    /** "Only PBS stuff": a word every kids channel, show and video must match (empty = all kids content). */
    var focus by mutableStateOf("")
        private set
    fun chooseFocus(word: String) { focus = word.trim(); p()?.edit()?.putString("kids_focus", focus)?.apply() }
    private fun focusOk(text: String) = focus.isEmpty() || text.contains(focus, ignoreCase = true)
    /** The YouTube channels kids see now (only ones matching the focus, when there is one). */
    val activeTube: List<TubeChannel> get() = if (focus.isEmpty()) tubeChannels else tubeChannels.filter { focusOk(it.name) }

    /** Live TV: kids groups and channels only (never anything adult); with a focus, only channels matching it. */
    fun isKidsChannel(ch: Channel): Boolean =
        if (focus.isEmpty()) isKidsChannelAny(ch)
        // With a focus like "PBS", every channel with that name is in (PBS KIDS and the PBS stations' cartoons), never adult ones.
        else focusOk(ch.name + " " + ch.group) && !adultWords.containsMatchIn(ch.name + " " + ch.group)
    private fun isKidsChannelAny(ch: Channel): Boolean =
        !adultWords.containsMatchIn(ch.name + " " + ch.group) && (kidsWords.containsMatchIn(ch.group) || kidsWords.containsMatchIn(ch.name))

    /** Tabs a kids profile can open. */
    fun tabAllowed(tab: String): Boolean = when (tab) {
        "HOME" -> true
        "LIBRARY" -> "plex" in allowed
        "LIVE", "GUIDE" -> "live" in allowed
        "YOUTUBE" -> "youtube" in allowed
        "GAMES" -> "games" in allowed
        "MUSIC" -> "music" in allowed
        else -> false   // Sports, Recordings, Settings
    }
}

/** Settings > App Behavior > Kid Mode (grown-ups set what kids can watch). */
@androidx.compose.runtime.Composable
fun KidModeSettings() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.remember { Kids.load(ctx); true }
    SettingsHeader("Kid Mode")
    SettingsCard {
        androidx.compose.material3.Text("Make a Kids profile (Settings > Profiles) and it opens Kid Mode: a bright, simple home with cartoons, kids shows and kids channels, " +
            "limited to what you choose here.", style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
            modifier = androidx.compose.ui.Modifier.padding(horizontal = 22.dp, vertical = 10.dp))
        SettingsDivider()
        ChoiceRow("Age level", "kids_age", Kids.age, Kids.ages.map { it.id to it.label },
            note = "Plex titles are limited to G / TV-Y / TV-G … up to the age you pick. Unrated titles are hidden.") { Kids.chooseAge(it) }
        Kids.sources.forEach { (id, label) ->
            SettingsDivider()
            val on = id in Kids.allowed
            androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.fillMaxWidth().focusRing().clickable { Kids.toggleSource(id) }
                .padding(horizontal = 22.dp, vertical = 12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.material3.Text(label, modifier = androidx.compose.ui.Modifier.weight(1f))
                androidx.compose.material3.Switch(checked = on, onCheckedChange = { Kids.toggleSource(id) })
            }
        }
        SettingsDivider()
        var pin by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
        var set by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(Kids.exitPinSet()) }
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(horizontal = 22.dp, vertical = 12.dp)) {
            androidx.compose.material3.Text("PIN to leave Kid Mode", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
            androidx.compose.material3.Text(if (set) "Set. Kids need it to switch profile." else "Not set: anyone can switch profile.",
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
            androidx.compose.foundation.layout.Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.material3.OutlinedTextField(pin, { pin = it.filter { c -> c.isDigit() }.take(4) }, singleLine = true,
                    label = { androidx.compose.material3.Text("4-digit PIN") },
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword),
                    modifier = androidx.compose.ui.Modifier.width(180.dp))
                androidx.compose.material3.TextButton(enabled = pin.length == 4, onClick = { Kids.setExitPin(pin); pin = ""; set = true },
                    modifier = androidx.compose.ui.Modifier.focusRing()) { androidx.compose.material3.Text("Save PIN") }
                if (set) androidx.compose.material3.TextButton(onClick = { Kids.setExitPin(null); set = false },
                    modifier = androidx.compose.ui.Modifier.focusRing()) { androidx.compose.material3.Text("Remove") }
            }
        }
    }
    SettingsHeader("Kid Mode: YouTube channels")
    SettingsCard {
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        var busy by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
        androidx.compose.material3.Text("Kids only see videos from these channels. Add more from any channel page in YouTube (\"Allow in Kid Mode\").",
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall, modifier = androidx.compose.ui.Modifier.padding(horizontal = 22.dp, vertical = 10.dp))
        Kids.tubeChannels.forEach { c ->
            SettingsDivider()
            androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 8.dp),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                androidx.compose.material3.Text(c.name, modifier = androidx.compose.ui.Modifier.weight(1f))
                androidx.compose.material3.TextButton(onClick = { Kids.toggleTube(c) }, modifier = androidx.compose.ui.Modifier.focusRing()) { androidx.compose.material3.Text("Remove") }
            }
        }
        SettingsDivider()
        androidx.compose.material3.Text("Suggested (tap to allow):", style = androidx.compose.material3.MaterialTheme.typography.labelLarge,
            modifier = androidx.compose.ui.Modifier.padding(horizontal = 22.dp, vertical = 6.dp))
        androidx.compose.foundation.lazy.LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 22.dp, vertical = 6.dp),
            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            items(Kids.suggestedTube.size) { i ->
                val name = Kids.suggestedTube[i]
                val have = Kids.tubeChannels.any { it.name.startsWith(name.substringBefore(" -"), true) }
                androidx.compose.material3.FilterChip(selected = have, label = { androidx.compose.material3.Text(if (busy == name) "Finding…" else name) },
                    modifier = androidx.compose.ui.Modifier.focusRing(), onClick = {
                        if (have || busy != null) return@FilterChip
                        busy = name
                        scope.launch {
                            val c = withContext(Dispatchers.IO) { runCatching { YouTube.search(name).second.firstOrNull() }.getOrNull() }
                            if (c != null) Kids.toggleTube(c)
                            busy = null
                        }
                    })
            }
        }
    }
}
