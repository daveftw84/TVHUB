package com.example.tvhub

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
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
        // Google TV has no "Home app" choice: the same Home-button helper makes TV Hub open in its place.
        if (isGoogleTv(ctx)) {
            openAccessibility(ctx)
            return "Google TV: turn on \"TV Hub Home button\" here (Accessibility), then the Home button opens TV Hub."
        }
        return try {
            ctx.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "Pick TV Hub as the Home app."
        } catch (_: Exception) {
            try { ctx.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            "Press Home and choose TV Hub, then \"Always\". (Fire TV doesn't allow other home screens without extra tools.)"
        }
    }

    /** The Home-button helper (needed on Fire TV and Google TV, where other home screens are blocked) is turned on. */
    fun homeButtonOn(ctx: Context): Boolean =
        (Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "")
            .contains(ctx.packageName + "/", ignoreCase = true) && (Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: "").contains("HomeButtonService")

    fun isFireTv(): Boolean = android.os.Build.MANUFACTURER.equals("Amazon", true)

    /** Google TV's own home screen is installed (it doesn't let another app be the home screen). */
    fun isGoogleTv(ctx: Context): Boolean =
        runCatching { ctx.packageManager.getPackageInfo("com.google.android.apps.tv.launcherx", 0); true }.getOrDefault(false)

    fun openAccessibility(ctx: Context) {
        try { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    // ------------------------------------------------------------------ every app on the device
    // Games are what the app itself says it is (Android's "game" category, set by Play Store games), well-known game
    // and emulator apps, plus anything you mark yourself. You can hide apps and pin favorites; none of this needs
    // TV Hub to be the home screen.
    const val HIDDEN = "apps_hidden"
    const val FAVS = "apps_favs"
    const val GAMES_ADD = "apps_games_add"
    const val GAMES_REMOVE = "apps_games_remove"
    const val SHOW_ROW = "apps_row"

    private val KNOWN_GAMES = listOf("com.retroarch", "org.ppsspp", "org.dolphinemu", "com.github.stenzek.duckstation", "xyz.aethersx2", "org.citra",
        "skyline.emu", "dev.eden", "org.yuzu", "com.antutu", "com.limelight", "com.valvesoftware.steamlink", "com.nvidia.geforcenow", "com.microsoft.xcloud",
        "com.gamepass", "com.playstation.remoteplay", "com.netflix.NGP", "com.amazon.luna", "com.explusalpha", "com.seleuco.mame4droid", "me.magnum.melonds",
        "com.dsemu.drastic", "it.dbtecno.pizzaboy", "org.mupen64plusae", "com.fastemulator", "com.epicgames", "com.mojang.minecraftpe", "com.lemuroid", "com.swordfish.lemuroid",
        "com.gameloft", "com.ea.", "com.supercell", "com.rockstargames", "com.square_enix", "com.sega.", "com.namcobandai", "com.mojang", "com.roblox")
    private val GAME_WORDS = Regex("\\b(emulator|emu|retro|arcade|game|games|gaming)\\b", RegexOption.IGNORE_CASE)

    data class Entry(val label: String, val pkg: String, val tvApp: Boolean, val game: Boolean, val system: Boolean, val installed: Long)
    @Volatile private var cache: List<Entry>? = null
    @Volatile private var cacheAt = 0L
    private val icons = java.util.concurrent.ConcurrentHashMap<String, ImageBitmap>()
    var changed by androidx.compose.runtime.mutableStateOf(0)
        private set

    /** Keeps the list fresh when apps are installed, updated or removed. */
    fun watch(ctx: Context) {
        val f = android.content.IntentFilter().apply { addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED); addAction(Intent.ACTION_PACKAGE_REPLACED); addDataScheme("package") }
        val r = object : android.content.BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { cache = null; i.data?.schemeSpecificPart?.let { icons.remove(it) }; changed++ } }
        runCatching { if (android.os.Build.VERSION.SDK_INT >= 33) ctx.applicationContext.registerReceiver(r, f, Context.RECEIVER_EXPORTED) else ctx.applicationContext.registerReceiver(r, f) }
    }

    /** Every app you can open on this device, without TV Hub itself (blocking; call off the main thread). */
    fun all(ctx: Context): List<Entry> {
        cache?.let { if (System.currentTimeMillis() - cacheAt < 60_000) return it }
        val pm = ctx.packageManager
        fun query(cat: String) = runCatching { pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(cat), 0) }.getOrDefault(emptyList())
        val tvPkgs = query(Intent.CATEGORY_LEANBACK_LAUNCHER).map { it.activityInfo.packageName }.toSet()
        val add = Opt.set(GAMES_ADD); val remove = Opt.set(GAMES_REMOVE)
        val seen = HashSet<String>()
        val out = (query(Intent.CATEGORY_LEANBACK_LAUNCHER) + query(Intent.CATEGORY_LAUNCHER)).mapNotNull { ri ->
            val pkg = ri.activityInfo.packageName
            if (pkg == ctx.packageName || !seen.add(pkg)) return@mapNotNull null
            val ai = ri.activityInfo.applicationInfo
            val label = ri.loadLabel(pm).toString()
            @Suppress("DEPRECATION")
            val flagged = (android.os.Build.VERSION.SDK_INT >= 26 && ai.category == android.content.pm.ApplicationInfo.CATEGORY_GAME) ||
                (ai.flags and android.content.pm.ApplicationInfo.FLAG_IS_GAME) != 0
            val known = KNOWN_GAMES.any { pkg == it || (it.endsWith(".") && pkg.startsWith(it)) || pkg.startsWith("$it.") } || GAME_WORDS.containsMatchIn(label)
            val game = pkg in add || (pkg !in remove && (flagged || known))
            val installed = runCatching { pm.getPackageInfo(pkg, 0).firstInstallTime }.getOrDefault(0L)
            Entry(label, pkg, pkg in tvPkgs, game, (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0, installed)
        }.sortedBy { it.label.lowercase() }
        cache = out; cacheAt = System.currentTimeMillis()
        return out
    }

    /** The app's TV banner, else its icon (cached). */
    fun icon(ctx: Context, pkg: String): ImageBitmap? = icons[pkg] ?: runCatching {
        val pm = ctx.packageManager
        val ai = pm.getApplicationInfo(pkg, 0)
        val d = pm.getApplicationBanner(ai) ?: pm.getApplicationIcon(ai)
        val bmp = if (d.intrinsicWidth > d.intrinsicHeight * 1.3f) d.toBitmap(320, 180) else d.toBitmap(160, 160)
        bmp.asImageBitmap().also { icons[pkg] = it }
    }.getOrNull()

    fun hidden(pkg: String) = pkg in Opt.set(HIDDEN)
    fun fav(pkg: String) = pkg in Opt.set(FAVS)
    // Each change bumps [changed]: the app lists reload on that, not on every option anywhere in the app.
    fun toggleHidden(pkg: String) { Opt.set(HIDDEN, Opt.set(HIDDEN).let { if (pkg in it) it - pkg else it + pkg }); cache = null; changed++ }
    fun toggleFav(pkg: String) { Opt.set(FAVS, Opt.set(FAVS).let { if (pkg in it) it - pkg else it + pkg }); cache = null; changed++ }
    fun setGame(pkg: String, game: Boolean) {
        Opt.set(GAMES_ADD, Opt.set(GAMES_ADD).let { if (game) it + pkg else it - pkg })
        Opt.set(GAMES_REMOVE, Opt.set(GAMES_REMOVE).let { if (game) it - pkg else it + pkg })
        cache = null; changed++
    }
    fun games(ctx: Context) = all(ctx).filter { it.game && !hidden(it.pkg) }

    fun info(ctx: Context, pkg: String) = runCatching {
        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    fun uninstall(ctx: Context, pkg: String) = runCatching {
        ctx.startActivity(Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Apps on this device (TV apps first), without TV Hub itself; used by the Home "Apps" row. */
    fun apps(ctx: Context): List<App> = all(ctx).filter { !hidden(it.pkg) }
        .sortedWith(compareByDescending<Entry> { fav(it.pkg) }.thenByDescending { it.tvApp }.thenBy { it.label.lowercase() })
        .map { App(it.label, it.pkg, icon(ctx, it.pkg)) }

    fun open(ctx: Context, pkg: String) {
        val pm = ctx.packageManager
        (pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg))?.let {
            ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
