package com.example.tvhub

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The real app on an Android TV emulator, driven with the remote while a channel really plays. */
@RunWith(AndroidJUnit4::class)
class TvPlayback {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val app = inst.targetContext.applicationContext as Application
    private val problems = ArrayList<String>()
    private lateinit var vm: LiveViewModel
    private fun <T> main(f: () -> T): T { var v: T? = null; inst.runOnMainSync { v = f() }; @Suppress("UNCHECKED_CAST") return v as T }
    private fun say(s: String) = android.util.Log.i("LivePlayback", s)
    private fun press(code: Int, wait: Long = 900) { inst.sendKeyDownUpSync(code); Thread.sleep(wait) }
    /** Everything written on the screen (Compose doesn't answer a search by text, so it's read node by node). */
    private fun texts(): List<String> {
        val out = ArrayList<String>()
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo?) { if (n == null) return; n.text?.let { out += it.toString() }; n.contentDescription?.let { out += it.toString() }; for (i in 0 until n.childCount) walk(n.getChild(i)) }
        walk(inst.uiAutomation.rootInActiveWindow); return out
    }
    private fun shows(t: String): Boolean { val all = texts(); return all.any { t in it }.also { if (!it) say("no \"$t\" in $all") } }
    private fun check(what: String, ok: Boolean) {
        val l = "${if (ok) "ok" else "WRONG"}: TV: $what [" + main { "${vm.current?.name} playing ${vm.player.isPlaying} behind ${vm.behind} ${vm.behindMs} ms, error ${vm.playError}" } + "]"
        say(l); if (!ok) problems += l
    }
    private fun shot(name: String) = runCatching {
        File(File(app.filesDir, "shots").apply { mkdirs() }, "$name.png").outputStream().use { inst.uiAutomation.takeScreenshot().compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it) }
    }.onFailure { say("no picture $name: $it") }
    private fun plays(): Boolean {
        var n = 0; while (!main { vm.player.isPlaying } && n++ < 200) Thread.sleep(100)
        fun frames() = main { vm.player.videoDecoderCounters?.let { it.ensureUpdated(); it.renderedOutputBufferCount } ?: 0 }
        val f = frames(); Thread.sleep(2_000); return frames() - f >= 10
    }

    @Test fun remote() {
        assumeTrue(app.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK))
        main {
            Opt.init(app); Opt.set("onboarded", true); Opt.set(Opt.START_TAB, "LIVE"); Opt.set(LangMode.FREE, false)
            Profiles.chosen = true; Tips.enabled = false; SetupUi.wizard = false; SetupUi.page = false; SetupUi.showAll = true
        }
        var act: Activity? = null
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { if (a is MainActivity) act = a }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        app.startActivity(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        var n = 0; while (act == null && n++ < 300) Thread.sleep(100)
        main { SetupUi.wizard = false; SetupUi.page = false; vm = ViewModelProvider(act as ComponentActivity)[LiveViewModel::class.java] }
        Provider().use { p ->
            Thread.sleep(5_000)
            main {
                val f = LiveViewModel::class.java.getDeclaredField("allChannels\$delegate").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST") (f.get(vm) as androidx.compose.runtime.MutableState<List<Channel>>).value =
                    (1..12).map { Channel("Test $it", p.url + "/raw$it.ts", "Alpha", null, "g$it", uid = "t$it") }
                val now = System.currentTimeMillis(); val h = 3_600_000L; val t0 = now - now % h - h
                val e = LiveViewModel::class.java.getDeclaredField("epg\$delegate").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST") (e.get(vm) as androidx.compose.runtime.MutableState<Map<String, List<Programme>>>).value = (1..12).associate { c -> "g$c" to (0..7).map { i -> Programme("g$c", "Show $c-$i", "What happens in it.", t0 + i * h, t0 + (i + 1) * h) } }
            }
            Thread.sleep(3_000); shot("1_list")
            press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_CENTER)
            check("OK on a channel plays it", plays())
            Thread.sleep(12_000)
            press(KeyEvent.KEYCODE_DPAD_CENTER, 1_800); check("the controls offer to go back", shows("⏪ 30 s")); shot("2_controls")
            press(KeyEvent.KEYCODE_BACK)
            press(KeyEvent.KEYCODE_MEDIA_REWIND, 1_500)
            check("⏪ on the remote goes back", main { vm.behind }); check("and says how far", shows("behind live")); shot("3_back"); Thread.sleep(700); shows("nothing: just listing the texts again")
            check("it plays there", plays())
            press(KeyEvent.KEYCODE_MEDIA_PAUSE, 6_000); check("pause says so", shows("Paused") && !main { vm.player.playWhenReady }); shot("4_paused")
            val was = main { vm.behindMs }
            press(KeyEvent.KEYCODE_MEDIA_PLAY); check("play carries on behind live", plays() && main { vm.behindMs } in was - 1_500..was + 4_000 && texts().none { "Paused" in it })
            press(KeyEvent.KEYCODE_DPAD_CENTER, 1_500); repeat(3) { press(KeyEvent.KEYCODE_DPAD_RIGHT, 400) }; shot("5_go_live")
            press(KeyEvent.KEYCODE_DPAD_CENTER); check("the Go live button goes live", plays() && !main { vm.behind } && main { vm.behindMs } < 10_000)
            check("one connection through all of it", p.connections == 1)
            press(KeyEvent.KEYCODE_BACK); press(KeyEvent.KEYCODE_CHANNEL_UP)
            check("Channel up plays the next channel", plays() && !main { vm.behind }); check("the old connection is closed", p.openNow() == 1); shot("6_next")
            // The guide: the same picture keeps playing in its corner.
            val conns = p.connections; val ch = main { vm.current?.key }
            main { Buttons.request(Buttons.Action.GUIDE) }; Thread.sleep(3_000)
            check("the guide opens on the channel playing", shows(main { vm.nameOf(vm.current!!) } + ", Show"))
            check("the picture plays in the guide", plays()); shot("7_guide")
            press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_DPAD_LEFT); press(KeyEvent.KEYCODE_DPAD_UP)
            check("moving around changes nothing", plays() && main { vm.current?.key } == ch)
            press(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_DPAD_CENTER, 1_500); shot("7b_options")
            check("OK on what's on later offers a reminder", shows("Remind me when it starts")); press(KeyEvent.KEYCODE_DPAD_CENTER, 1_500)
            check("the reminder is set", main { Reminders.list(app).any { it.title.startsWith("Show ") } })
            main { Reminders.list(app).forEach { Reminders.cancel(app, it.id) } }
            press(KeyEvent.KEYCODE_DPAD_CENTER, 1_500); press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_CENTER, 1_500)
            check("a recording is set from the guide", main { ScheduledRecordings.upcoming(app).size } == 1)
            press(KeyEvent.KEYCODE_DPAD_CENTER, 1_500); check("and offered to take back", shows("Cancel the recording")); press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_CENTER, 1_500)
            check("the recording is gone", main { ScheduledRecordings.upcoming(app).isEmpty() })
            press(KeyEvent.KEYCODE_DPAD_LEFT); press(KeyEvent.KEYCODE_DPAD_CENTER, 2_000)
            check("OK on the channel playing: full screen", plays() && main { vm.current?.key } == ch); shot("8_from_guide")
            check("all on the one connection", p.connections == conns && p.openNow() == 1)
        }
        if (problems.isNotEmpty()) fail(problems.joinToString("\n"))
    }
}
