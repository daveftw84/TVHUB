package com.example.tvhub

import android.os.Looper
import android.view.KeyEvent
import androidx.compose.runtime.MutableState
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit

/** The TV guide with a made-up evening of programmes, driven with the remote (guide_problems.txt, guide_*.png). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class GuideRemoteScreens {
    @get:Rule val compose = createEmptyComposeRule()
    private val out = File("build/shots").apply { mkdirs() }
    private val steps = StringBuilder(); private val problems = StringBuilder()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var vm: LiveViewModel
    private val app get() = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()

    private fun settle(ms: Long) = repeat((ms / 50).toInt()) {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
        compose.mainClock.advanceTimeBy(50)
    }
    private fun key(code: Int, action: Int, repeat: Int = 0) = scenario.onActivity { it.dispatchKeyEvent(KeyEvent(0L, 0L, action, code, repeat)) }
    private fun press(code: Int, times: Int = 1) = repeat(times) { key(code, KeyEvent.ACTION_DOWN); key(code, KeyEvent.ACTION_UP); settle(300) }
    private fun hold(code: Int) { key(code, KeyEvent.ACTION_DOWN); settle(500); repeat(4) { key(code, KeyEvent.ACTION_DOWN, it + 1); settle(50) }; settle(500); key(code, KeyEvent.ACTION_UP); settle(500) }

    /** "Channel, Programme" in the grid, or the text of a line in a list. */
    private fun focused(): String = compose.onAllNodes(isFocused()).fetchSemanticsNodes().joinToString(" + ") { n ->
        n.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString() ?: n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: "(no text)" }
    private fun shows(text: String) = compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun check(step: String, wanted: String, vararg more: Pair<String, Boolean>) {
        val f = focused()
        val bad = (listOf("\"$wanted\" selected" to (f == wanted)) + more).filter { !it.second }.joinToString { it.first }
        val line = "$step: ${if (bad.isEmpty()) "ok" else "WRONG, expected $bad"} [selected: $f]\n"
        steps.append(line); if (bad.isNotEmpty()) problems.append(line)
    }
    private fun shot(name: String) { runCatching { compose.onRoot().captureRoboImage(File(out, "guide_$name.png").path) }.onFailure { problems.append("$name picture: ${it.message}\n") } }
    private fun <T> put(name: String, value: T) {
        val f = LiveViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(vm) as MutableState<T>).value = value
    }

    @Test fun guide() {
        try { run() } catch (e: Throwable) { problems.append("stopped: ${e.stackTraceToString().take(5000)}\n") }
        File(out, "guide_steps.txt").writeText(steps.toString())
        File(out, "guide_problems.txt").writeText(problems.toString().ifEmpty { "none\n" })
    }

    private fun run() {
        compose.mainClock.autoAdvance = false
        shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK, true)
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        // The boxes, without a screen: they touch, holes are empty, overlaps are cut.
        fun p(a: Long, b: Long) = Programme("x", "$a-$b", "", a, b)
        val cut = guideSlots(listOf(p(0, 5), p(8, 12), p(12, 20), p(18, 25), p(25, 25), p(30, 40)), 10, 35).joinToString { "${it.start}-${it.end}${if (it.p == null) "e" else ""}" }
        if (cut != "8-12, 12-20, 20-25, 25-30e, 30-40") problems.append("boxes: $cut\n")

        // The tests start the app without the piece that sets up reminders (on a device Android does it).
        runCatching { androidx.work.WorkManager.initialize(app, androidx.work.Configuration.Builder().build()) }
        freshSettings(app); Opt.init(app); Opt.set("onboarded", true); Opt.set(Opt.START_TAB, "GUIDE"); Opt.set(LangMode.FREE, false); Opt.set(Opt.LIVE_RECONNECT, false)
        Profiles.chosen = true; Tips.enabled = false; SetupUi.wizard = false; SetupUi.page = false; SetupUi.showAll = true
        scenario = ActivityScenario.launch(MainActivity::class.java)
        SetupUi.wizard = false; SetupUi.page = false
        scenario.onActivity { vm = ViewModelProvider(it)[LiveViewModel::class.java] }
        val quiet = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val (channels, epg) = evening("http://127.0.0.1:${quiet.localPort}")
        scenario.onActivity { put("epg", epg); put("allChannels", channels); vm.play(channels[3]); vm.toggleFavorite(channels[0]) }
        settle(3_000)

        val ok = KeyEvent.KEYCODE_DPAD_CENTER; val up = KeyEvent.KEYCODE_DPAD_UP; val down = KeyEvent.KEYCODE_DPAD_DOWN
        val left = KeyEvent.KEYCODE_DPAD_LEFT; val right = KeyEvent.KEYCODE_DPAD_RIGHT; val back = KeyEvent.KEYCODE_BACK
        check("the guide opens on the channel playing", "NBC, Two and a Half Men", "its episode" to shows("Large Birds"), "its number" to shows("4"), "the next hours" to shows("The Firm")); shot("1_open")
        press(right); check("right: what's next", "NBC, Law and Order")
        press(right, 2); check("right, on past the edge", "NBC, Late News", "the time line moved" to shows("Late News")); shot("2_later")
        press(left, 3); check("left, back to now", "NBC, Two and a Half Men")
        press(left); check("left: what was on", "NBC, Early Show")
        press(right); press(down); check("down: on now there too", "CBS, Late Show")
        press(up, 2); check("up", "FOX, American Idol")
        press(down, 30); check("down to the last channel, without a guide", "No Guide", "says so" to shows("No guide information")); shot("3_last")
        press(right, 3); press(left, 3); check("left and right in an empty row", "No Guide")
        press(KeyEvent.KEYCODE_CHANNEL_UP); var n = 0; while (!focused().startsWith("TSN") && n++ < 20) press(up)
        press(KeyEvent.KEYCODE_PROG_RED); check("red: now", "TSN, FIFA World Cup Soccer")
        press(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD); check("⏩: two hours on", "TSN, Nascar Racing")
        press(KeyEvent.KEYCODE_PROG_RED); check("red: back to now", "TSN, FIFA World Cup Soccer")

        // Hold OK: options; the press that opened them doesn't pick the first line.
        val sel = focused(); val playing = vm.current
        hold(ok); check("hold OK: options", "▶  Watch now", "nothing started" to (vm.current == playing), "record" to shows("Record until it ends")); shot("4_options")
        press(up); check("up at the top of the list stays", "▶  Watch now"); press(down, 20); check("down to the end stays", "☰  Categories")
        press(ok); check("categories", "All"); shot("5_categories")
        press(down); press(back); check("Back closes the list", sel)
        press(KeyEvent.KEYCODE_PROG_YELLOW); press(down, 20); press(ok); settle(500)
        check("yellow: another category", "TNT, Film One", "its name below" to shows("Movies")); shot("6_category")

        // Something later: remind me, record it, take both back.
        press(right); press(ok); check("OK on something later: options", "⏰  Remind me when it starts"); press(ok)
        check("reminder set", "TNT, Film Two", "saved" to Reminders.list(app).any { it.title == "Film Two" }, "marked" to shows("⏰"))
        press(ok); check("the reminder can be taken back", "⏰  Remove reminder"); press(ok)
        val two = epg["g8"]!![1]
        press(ok); press(down); check("record", "⏺  Record it"); press(ok)
        check("recording set", "TNT, Film Two", "saved" to ScheduledRecordings.isScheduled(two.start, "Film Two"), "no reminder left" to Reminders.list(app).none { it.title == "Film Two" })
        press(ok); press(down); check("the recording can be taken back", "⏺  Cancel the recording"); press(ok)
        check("recording gone", "TNT, Film Two", "not saved" to !ScheduledRecordings.isScheduled(two.start, "Film Two"), "not armed again" to ScheduledRecordings.upcoming(app).isEmpty())
        press(KeyEvent.KEYCODE_PROG_BLUE); check("blue: favorite", "TNT, Film Two", "saved" to ("t8" in vm.favorites)); press(KeyEvent.KEYCODE_PROG_BLUE)

        press(left); press(ok); settle(1_000)
        check("OK on what's on now: watch it", focused(), "it plays" to (vm.current?.name == "TNT"), "the guide is gone" to !shows("Hold OK for options"))
        quiet.close()
    }
}

