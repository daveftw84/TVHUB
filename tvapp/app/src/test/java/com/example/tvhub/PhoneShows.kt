package com.example.tvhub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The TV Shows page and Home on a phone with a made-up library (phone_shows_problems.txt, phone_shows_filled.png): buttons on one
 * line, a readable NEW EPISODE label, rows that start at the same edge, and a banner poster without the title on it.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w384dp-h1400dp-port-xhdpi")
class PhoneShowsScreens {
    @get:Rule val compose = createEmptyComposeRule()
    private val out = File("build/shots").apply { mkdirs() }
    private val problems = StringBuilder()
    private lateinit var vm: PlexViewModel

    private fun settle(ms: Long) = repeat((ms / 50).toInt()) {
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()   // a change made by the test is drawn even when nothing else changes
        shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
        compose.mainClock.advanceTimeBy(50)
    }
    private fun <T> put(o: Any, name: String, value: T) {
        val f = o.javaClass.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(o) as MutableState<T>).value = value
    }
    private fun box(text: String) = compose.onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
        .also { if (it == null) problems.append("\"$text\" isn't on the page\n") }

    @Test
    fun page() {
        try { run() } catch (e: Throwable) { problems.append("stopped: ${e.stackTraceToString().take(5000)}\n") }
        File(out, "phone_shows_problems.txt").writeText(problems.toString().ifEmpty { "none\n" })
    }

    private fun run() {
        compose.mainClock.autoAdvance = false
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        Opt.init(app)
        Opt.set("onboarded", true); Opt.set(Opt.START_TAB, "GAMES"); Opt.set(Binge.PREVIEWS, false)
        Opt.set(Tmdb.KEY, "test"); Opt.set(FreeAi.PROVIDER, "custom"); Opt.set(FreeAi.URL, "http://127.0.0.1:9"); Opt.set(FreeAi.MODEL, "test")   // "keys" that reach nothing
        Profiles.chosen = true; Tips.enabled = false
        SetupUi.wizard = false; SetupUi.page = false; SetupUi.showAll = true
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        SetupUi.wizard = false; SetupUi.page = false
        scenario.onActivity { vm = ViewModelProvider(it)[PlexViewModel::class.java] }
        settle(500)

        fun picture(name: String, color: Int) = File(app.cacheDir, "$name.png").also { f ->
            f.outputStream().use { Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }.let { "file://${it.path}" }
        val usual = picture("usual", android.graphics.Color.MAGENTA); val plain = picture("plain", android.graphics.Color.GREEN)
        val cache = Tmdb::class.java.getDeclaredField("cache").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (cache.get(Tmdb) as HashMap<String, Tmdb.Art?>)["tv:615:" + Tmdb.lang()] = Tmdb.Art(usual, null, null, plain)

        val show = PlexItem("Futurama", "show", ratingKey = "f1", year = 1999, thumb = usual, tmdb = "615")
        val id = TraktId("Futurama", null, "615", null, true)
        val futurama = HubTitle("Futurama", "1999", usual, show, traktId = id)
        val episode = HubTitle("The Simpsons", "Up next · S38 · E2", usual, PlexItem("Diary", "episode", ratingKey = "s1", showKey = "s"), resume = true)
        fun fill() = scenario.onActivity {
            put(vm, "server", PlexServer("Test", "http://127.0.0.1:9", "x"))
            put<PlexState>(vm, "state", PlexState.Ready)
            put(vm, "hubContinue", listOf(episode)); put(vm, "hubNewEpisodes", listOf(episode))
            put(vm, "hubTrending", listOf(futurama)); put(vm, "hubMyList", listOf(futurama))
            put(TraktAccount, "signedIn", true)
        }
        fun open(tab: String, file: String): Bitmap {
            fill(); Opt.set(Opt.START_TAB, tab); scenario.recreate()
            SetupUi.wizard = false; SetupUi.page = false
            settle(1_500); fill(); repeat(6) { Thread.sleep(200); settle(300) }
            compose.onRoot().captureRoboImage(File(out, file).path)
            return BitmapFactory.decodeFile(File(out, file).path)
        }
        fun plainPoster(where: String, pic: Bitmap) {
            var green = 0; var pink = 0
            for (y in 200 until 500 step 5) for (x in 0 until pic.width step 5) { val c = pic.getPixel(x, y)
                val r = c shr 16 and 255; val g = c shr 8 and 255; if (g > 80 && r < 60) green++; if (r > 80 && g < 60) pink++ }
            if (green < 1000 || pink > green / 10) problems.append("$where: the banner isn't the poster without a title (green $green, pink $pink)\n")
        }

        val pic = open("SHOWS", "phone_shows_filled.png")
        plainPoster("TV Shows", pic)
        val play = box("▶  Play"); val list = box("In My List"); val info = box("More Info")
        if (play != null && list != null && info != null && (list.height > play.height + 2 || info.height > play.height + 2 || list.top != play.top || list.right > pic.width))
            problems.append("the buttons aren't on one line: play $play, info $info, list $list\n")
        val row = box("Continue Watching"); val ask = box("Ask for something"); box("Tap and say")
        if (row != null && ask != null && kotlin.math.abs(row.left - ask.left) > 2) problems.append("\"Ask for something\" starts at ${ask.left}, the other rows at ${row.left}\n")
        box("NEW EPISODE")?.let { b ->
            val dark = (b.top.toInt() until b.bottom.toInt()).sumOf { y -> (b.left.toInt() until b.right.toInt()).count { x -> pic.getPixel(x, y) and 255 < 90 } }
            if (dark < 60) problems.append("NEW EPISODE can't be read ($dark dark pixels)\n")
        }
        fill(); Opt.set(HOME_ALL, true); Opt.set(Opt.START_TAB, "HOME");   // "Show every row": AI rows are off Home otherwise
        scenario.recreate(); SetupUi.wizard = false; SetupUi.page = false
        // An AI row whose poster has everything at once: IMDb and Rotten Tomatoes scores, the library's own score, and TOP 10 or ✓.
        val digger = HubTitle("Digger", "Trending today", usual, PlexItem("Digger", "movie", ratingKey = "d1", year = 2026, rating = 7.7))
        val hunger = HubTitle("Hunger Games", "Trending today", usual, PlexItem("Hunger Games", "movie", ratingKey = "h1", year = 2026, rating = 9.3))
        settle(1_500); fill(); scenario.onActivity {
            put(vm, "hubContinue", listOf(futurama.copy(progress = .3f)))
            vm.aiScores["d1"] = 7.4 to 91.0; vm.aiScores["h1"] = 8.4 to 100.0; CardBadges.top10 = setOf("h1")
            put(vm, "hubAi", listOf(PlexViewModel.AiRow("Trending online", "today", listOf(digger, hunger))))
        }
        repeat(6) { Thread.sleep(200); settle(300) }
        compose.onRoot().captureRoboImage(File(out, "phone_home_filled.png").path)
        plainPoster("Home", BitmapFactory.decodeFile(File(out, "phone_home_filled.png").path))
        val a = box("★ 7.4 · RT 91%"); val b = box("★ 8.4 · RT 100%"); val top = box("TOP")
        if (b != null && top != null && b.overlaps(top)) problems.append("TOP 10 covers the scores\n")
        val ticks = compose.onAllNodes(hasText("✓"), useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }
        if (a != null && ticks.any { it.overlaps(a) }) problems.append("✓ covers the scores\n")
        for (s in listOf("★ 7.7", "★ 9.3")) if (compose.onAllNodes(hasText(s), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) problems.append("a second score ($s) on a poster\n")

        // The alert, as a phone shows it.
        while (Alerts.showing != null) scenario.onActivity { Alerts.dismiss() }   // a real game's alert (the test has internet)
        scenario.onActivity { Alerts.post("🔥", "Close game · NCAA Women", "Bucknell Bison vs Colgate Raiders\nBUCK by 2 · 0:45 - 4th\n" + Ui.tr("Press OK to watch")) { } }
        repeat(3) { Thread.sleep(100); settle(500) }
        compose.onRoot().captureRoboImage(File(out, "phone_alert.png").path)
        if (box("Tap to watch") == null) problems.append("the alert showing: ${Alerts.showing}\n")
        box("✕")
        for (s in listOf("Press OK", "Back to close")) if (compose.onAllNodes(hasText(s, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()) problems.append("the alert says \"$s\" on a phone\n")

        // Overtime and close games, by league.
        fun game(path: String, period: Int, clock: Double, away: Int, home: Int) = SportsCenter.clutch(Espn.Match("g", "L", "A vs B", 0L, "in", "s",
            Espn.Team("A", null, "$away", short = "A"), Espn.Team("B", null, "$home", short = "B"), emptyList(), path, period = period, clock = clock))
        val women = "basketball/womens-college-basketball"; val men = "basketball/mens-college-basketball"
        fun want(what: String, got: String?, start: String?) { if (if (start == null) got != null else got?.startsWith(start) != true) problems.append("$what: got $got, wanted $start\n") }
        want("women, 3rd quarter, by 9", game(women, 3, 192.0, 50, 41), null)
        want("women, 2nd quarter, last minute, by 2", game(women, 2, 45.0, 30, 28), null)
        want("women, 4th quarter, last minute, by 2", game(women, 4, 45.0, 60, 58), "A by 2")
        want("women, overtime", game(women, 5, 200.0, 70, 70), "Overtime")
        want("men, 2nd half, last minute, by 2", game(men, 2, 45.0, 60, 58), "A by 2")
        want("men, overtime", game(men, 3, 200.0, 70, 70), "Overtime")
        want("NBA, 3rd quarter", game("basketball/nba", 3, 100.0, 70, 70), null)
    }
}
