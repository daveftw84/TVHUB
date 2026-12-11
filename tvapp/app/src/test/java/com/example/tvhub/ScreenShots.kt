package com.example.tvhub

import android.os.Looper
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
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
 * Opens the real app on a simulated TV and phone and saves a picture of each main screen to build/shots,
 * so the look can be checked and startup crashes are caught on every build (CI: the "screens" workflow).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
abstract class ScreenShots(private val device: String, private val tv: Boolean) {
    @get:Rule val compose = createEmptyComposeRule()

    private val out = File("build/shots").apply { mkdirs() }
    private val problems = StringBuilder()

    private fun settle(seconds: Long) {
        repeat(seconds.toInt() * 4) {
            shadowOf(Looper.getMainLooper()).idleFor(250, TimeUnit.MILLISECONDS)
            compose.mainClock.advanceTimeBy(250)
        }
    }

    private fun shot(name: String) {
        runCatching { compose.onRoot().captureRoboImage(File(out, "${device}_$name.png").path) }
            .onFailure { problems.append("$name: ${it.stackTraceToString().take(3000)}\n\n") }
    }

    @Test
    fun screens() {
        compose.mainClock.autoAdvance = false
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        // Robolectric's TV setting doesn't change the device type; Android TV and Fire TV report "leanback".
        if (tv) shadowOf(app.packageManager).setSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK, true)
        val first = runCatching { ActivityScenario.launch(MainActivity::class.java) }
        first.exceptionOrNull()?.let { problems.append("launch: ${it.stackTraceToString().take(6000)}\n\n") }
        val scenario = first.getOrNull()
        if (scenario != null) {
            settle(3)
            shot("0_first_start")
            Opt.set("onboarded", true)
            Profiles.chosen = true
            Tips.enabled = false   // the first-visit tip bubbles would cover each screen
            // The setup wizard and the Setup page (nothing is signed in here).
            SetupUi.showAll = false
            runCatching { scenario.recreate() }
            for (st in listOf(SetupStep.WELCOME, SetupStep.LIVE, SetupStep.PLEX, SetupStep.DONE)) {
                SetupUi.open(st); settle(2); shot("setup_" + st.name.lowercase())
            }
            SetupUi.wizard = false; SetupUi.page = true; settle(2); shot("setup_page")
            SetupUi.page = false
            SetupUi.showAll = true   // the rest shows every section, as if Live TV and Plex were added
            for (tab in listOf("HOME", "LIVE", "GUIDE", "MOVIES", "SHOWS", "YOUTUBE", "MUSIC", "SPORTS", "GAMES")) {
                Opt.set(Opt.START_TAB, tab)
                runCatching { scenario.recreate() }.onFailure { problems.append("$tab open: ${it.stackTraceToString().take(4000)}\n\n") }
                SetupUi.page = false; SetupUi.wizard = false
                settle(if (tab == "HOME") 8 else 3)   // Home's artwork comes from the internet
                shot(tab.lowercase())
                if (tab == "HOME") {
                    // Back on a TV brings in the side menu (hidden otherwise).
                    runCatching { scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() } }
                    settle(1)
                    shot("home_back")
                }
            }
        }
        CrashLog.let { runCatching { File(out, "${device}_crashlog.txt").writeText(it.read(androidx.test.core.app.ApplicationProvider.getApplicationContext()) ?: "") } }
        File(out, "${device}_problems.txt").writeText(problems.toString().ifEmpty { "none\n" })
    }
}

@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvScreens : ScreenShots("tv", true)

@Config(sdk = [34], qualifiers = "w411dp-h891dp-port-xxhdpi")
class PhoneScreens : ScreenShots("phone", false)
