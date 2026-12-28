package com.example.tvhub

import android.os.Looper
import android.view.KeyEvent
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
 * Drives Live TV with a TV remote (real key presses through the activity) and checks where each press lands.
 * Every step goes to build/shots/tv_remote_steps.txt; the ones that went wrong to tv_remote_problems.txt.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class LiveRemoteScreens {
    @get:Rule val compose = createEmptyComposeRule()

    private val out = File("build/shots").apply { mkdirs() }
    private val steps = StringBuilder()
    private val problems = StringBuilder()
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var vm: LiveViewModel

    private fun settle(ms: Long) = repeat((ms / 50).toInt()) {
        shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
        compose.mainClock.advanceTimeBy(50)
    }

    private fun press(code: Int, wait: Long = 1_000) {
        scenario.onActivity {
            it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code)); it.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        }
        settle(wait)
    }

    private fun focused(): String = compose.onAllNodes(isFocused()).fetchSemanticsNodes()
        .joinToString(" + ") { n -> n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text } ?: "(no text)" }

    private fun shows(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun check(step: String, vararg wanted: Pair<String, Boolean>) {
        val bad = wanted.filter { !it.second }.joinToString { it.first }
        val line = "$step: ${if (bad.isEmpty()) "ok" else "WRONG, expected $bad"} [focus: ${focused()}; playing: ${vm.current?.name}; " +
            "playWhenReady: ${vm.player.playWhenReady}; menu mode: ${vm.listMode}]\n"
        steps.append(line); if (bad.isNotEmpty()) problems.append(line)
    }

    private fun shot(name: String) {
        runCatching { compose.onRoot().captureRoboImage(File(out, "tv_remote_$name.png").path) }
            .onFailure { problems.append("$name picture: ${it.message}\n") }
    }

    private fun setChannels(list: List<Channel>) {
        val f = LiveViewModel::class.java.getDeclaredField("allChannels\$delegate").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(vm) as androidx.compose.runtime.MutableState<List<Channel>>).value = list
    }

    @Test
    fun remote() {
        try { run() } catch (e: Throwable) { problems.append("stopped: ${e.stackTraceToString().take(5000)}\n") }
        File(out, "tv_remote_steps.txt").writeText(steps.toString())
        File(out, "tv_remote_problems.txt").writeText(problems.toString().ifEmpty { "none\n" })
    }

    private fun run() {
        compose.mainClock.autoAdvance = false
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK, true)
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)   // a remote, not a finger
        Opt.init(app)
        Opt.set("onboarded", true); Opt.set(Opt.START_TAB, "LIVE")
        Opt.set(LangMode.FREE, false); Opt.set(Opt.LIVE_RECONNECT, false)   // the test channels go nowhere on purpose
        Profiles.chosen = true; Tips.enabled = false
        SetupUi.wizard = false; SetupUi.page = false; SetupUi.showAll = true
        scenario = ActivityScenario.launch(MainActivity::class.java)
        SetupUi.wizard = false; SetupUi.page = false
        scenario.onActivity { vm = ViewModelProvider(it)[LiveViewModel::class.java] }
        // A server that never answers: the channels stay on "Connecting…" (no error to get in the way of the key checks).
        val quiet = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        setChannels((1..30).map { Channel("Test $it", "http://127.0.0.1:${quiet.localPort}/$it.ts", if (it <= 15) "Alpha" else "Beta", null, null, uid = "t$it") })
        settle(3_000)

        fun picture() = !shows("⏸ Pause") && !shows("▶ Play") && focused() == "(no text)"
        fun inList() = focused().contains("Test ")
        val ok = KeyEvent.KEYCODE_DPAD_CENTER; val back = KeyEvent.KEYCODE_BACK

        check("open Live TV", "nothing playing" to (vm.current == null), "focus in the channel list" to inList()); shot("1_list")
        press(KeyEvent.KEYCODE_DPAD_DOWN); press(ok)
        val a = vm.current
        check("OK on a channel", "it plays" to (a != null), "focus on the picture" to picture())
        press(ok)
        check("OK on the picture", "focus on Pause" to focused().contains("Pause")); shot("2_controls")
        press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        check("play/pause key with controls open", "paused" to !vm.player.playWhenReady, "button says Play" to focused().contains("Play"))
        press(ok)
        check("OK on Play", "playing" to vm.player.playWhenReady, "button says Pause" to focused().contains("Pause"))
        repeat(8) { press(KeyEvent.KEYCODE_DPAD_RIGHT, 300) }
        check("▶ to the last button", "focus on Last channel" to focused().contains("Last channel")); shot("3_controls_end")
        settle(9_000)
        check("controls left alone", "controls hidden, focus on the picture" to picture())
        press(ok); press(back)
        check("Back on the controls", "controls closed, focus on the picture" to picture(), "still playing" to vm.player.playWhenReady)
        press(KeyEvent.KEYCODE_MEDIA_REWIND)
        check("⏪ with nothing to go back to", "same channel, still playing" to (vm.current == a && vm.player.playWhenReady && !vm.behind))
        press(KeyEvent.KEYCODE_MEDIA_PAUSE)
        check("pause key on the picture", "says it's paused" to shows("⏸ Paused")); shot("3b_paused")
        press(KeyEvent.KEYCODE_MEDIA_PLAY)
        check("play key on the picture", "playing" to vm.player.playWhenReady, "no paused sign" to !shows("⏸ Paused"))
        press(KeyEvent.KEYCODE_CHANNEL_UP)
        val b = vm.current
        check("Channel up", "next channel" to (b != null && b != a))
        press(back)
        check("Back on the picture", "focus on the playing channel in the list" to focused().contains(b!!.name), "same channel" to (vm.current == b), "still playing" to vm.player.playWhenReady)
        shot("4_back_list")
        press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_DOWN); press(ok)
        val c = vm.current
        check("pick another channel", "a different one plays" to (c != b), "focus on the picture" to picture())
        press(back); press(back, 2_000)
        check("Back on the list", "focus on Live TV in the menu" to focused().contains("Live TV"), "still playing" to vm.player.playWhenReady); shot("5_menu")
        press(ok, 2_000)
        check("Live TV in the menu", "focus on the playing channel in the list" to focused().contains(c!!.name), "same channel" to (vm.current == c)); shot("6_list_again")
        press(back, 2_000); press(KeyEvent.KEYCODE_DPAD_RIGHT); press(ok, 2_000)
        check("the Guide from the menu", "left Live TV's picture" to !focused().contains("Live TV")); shot("7_guide")
        press(back, 2_000); press(KeyEvent.KEYCODE_DPAD_LEFT); press(ok, 2_000)
        check("back to Live TV from another section", "focus on the playing channel in the list" to focused().contains(c.name), "same channel" to (vm.current == c)); shot("8_list_from_guide")

        // "Search Live TV", as Sports and Home ask for it.
        press(ok)
        scenario.onActivity { vm.searchRequest = "Test 27" }; Thread.sleep(500); settle(1_500); Thread.sleep(500); settle(1_500)
        check("search from another section", "focus on the result" to focused().contains("Test 27")); shot("9_search")
        press(ok)
        check("OK on the result", "it plays" to (vm.current?.name == "Test 27"), "focus on the picture" to picture())

        // A channel that's down says so, and OK tries again.
        scenario.onActivity { vm.play(Channel("Dead", "http://127.0.0.1:9/x.ts", "Alpha", null, null, uid = "dead")) }
        repeat(20) { if (vm.playError == null) { Thread.sleep(250); settle(500) } }
        check("a channel that's down", "says why" to shows("tries again")); shot("10_error")
        press(ok, 100)
        check("OK on a channel that's down", "tried again, no controls" to (!shows("Pause") && vm.current?.name == "Dead"))
        quiet.close()
    }
}
