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

    // --- Home's backdrop and black logos ---

    private fun png(w: Int, h: Int, draw: (android.graphics.Canvas, android.graphics.Paint) -> Unit): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { draw(android.graphics.Canvas(it), android.graphics.Paint()) }

    /** Lettering, more or less: upright bars in [color], on nothing; [edge] draws a light outline inside them. */
    private fun logo(color: Int, edge: Int? = null) = png(400, 120) { c, p ->
        for (x in 10 until 400 step 80) {
            p.color = color; c.drawRect(x.toFloat(), 5f, x + 40f, 115f, p)
            edge?.let { p.color = it; c.drawRect(x + 10f, 15f, x + 30f, 105f, p) }
        }
    }

    @Test
    fun look() {
        problems.setLength(0)
        try { home() } catch (e: Throwable) { problems.append("stopped: ${e.stackTraceToString().take(5000)}\n") }
        File(out, "look_problems.txt").writeText(problems.toString().ifEmpty { "none\n" })
    }

    private fun home() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val black = android.graphics.Color.BLACK; val white = android.graphics.Color.WHITE
        fun dark(name: String, b: Bitmap, want: Boolean) {
            val got = isDarkLogo(android.graphics.drawable.BitmapDrawable(app.resources, b))
            if (got != want) problems.append("$name logo: drawn in white = $got, wanted $want\n")
        }
        dark("black", logo(black), true)
        dark("white", logo(white), false)
        dark("red", logo(0xFFE50914.toInt()), false)
        dark("gold", logo(0xFFD4A017.toInt()), false)
        dark("black with white inside", logo(black, white), false)
        dark("black box", png(400, 120) { c, _ -> c.drawColor(black) }, false)

        // A pretend Plex server that only has pictures: a cyan backdrop and a black logo.
        fun bytes(b: Bitmap) = java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val art = bytes(png(640, 360) { c, _ -> c.drawColor(android.graphics.Color.CYAN) }); val logo = bytes(logo(black))
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { s ->
                    val r = s.getInputStream().bufferedReader(); val line = r.readLine().orEmpty()
                    while (!r.readLine().isNullOrEmpty()) { /* the rest of the request */ }
                    val body = if (line.contains("zlogo")) logo else if (line.contains("zart")) art else null
                    val head = if (body != null) "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\n" else "HTTP/1.1 404 Not Found\r\n"
                    s.getOutputStream().apply { write("${head}Content-Length: ${body?.size ?: 0}\r\nConnection: close\r\n\r\n".toByteArray()); body?.let { write(it) }; flush() }
                }
            }
        }

        compose.mainClock.autoAdvance = false
        shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK, true)
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        Opt.init(app)
        Opt.set("onboarded", true); Opt.set(Opt.START_TAB, "GAMES"); Opt.set(Binge.PREVIEWS, false)
        Profiles.chosen = true; Tips.enabled = false
        SetupUi.wizard = false; SetupUi.page = false; SetupUi.showAll = true
        scenario = ActivityScenario.launch(MainActivity::class.java)
        SetupUi.wizard = false; SetupUi.page = false
        scenario.onActivity { vm = ViewModelProvider(it)[PlexViewModel::class.java] }
        settle(500)
        val url = "http://127.0.0.1:${server.localPort}"
        val film = HubTitle("Zqxv Vwqz", "2018", null, PlexItem("Zqxv Vwqz", "movie", ratingKey = "z1", year = 2018, art = "/zart", thumb = "/zart", clearLogo = "/zlogo"))
        fun fill() = scenario.onActivity {
            // "Loaded just now", so Home doesn't replace this with what the internet has.
            fun plain(name: String, v: Any) = PlexViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }.set(vm, v)
            plain("hubLoadedFor", "$url|${TraktAccount.signedIn}|${vm.libraries.size}"); plain("hubLoadedAt", System.currentTimeMillis())
            put("server", PlexServer("Test", url, "x")); put<PlexState>("state", PlexState.Ready); put("hubContinue", listOf(film))
            Spotlight.title = film
        }
        fill()
        Opt.set(Opt.START_TAB, "HOME")
        scenario.recreate()
        SetupUi.wizard = false; SetupUi.page = false
        settle(2_000); fill()
        repeat(12) { Thread.sleep(200); settle(300) }   // the pictures load
        val shot = File(out, "tv_home_look.png")
        compose.onRoot().captureRoboImage(shot.path)
        server.close()

        val pic = BitmapFactory.decodeFile(shot.path)
        fun count(xs: IntRange, ys: IntRange, ok: (Int, Int, Int) -> Boolean) = ys.sumOf { y -> xs.count { x ->
            val c = pic.getPixel(x, y); ok(c shr 16 and 255, c shr 8 and 255, c and 255) } }
        val cyan = { r: Int, g: Int, _: Int -> g - r > 12 }
        if (count(1400 until 1900, 150 until 300, cyan) < 50_000) problems.append("the artwork isn't at the top of Home\n")
        val low = count(1400 until 1900, 830 until 1070, cyan)
        if (low > 0) problems.append("the artwork still shows behind the posters ($low pixels)\n")
        // The logo's bars are far bigger than the title in letters would be.
        val lit = count(60 until 900, 90 until 420) { r, g, b -> r > 235 && g > 235 && b > 235 }
        if (lit < 15_000) problems.append("the black logo isn't white ($lit white pixels)\n")
    }
}
