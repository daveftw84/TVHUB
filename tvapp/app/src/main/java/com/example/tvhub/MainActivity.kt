package com.example.tvhub

import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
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
        Party.handle(this, intent?.data)
        Shortcuts.setDefaults(this)
        setContent { App() }
        lifecycleScope.launch { PcHub.loop(this@MainActivity) }
        Friends.start(this)
        AppShare.install(application)
        AppLauncher.watch(this)
        lifecycleScope.launch { Friends.loop() }
        lifecycleScope.launch { Updater.loop(this@MainActivity) }
        DeviceCaps.init(this)
        RingDoor.start(this)   // Ring doorbell through the PC hub
        Alerts.start(this)     // corner pop-ups: score changes for favorite teams
    }

    override fun onStart() { super.onStart(); AppVisible.foreground = true }
    override fun onStop() { super.onStop(); AppVisible.foreground = false }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        Shortcuts.handle(intent)
        Party.handle(this, intent.data)
    }

    override fun onResume() {
        super.onResume()
        CastHub.activity = java.lang.ref.WeakReference(this)
    }

    // Button Mapper: remote buttons mapped to actions.
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        Buttons.onRemoteKey(event) || super.dispatchKeyEvent(event)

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