/** The settings object outlives a test in the same process and would go on reading the one before's. */
private fun freshSettings(app: android.app.Application) =
    Opt::class.java.getDeclaredField("p").apply { isAccessible = true }.set(Opt, app.getSharedPreferences("tvhub", android.content.Context.MODE_PRIVATE))

/** Fourteen channels (the last one without a guide) and what's on them around now. */
private fun evening(server: String): Pair<List<Channel>, Map<String, List<Programme>>> {
        val names = listOf("CNN", "TSN", "FOX", "NBC", "CBS", "HBO", "Starz", "ESPN", "TNT", "AMC", "FX", "Syfy", "Bravo", "No Guide")
        val channels = names.mapIndexed { i, n -> Channel(n, "$server/$i.ts", if (i < 8) "Main" else "Movies", null, "g$i", uid = "t$i") }
        val now = System.currentTimeMillis(); val m = 60_000L; val slot = now - now % (30 * m)
        // Minutes before (after) this half hour where each one starts, and what it is.
        fun line(i: Int, vararg at: Pair<Int, String>) = "g$i" to at.toList().zipWithNext { a, b ->
            Programme("g$i", a.second, "Jake is getting ready to start a new school as he advances to junior high. Alan and Charlie take him school shopping.", slot + a.first * m, slot + b.first * m, subTitle = if (i == 3) "Large Birds, Spiders and Mom" else "", season = if (i == 3) 5 else 0, episode = if (i == 3) 1 else 0) }
        val epg = mapOf(
            line(0, -60 to "Heroes", 0 to "Newsroom", 60 to "Anderson Cooper", 90 to "Newsnight", 300 to "End"),
            line(1, -30 to "FIFA World Cup Soccer", 60 to "Nascar Racing", 180 to "Euro Sports", 300 to "End"),
            line(2, -90 to "Thirty Seconds", 0 to "American Idol", 75 to "The Simpsons", 105 to "Family Guy", 300 to "End"),
            line(3, -60 to "Early Show", -15 to "Two and a Half Men", 45 to "Law and Order", 60 to "The Firm", 150 to "Late News", 300 to "End"),
            line(4, -30 to "Late Show", 30 to "The Mentalist", 60 to "Let's Make a Deal", 300 to "End"),
            line(5, -30 to "Project A", 60 to "Game of Thrones", 120 to "Super Machines", 300 to "End"),
            line(6, -60 to "First Film", 0 to "The Karate Kid", 45 to "How Do You Know", 300 to "End"),
            line(7, 0 to "World Series", 75 to "US Open", 120 to "Champions League", 300 to "End"),
            line(8, -30 to "Film One", 45 to "Film Two", 300 to "End"), line(9, 0 to "Film Three", 120 to "Film Four", 300 to "End"),
            line(10, -120 to "Film Five", 300 to "End"), line(11, 0 to "Film Six", 300 to "End"), line(12, 0 to "Film Seven", 300 to "End"))
        return channels to epg
}

