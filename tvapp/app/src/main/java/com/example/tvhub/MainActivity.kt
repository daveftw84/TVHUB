package com.example.tvhub

import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    // Android's installer answers here when TV Hub's own update didn't install (a successful one restarts TV Hub).
    private val installer = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) {
        Updater.installResult(it.resultCode, it.data)
    }

    /** Opens Android's installer for TV Hub's update, so its answer comes back here (Updater.install). */
    fun openInstaller(i: android.content.Intent) = installer.launch(i)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        ImageSetup.install(this)
        Opt.init(this)
        Profiles.load(this)
        Kids.load(this)
        Ui.load(this)
        MyChannels.load()
        MetaDb.init(this)
        if (intent?.getBooleanExtra("profile_chosen", false) == true) Profiles.chosen = true
        Downloads.load(this)
        MusicPlayer.init(this)
        Buttons.load(this)
        // Receive casts (TV Hub on phones, and DLNA apps) and host game rooms, on the local network.
        if (getSharedPreferences("tvhub", MODE_PRIVATE).getBoolean("cast_receive", true)) CastHub.start(this)
        Vpn.autoStart(this)
        Shortcuts.handle(intent)
        VoiceControl.init(this)   // "Hey Google" / Alexa: pause, play, skip; "play ESPN on TV Hub"
        VoiceControl.target(intent)?.let { Voice.pending = it }
        Party.handle(this, intent?.data)
        Shortcuts.setDefaults(this)
        setContent { App() }
        lifecycleScope.launch { PcHub.loop(this@MainActivity) }
        Friends.start(this)
        AppShare.install(application)
        AppLauncher.watch(this)
        lifecycleScope.launch { Friends.loop() }
        Updater.watch(application)
        lifecycleScope.launch { Updater.loop(this@MainActivity) }
        DeviceCaps.init(this)
        AutoTune.maybeRun(this)   // first run on this device: measure the connection and set the best buffer
        Recorder.resume(this)  // a recording that was cut short because Android closed the app
        RingDoor.start(this)   // Ring doorbell through the PC hub
        Alerts.start(this)     // corner pop-ups: score changes for favorite teams
    }

    override fun onStart() { super.onStart(); AppVisible.foreground = true; RingDoor.screenStarted() }
    override fun onStop() { super.onStop(); AppVisible.foreground = false; RingDoor.screenStopped(this) }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        Shortcuts.handle(intent)
        VoiceControl.target(intent)?.let { Voice.pending = it }
        Party.handle(this, intent.data)
    }

    override fun onResume() {
        super.onResume()
        CastHub.activity = java.lang.ref.WeakReference(this)
        Updater.resumed(this)   // back from allowing "Install unknown apps": carry on with the update
    }

    // Button Mapper: remote buttons mapped to actions.
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        Binge.input()   // "Are you still watching?" only asks when nobody has pressed anything for a while
        // A pop-up with an action ("Close game · Press OK to watch"): OK does it.
        if (Alerts.showing?.action != null && event.action == android.view.KeyEvent.ACTION_UP &&
            (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == android.view.KeyEvent.KEYCODE_ENTER) && Alerts.act()) return true
        if (Alerts.showing?.action != null && event.action == android.view.KeyEvent.ACTION_DOWN &&
            (event.keyCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == android.view.KeyEvent.KEYCODE_ENTER)) return true
        return Buttons.onRemoteKey(event) || super.dispatchKeyEvent(event)
    }
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean { Binge.input(); return super.dispatchTouchEvent(ev) }

    // Pressing Home while Live TV or a Plex video plays shrinks it to picture-in-picture.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Pip.canEnter() && AppPrefs(this).autoPip) Pip.enter(this)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        Pip.active = isInPictureInPictureMode
    }
}
