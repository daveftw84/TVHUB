package com.example.tvhub

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap

/**
 * Launcher mode: TV Hub as the device's home screen (the Home button comes back here, which also keeps
 * kids in Kid Mode), with your other apps in an Apps row.
 */
object AppLauncher {
    data class App(val label: String, val pkg: String, val icon: ImageBitmap?)

    private fun alias(ctx: Context) = ComponentName(ctx, "com.example.tvhub.HomeLauncher")

    fun enabled(ctx: Context): Boolean =
        ctx.packageManager.getComponentEnabledSetting(alias(ctx)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /** Turns launcher mode on or off; when on, opens the system's "Home app" choice. */
    fun set(ctx: Context, on: Boolean): String {
        ctx.packageManager.setComponentEnabledSetting(alias(ctx),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        if (!on) return "Launcher mode is off. Press Home and pick your usual home screen."
        if (isFireTv()) {
            openAccessibility(ctx)
            return "Fire TV: turn on \"TV Hub Home button\" here (Accessibility), then the Home button opens TV Hub."
        }
        return try {
            ctx.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "Pick TV Hub as the Home app."
        } catch (_: Exception) {
            try { ctx.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            "Press Home and choose TV Hub, then \"Always\". (Fire TV doesn't allow other home screens without extra tools.)"
        }
    }

    /** The Home-button helper (needed on Fire TV, where other home screens are blocked) is turned on. */
    fun homeButtonOn(ctx: Context): Boolean =
        (Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .contains(ctx.packageName + "/", ignoreCase = true) && (Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "").contains("HomeButtonService")

    fun isFireTv(): Boolean = android.os.Build.MANUFACTURER.equals("Amazon", true)

    fun openAccessibility(ctx: Context) {
        try { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    /** Apps on this device (TV apps first), without TV Hub itself. */
    fun apps(ctx: Context): List<App> {
        val pm = ctx.packageManager
        fun query(cat: String) = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), 0)
        val seen = HashSet<String>()
        return (query(Intent.CATEGORY_LEANBACK_LAUNCHER) + query(Intent.CATEGORY_LAUNCHER)).mapNotNull { ri ->
            val pkg = ri.activityInfo.packageName
            if (pkg == ctx.packageName || !seen.add(pkg)) return@mapNotNull null
            val icon = try { (ri.activityInfo.loadBanner(pm) ?: ri.loadIcon(pm)).toBitmap(320, 180).asImageBitmap() } catch (_: Exception) { null }
            App(ri.loadLabel(pm).toString(), pkg, icon)
        }.sortedBy { it.label.lowercase() }
    }

    fun open(ctx: Context, pkg: String) {
        val pm = ctx.packageManager
        (pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg))?.let {
            ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
