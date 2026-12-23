package com.example.tvhub

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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

/**
 * The Movies page on a TV with a made-up library: moves down the rows with a remote and checks that the row above
 * doesn't leave a cut-off strip of posters under the billboard (movies_remote_problems.txt, tv_movies_rows.png).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class MoviesRemoteScreens {
    @get:Rule val compose = createEmptyComposeRule()

    private val out = File("build/shots").apply { mkdirs() }
    private val problems = StringBuilder()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var vm: PlexViewModel

    private fun settle(ms: Long) = repeat((ms / 50).toInt()) {
        shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
        compose.mainClock.advanceTimeBy(50)
    }

    private fun focused(): String = compose.onAllNodes(isFocused()).fetchSemanticsNodes()
        .joinToString(" + ") { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: "(no text)" }

    private fun <T> put(name: String, value: T) {
        val f = PlexViewModel::class.java.getDeclaredField("$name\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(vm) as MutableState<T>).value = value
    }

    @Test
    fun rows() {
        try { run() } catch (e: Throwable) { problems.append("stopped: ${e.stackTraceToString().take(5000)}\n") }
        File(out, "movies_remote_problems.txt").writeText(problems.toString().ifEmpty { "none\n" })
    }

    private fun run() {
        compose.mainClock.autoAdvance = false
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK, true)
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        Opt.init(app)
        Opt.set("onboarded", true); Opt.set(Opt.START_TAB, "GAMES")
        Opt.set(Binge.PREVIEWS, false)   // no trailers behind the page
        Profiles.chosen = true; Tips.enabled = false
        SetupUi.wizard = false; SetupUi.page = false; SetupUi.showAll = true
        scenario = ActivityScenario.launch(MainActivity::class.java)
        SetupUi.wizard = false; SetupUi.page = false
        scenario.onActivity { vm = ViewModelProvider(it)[PlexViewModel::class.java] }
        settle(500)

        // Bright pink posters, so what's left of one is easy to find in the picture.
        val poster = File(app.cacheDir, "poster.png").also { f ->
            val b = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.MAGENTA) }
            f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val services = listOf("A", "B", "C", "D").map { s ->
            "Service $s" to (1..10).map { n -> HubTitle("Film $s$n", "2018", "file://${poster.path}", PlexItem("Film $s$n", "movie", ratingKey = "$s$n", year = 2018)) }
        }
        fun fill() = scenario.onActivity {
            put("server", PlexServer("Test", "http://127.0.0.1:9", "x"))
            put<PlexState>("state", PlexState.Ready)
            put("hubContinue", listOf(services[0].second[0]))   // so the page doesn't load its own rows from the internet
            put("hubServices", services)
            put("hubDynamic", emptyList<Pair<String, List<HubTitle>>>())
        }
        fill()
        Opt.set(Opt.START_TAB, "MOVIES")
        scenario.recreate()
        SetupUi.wizard = false; SetupUi.page = false
        settle(2_000); fill(); settle(1_000)

        var presses = 0
        val path = StringBuilder(focused())
        while (!focused().contains("Film C") && presses++ < 25) {
            scenario.onActivity {
                it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)); it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_DOWN))
            }
            fill(); settle(800); path.append(" > ").append(focused())
        }
        repeat(6) { Thread.sleep(200); settle(300) }   // the posters load
        val shot = File(out, "tv_movies_rows.png")
        compose.onRoot().captureRoboImage(shot.path)
        if (!focused().contains("Film C")) { problems.append("Down never reached the third row [$path]\n"); return }

        // The row above must really reach under the billboard here (else this checks nothing), and must not be seen there.
        val top = (540 * 0.52f * 2).toInt()   // px, where the rows begin
        val above = compose.onAllNodes(hasText("Film B", substring = true)).fetchSemanticsNodes().maxOfOrNull { it.boundsInRoot.bottom } ?: 0f
        if (above < top + 8) problems.append("the row above isn't at the edge (ends at $above, rows begin at $top): the check needs updating\n")
        val pic = BitmapFactory.decodeFile(shot.path)
        fun pink(rows: IntRange) = rows.sumOf { y -> (0 until pic.width).count { x ->
            val c = pic.getPixel(x, y); (c shr 16 and 255) > 70 && (c and 255) > 70 && (c shr 8 and 255) < 60 } }
        if (pic.height != 1080) problems.append("picture is ${pic.width}x${pic.height}, expected 1080 high\n")
        val strip = pink(top until top + 60)
        if (strip > 0) problems.append("a strip of the row above shows under the billboard ($strip pixels)\n")
        if (pink(top + 140 until 1080) < 10_000) problems.append("the posters of the row you're on aren't there\n")
    }
}
