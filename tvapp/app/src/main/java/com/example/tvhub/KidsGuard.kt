package com.example.tvhub

import android.content.Context
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Calendar

/**
 * More Kid Mode safety, set by a grown-up in Settings > Kid Mode:
 * - Claude sorts the playlist's live channels by the youngest age each suits (IPTV lists carry no ratings), so kids
 *   channels the name rules miss are found and grown-up ones that look like kids channels stay out.
 * - What's on now: a kids channel disappears while it shows a grown-up block (Adult Swim at night, a late movie rated
 *   above the kids' age) and comes back when it ends. A channel kids are watching stops when that starts.
 * - Bedtime: 30 minutes before, no next episode starts by itself ("That's the last one for tonight") and calm shows
 *   come first; at bedtime everything pauses and a goodnight screen stays until morning (a grown-up can give 30 more
 *   minutes with the Kid Mode PIN).
 * - Grown-up rules ("no loud, hyper shows", "more science and nature"): Claude follows them when it checks titles and
 *   channels. Rules only hide or move things up, never unlock something the age level blocks.
 */
object KidsGuard {
    const val BEDTIME = "kids_bedtime"
    const val WAKE = "kids_wake"
    const val RULES = "kids_rules"
    const val BOOSTED = "kids_boosted"

    /** Changes every minute while a kids profile is on (the what's-on-now check and bedtime read it). */
    var tick by mutableStateOf(0L)
        private set
    /** Changes when Claude's channel ages arrive. */
    var version by mutableStateOf(0)
        private set

    // ---------- Live channels by age ----------

    private val ages = listOf("little", "kids", "preteen", "teen")
    private val tiers = HashMap<String, String>()   // folded channel name -> youngest age it suits, or "no"
    private var tiersLoaded = false
    private fun file(ctx: Context) = File(ctx.filesDir, "kids_live_ages.json")

    private val quality = Regex("(?i)\\b(uhd|fhd|hd|sd|4k|hevc|h265|1080p?|720p?|60fps|50fps|raw|vip|backup|alt|\\(.*?\\)|\\[.*?\\])\\b")
    private val prefixRx = Regex("^[A-Z]{2,3}\\s*[:|]\\s*")
    private val spacesRx = Regex("[^a-z0-9]+")
    private val keyMemo = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun nameKey(ch: Channel): String = keyMemo.getOrPut(ch.name) {
        ch.name.replace(prefixRx, "").replace(quality, " ").lowercase().replace(spacesRx, " ").trim()
    }.also { if (keyMemo.size > 50_000) keyMemo.clear() }

    /** Claude's age for this channel: "little", "kids", "preteen", "teen", "no" (not for kids) or null (not asked yet). */
    fun tier(ch: Channel): String? { version; return synchronized(tiers) { tiers[nameKey(ch)] } }
    fun tierAllows(t: String): Boolean = t != "no" && ages.indexOf(t).let { it >= 0 && it <= ages.indexOf(Kids.age).coerceAtLeast(0) }

    fun loadTiers(ctx: Context) {
        if (tiersLoaded) return
        tiersLoaded = true
        runCatching {
            val o = JSONObject(file(ctx).readText())
            synchronized(tiers) { o.keys().forEach { tiers[it] = o.getString(it) } }
            version++
        }
    }

    private fun saveTiers(ctx: Context) = runCatching {
        file(ctx).writeText(JSONObject(synchronized(tiers) { tiers.toMap() }).toString())
    }

    /** Grown-up rules changed: Claude looks at everything again. */
    fun forgetVerdicts(ctx: Context) {
        synchronized(tiers) { tiers.clear() }
        runCatching { file(ctx).delete() }
        Opt.set(BOOSTED, "")
        Kids.clearAiVerdicts()
        version++
    }