/** The same evening on a phone (phone_guide_problems.txt, phone_guide_filled.png). */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w384dp-h832dp-port-xhdpi")
class GuidePhoneScreens {
    @get:Rule val compose = createEmptyComposeRule()
    private val out = File("build/shots").apply { mkdirs() }
    private val problems = StringBuilder()
    private fun settle(ms: Long) = repeat((ms / 50).toInt()) {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
        compose.mainClock.advanceTimeBy(50)
    }

    @Test fun guide() {
        try { run() } catch (e: Throwable) { problems.append("stopped: ${e.stackTraceToString().take(5000)}\n") }
        File(out, "phone_guide_problems.txt").writeText(problems.toString().ifEmpty { "none\n" })
    }

    private fun run() {
        compose.mainClock.autoAdvance = false
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        freshSettings(app); Opt.init(app); Opt.set("onboarded", true); Opt.set(Opt.START_TAB, "GUIDE"); Opt.set(LangMode.FREE, false)
        Profiles.chosen = true; Tips.enabled = false; SetupUi.wizard = false; SetupUi.page = false; SetupUi.showAll = true
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        SetupUi.wizard = false; SetupUi.page = false
        val (channels, epg) = evening("http://127.0.0.1:9")
        scenario.onActivity {
            val vm = ViewModelProvider(it)[LiveViewModel::class.java]
            fun <T> put(name: String, value: T) {
                val f = LiveViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST") (f.get(vm) as MutableState<T>).value = value
            }
            put("epg", epg); put("allChannels", channels); vm.toggleFavorite(channels[0])
        }
        settle(3_000)
        compose.onRoot().captureRoboImage(File(out, "phone_guide_filled.png").path)
        for (t in listOf("CNN", "14", "Newsroom", "Two and a Half Men"))
            if (compose.onAllNodes(hasText(t, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isEmpty()) problems.append("\"$t\" isn't on the page\n")
    }
}
