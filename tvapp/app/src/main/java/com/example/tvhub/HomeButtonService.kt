package com.example.tvhub

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * Home button for launcher mode where the system won't let another app be the home screen (Fire TV, Google TV):
 * when the device's own home screen opens, TV Hub opens instead. Turned on in the device's Accessibility
 * settings; it only looks at which app's window opened.
 */
class HomeButtonService : AccessibilityService() {
    private val launchers = setOf(
        "com.amazon.tv.launcher",                 // Fire TV
        "com.google.android.tvlauncher",          // Android TV
        "com.google.android.apps.tv.launcherx",   // Google TV
        "com.android.tv.launcher",
    )
    private var last = 0L

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        if (e?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        if (pkg !in launchers) return
        if (!getSharedPreferences("tvhub", MODE_PRIVATE).getBoolean("home_override", true)) return
        val now = System.currentTimeMillis()
        if (now - last < 1500) return   // don't fight the user if they open it again right away
        last = now
        // Like a real home screen: Home lands on TV Hub's Home (your rows, Live TV, Continue Watching and apps).
        startActivity(Intent(this, MainActivity::class.java).putExtra(Shortcuts.EXTRA, "tab:HOME")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    override fun onInterrupt() {}
}