    // Obviously not kids channels: never worth asking about.
    private val notKids = Regex("(?i)\\b(sports?|news|ppv|nfl|nba|nhl|mlb|ufc|wwe|espn|dazn|sky\\s*sports|bein|golf|racing|f1|soccer|football|cricket|" +
        "radio|xxx|adult|18\\+|porn|playboy|weather|business|bloomberg|cnbc|cnn|msnbc|fox\\s*news|parliament|religio\\w*|church|shopping|qvc|hsn|bet|casino)\\b")

    private val schema by lazy { com.anthropic.models.messages.JsonOutputFormat.Schema.builder()
        .putAdditionalProperty("type", com.anthropic.core.JsonValue.from("object"))
        .putAdditionalProperty("properties", com.anthropic.core.JsonValue.from(mapOf("kids" to mapOf("type" to "array", "items" to mapOf(
            "type" to "object", "properties" to mapOf("i" to mapOf("type" to "integer"), "age" to mapOf("type" to "string", "enum" to ages)),
            "required" to listOf("i", "age"), "additionalProperties" to false)))))
        .putAdditionalProperty("required", com.anthropic.core.JsonValue.from(listOf("kids")))
        .putAdditionalProperty("additionalProperties", com.anthropic.core.JsonValue.from(false))
        .build() }

    @Volatile private var sorting = false

    /**
     * Asks Claude about channels it hasn't seen (up to 1,500 a run, 300 at a time), for a kids profile with the AI key.
     * Channels the name rules already find come first. Results are saved, so each name is asked about once.
     */
    suspend fun sortChannels(ctx: Context, all: List<Channel>) {
        if (sorting || !Ai.any || all.isEmpty()) return
        sorting = true
        try {
            withContext(Dispatchers.IO) {
                loadTiers(ctx)
                val todo = all.asSequence().filter { !notKids.containsMatchIn(it.name + " " + it.group) }
                    .distinctBy { nameKey(it) }.filter { k -> nameKey(k).length >= 2 && synchronized(tiers) { nameKey(k) !in tiers } }
                    .sortedByDescending { Kids.looksKids(it) }.take(1500).toList()
                for (batch in todo.chunked(300)) {
                    val found = runCatching { ask(batch) }.getOrNull() ?: break
                    synchronized(tiers) { batch.forEachIndexed { n, ch -> tiers[nameKey(ch)] = found[n] ?: "no" } }
                    saveTiers(ctx)
                    withContext(Dispatchers.Main) { version++ }
                }
            }
        } finally { sorting = false }
    }

    private fun ask(batch: List<Channel>): Map<Int, String> {
        val rules = Opt.str(RULES, "").trim()
        val params = com.anthropic.models.messages.MessageCreateParams.builder().cacheControl(AiPicks.CACHE).forTask(AiModels.Task.KIDS_CHECK).maxTokens(6000L)
            .outputConfig(com.anthropic.models.messages.OutputConfig.builder().effort(AiModels.effort(AiModels.Task.KIDS_CHECK))
                .format(com.anthropic.models.messages.JsonOutputFormat.builder().schema(schema).build()).build())
            .system("You sort live TV channels for a family app's Kid Mode. Each numbered line is a channel name and its playlist group. " +
                "List only channels made for children or the whole family: kids and preschool networks (Nick Jr, Disney Junior, PBS Kids, " +
                "CBeebies, Baby TV...), cartoon networks without grown-up blocks, and 24/7 channels of a single kids show. For each, give the youngest " +
                "age group it suits: little (2-5), kids (6-8), preteen (9-12) or teen (13-15). Leave out everything else: general entertainment, " +
                "movies, news, sports, music video, documentary channels with grown-up content, channels with adult blocks (Adult Swim, Comedy " +
                "Central, MTV, FX), and anything you're not sure about." +
                (if (rules.isNotEmpty()) " A parent added these rules; leave out channels they rule out: $rules" else ""))
            .addUserMessage(batch.mapIndexed { n, c -> "$n. ${c.name} | ${c.group}" }.joinToString("\n")).build()
        val text = Ai.text(params)
        val a = JSONObject(text).getJSONArray("kids")
        return (0 until a.length()).map { a.getJSONObject(it) }.associate { it.getInt("i") to it.getString("age") }
    }

    /** Titles Claude put first because of the grown-up rules ("more science and nature"). */
    fun boosted(): Set<String> = Opt.str(BOOSTED, "").split(",").filter { it.isNotEmpty() }.toSet()
    fun addBoosted(keys: List<String>) { Opt.set(BOOSTED, (boosted() + keys).take(500).joinToString(",")) }

    // ---------- What's on now ----------

    /** Set by Live TV: the programme on a channel right now (null when the guide doesn't say). */
    @Volatile var nowOn: ((Channel) -> Programme?)? = null

    private val grownBlocks = Regex("(?i)\\b(adult\\s*swim|\\[as]|toonami|after\\s*dark|late\\s*night|uncensored|uncut|explicit|" +
        "rated\\s*r\\b|r-rated|18\\+|mature|nsfw|horror|slasher|thriller|erotic\\w*|sex\\w*|nud(e|ity)|xxx)\\b")
    private val grownDesc = Regex("(?i)\\b(erotic\\w*|sex(ual|y)?|nudity|naked|graphic\\s+violence|strong\\s+language|adult\\s*swim)\\b")

    /** False while the channel shows something grown-up (by the guide's title, description or the title's age rating). */
    fun airingOk(ch: Channel): Boolean {
        tick
        val p = nowOn?.invoke(ch) ?: return true
        if (grownBlocks.containsMatchIn(p.title) || grownDesc.containsMatchIn(p.desc)) return false
        if (p.categories.any { grownBlocks.containsMatchIn(it) }) return false
        // The title's age rating, when the info drawer already looked it up (never a new lookup from here).
        val cert = GuideMeta.cachedInfo(p)?.certification ?: return true
        return Kids.ratingOk(cert)
    }

    // ---------- Bedtime ----------

    private fun minutesOf(hhmm: String): Int? = hhmm.split(":").takeIf { it.size == 2 }?.let { (h, m) -> h.toIntOrNull()?.let { hh -> m.toIntOrNull()?.let { hh * 60 + it } } }
    private fun nowMinutes(): Int = Calendar.getInstance().let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
    @Volatile private var extraUntil = 0L

    /** Minutes until bedtime (0..30 means winding down), or null when bedtime is off or it's more than 30 minutes away. */
    fun minutesToBed(): Int? {
        tick
        val bed = minutesOf(Opt.str(BEDTIME, "")) ?: return null
        val left = ((bed - nowMinutes()) + 1440) % 1440
        return left.takeIf { it in 1..30 }
    }
    fun windingDown(): Boolean = Profiles.kids && minutesToBed() != null

    /** Between bedtime and wake-up time, unless a grown-up gave more time. */
    fun asleep(): Boolean {
        tick
        if (!Profiles.kids || System.currentTimeMillis() < extraUntil) return false
        val bed = minutesOf(Opt.str(BEDTIME, "")) ?: return false
        val wake = minutesOf(Opt.str(WAKE, "07:00")) ?: 420
        val now = nowMinutes()
        return if (bed > wake) now >= bed || now < wake else now in bed until wake
    }
    fun giveMoreTime() { extraUntil = System.currentTimeMillis() + 30 * 60_000L; tick++ }

    // ---------- Daily screen time ----------

    /** Settings › Kid Mode: minutes of watching a day per kids profile (0 = no limit). */
    const val DAILY = "kids_daily_minutes"
    private fun usedKey() = "kids_used_" + (Profiles.active?.id ?: "kid") + "_" + java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())
    fun usedToday(): Int = Opt.int(usedKey(), 0)
    /** Called once a minute while something plays on a kids profile (Live TV, Plex, YouTube, My Channels). */
    fun countMinute() { Opt.set(usedKey(), usedToday() + 1) }
    fun minutesLeft(): Int? = Opt.int(DAILY, 0).takeIf { it > 0 }?.let { (it - usedToday()).coerceAtLeast(0) }
    /** Today's allowance is used up, unless a grown-up gave more time. */
    fun timeUp(): Boolean { tick; return Profiles.kids && System.currentTimeMillis() >= extraUntil && minutesLeft() == 0 }

    /** True while the "taking a break" prompt shows (a kids channel just started something grown-up). */
    var onBreak by mutableStateOf(false)

    /** Calm shows first while winding down (gentle words in the title, story or genres). */
    private val calm = Regex("(?i)\\b(bed\\s*time|sleep\\w*|good\\s*night|lullab\\w*|calm|gentle|quiet|cozy|cosy|nature|ocean|stars?|moon|story\\s*time|yoga|" +
        "mindful\\w*|relax\\w*|daniel\\s*tiger|bluey|peppa|puffin\\s*rock|sarah\\s*&\\s*duck|hey\\s*duggee|in\\s*the\\s*night\\s*garden|charlie\\s*and\\s*lola)\\b")
    fun isCalm(i: PlexItem): Boolean = calm.containsMatchIn(i.title + " " + i.summary.orEmpty() + " " + i.genres.joinToString(" "))

    /** Kids profile on: the minute clock, Claude's channel sort, and stopping a channel when a grown-up block starts. */
    @Composable
    fun Run(live: LiveViewModel) {
        val ctx = LocalContext.current
        if (!Profiles.kids) return
        LaunchedEffect(Unit) { loadTiers(ctx); while (true) { delay(60_000); if (RingDoor.anyPlaying() && !asleep()) countMinute(); tick++ } }
        // What's on is checked every 15 seconds, so a grown-up block is caught as it starts.
        var check by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) { while (true) { delay(15_000); check++ } }
        LaunchedEffect(live.allChannels.size) { if ("live" in Kids.allowed) runCatching { sortChannels(ctx, live.allChannels) } }
        LaunchedEffect(tick, check) {
            val cur = live.current ?: return@LaunchedEffect
            // Their own channels (made from kids' Plex titles) are always fine; a playlist channel must still pass.
            if (MyChannels.defOf(cur) != null) return@LaunchedEffect
            if (live.player.isPlaying && !Kids.isKidsChannel(cur)) {
                live.player.pause()
                onBreak = true
            }
        }
    }
}

/** At bedtime on a kids profile: everything pauses and a goodnight screen covers the app until morning. */
@Composable
fun BedtimeGate() {
    if (!Profiles.kids) return
    val asleep = KidsGuard.asleep()
    val timeUp = !asleep && KidsGuard.timeUp()
    if (!asleep && !timeUp) return
    LaunchedEffect(Unit) { while (true) { RingDoor.pauseTracked(); MusicPlayer.pause(); delay(5_000) } }
    var pin by remember { mutableStateOf("") }
    var asking by remember { mutableStateOf(false) }
    val glow = rememberInfiniteTransition(label = "moon").animateFloat(0.92f, 1.08f, infiniteRepeatable(tween(2200), RepeatMode.Reverse), label = "m")
    // A full-screen dialog: it takes every button press, so nothing behind it can be picked with the remote.
    androidx.compose.ui.window.Dialog(onDismissRequest = {}, properties = androidx.compose.ui.window.DialogProperties(
        dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF0B1033), Color(0xFF1B1F5C), Color(0xFF2A2470)))),
        contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(32.dp)) {
            Text(if (timeUp) "⏰" else "🌙", fontSize = 96.sp, modifier = Modifier.scale(glow.value))
            Text(Ui.tr(if (timeUp) "That's all the TV for today{0}!" else "Time for bed{0}!").replace("{0}", Profiles.active?.name?.let { ", $it" } ?: ""), color = Color.White,
                fontSize = 40.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center)
            Text(Ui.tr(if (timeUp) "Time to play, read or go outside. See you tomorrow!" else "The TV is sleeping too. See you in the morning!"),
                color = Color(0xCCFFFFFF), fontSize = 20.sp, textAlign = TextAlign.Center)
            if (!asking) {
                Text(Ui.tr("Grown-ups: 30 more minutes"), color = Color(0x99FFFFFF), fontSize = 14.sp,
                    modifier = Modifier.padding(top = 30.dp).focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50))
                        .clickable { if (Kids.exitPinSet()) asking = true else KidsGuard.giveMoreTime() }.padding(horizontal = 16.dp, vertical = 8.dp))
            } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 24.dp)) {
                OutlinedTextField(pin, { pin = it.filter { c -> c.isDigit() }.take(4); if (pin.length == 4) { if (Kids.exitPinOk(pin)) KidsGuard.giveMoreTime(); pin = ""; asking = false } },
                    singleLine = true, label = { Text(Ui.tr("Kid Mode PIN")) }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), modifier = Modifier.width(200.dp))
            }
        }
    }
    }
}

/** Settings > Kid Mode: bedtime and grown-up rules. */
@Composable
fun KidsGuardSettings() {
    val ctx = LocalContext.current
    SettingsDivider()
    ChoiceRow("Bedtime", KidsGuard.BEDTIME, "", listOf("" to "Off") + listOf("19:00", "19:30", "20:00", "20:30", "21:00", "21:30", "22:00").map { it to it },
        note = "30 minutes before, no next episode starts by itself and calm shows come first. At bedtime everything pauses and a goodnight screen stays until morning. The Kid Mode PIN gives 30 more minutes.")
    if (Opt.str(KidsGuard.BEDTIME, "").isNotEmpty()) {
        SettingsDivider()
        ChoiceRow("Wake-up time", KidsGuard.WAKE, "07:00", listOf("06:00", "06:30", "07:00", "07:30", "08:00", "09:00").map { it to it })
    }
    SettingsDivider()
    ChoiceRow("Daily screen time", KidsGuard.DAILY + "_choice", Opt.int(KidsGuard.DAILY, 0).toString(), listOf("0" to "No limit") + listOf(30, 60, 90, 120, 180, 240).map { "$it" to "$it min" },
        note = "Watching counts on each kids profile (Live TV, Plex, YouTube). When it's used up, a \"That's all the TV for today\" screen stays until tomorrow; the Kid Mode PIN gives 30 more minutes.") {
        Opt.set(KidsGuard.DAILY, it.toIntOrNull() ?: 0)
    }
    SettingsDivider()
    SwitchRow("Allow kid-safe YouTube search", KidsTv.TUBE_SEARCH, false, "Off: kids only see approved channels. On: search shows other videos too, with strict filters (no Shorts, no live streams, no scary or grown-up words)")
    SettingsDivider()
    var rules by remember { mutableStateOf(Opt.str(KidsGuard.RULES, "")) }
    Column(Modifier.padding(horizontal = 22.dp, vertical = 12.dp)) {
        Text("Rules for Claude", style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
        Text("In your own words, e.g. \"No loud, hyper shows\" or \"More science and nature\". With the AI key, Claude follows them when it checks shows, " +
            "movies and live channels for kids: it hides what the rules rule out and puts what they ask for first. Rules never unlock anything the age level hides.",
            style = androidx.compose.material3.MaterialTheme.typography.bodySmall)
        OutlinedTextField(rules, { rules = it.take(400) }, minLines = 2, maxLines = 4, label = { Text("Rules") },
            modifier = Modifier.padding(top = 6.dp).fillMaxWidth())
        androidx.compose.material3.TextButton(onClick = {
            Opt.set(KidsGuard.RULES, rules.trim()); KidsGuard.forgetVerdicts(ctx)
            android.widget.Toast.makeText(ctx, Ui.tr("Saved. Claude checks everything again the next time a kids profile opens."), android.widget.Toast.LENGTH_LONG).show()
        }, modifier = Modifier.focusRing()) { Text("Save rules") }
    }
    SettingsDivider()
    Text("Live channels: Claude sorts your playlist's channels by age the first time a kids profile opens Live TV (with the AI key), and a kids channel " +
        "is hidden while it shows something grown-up (Adult Swim at night, a late movie rated above the kids' age).",
        style = androidx.compose.material3.MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 22.dp, vertical = 10.dp))
}
