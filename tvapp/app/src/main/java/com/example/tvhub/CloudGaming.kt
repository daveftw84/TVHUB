package com.example.tvhub

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Cloud and PC game streaming: Xbox Game Pass (Xbox Cloud Gaming), GeForce NOW and Moonlight.
 * Each opens its own app when installed (they handle sign-in and play); otherwise the app's store
 * page, or the service's web player.
 */
object CloudGaming {
    data class Service(
        val name: String,
        val blurb: String,
        val packages: List<String>,   // first installed one is opened
        val web: String?,             // browser fallback
        val color: Long,
    )

    val services = listOf(
        Service("Xbox Game Pass", "Xbox Cloud Gaming with Better xCloud: 1080p, higher bitrate, stats and remapping",
            listOf("com.gamepass", "com.microsoft.xcloud", "com.microsoft.xboxone.smartglass"), "https://www.xbox.com/play", 0xFF107C10),
        Service("GeForce NOW", "Your Steam, Epic, Ubisoft and Xbox PC games streamed from NVIDIA (app or built-in player)",
            listOf("com.nvidia.geforcenow"), "https://play.geforcenow.com", 0xFF76B900),
        Service("Steam Link", "Play your Steam library from your PC on the TV, with any controller",
            listOf("com.valvesoftware.steamlink"), null, 0xFF1B2838),
        Service("DroidDeck", "SteamOS on Android: Steam, GOG, Epic and Windows games on your phone or handheld (Snapdragon 8-series)",
            listOf("dev.droiddeck", "com.droiddeck", "com.droiddeck.app"), "https://github.com/Droid-Deck/DroidDeck/releases/latest", 0xFF2A475E),
        Service("Moonlight", "Stream games from your own gaming PC (Sunshine or NVIDIA GameStream), up to 4K 120 FPS",
            listOf("com.limelight", "com.limelight.noir"), null, 0xFF3A4A6B),
    )

    fun installed(ctx: Context, s: Service): String? = s.packages.firstOrNull { pkg ->
        try {
            ctx.packageManager.getPackageInfo(pkg, 0)
            true
        } catch (_: Exception) {
            false
        }
    } ?: if (s.name == "DroidDeck") byLabel(ctx, "droiddeck") else null

    /** An installed app whose name matches (for apps whose package name we don't know). */
    private fun byLabel(ctx: Context, name: String): String? {
        val pm = ctx.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .firstOrNull { it.loadLabel(pm).toString().replace(" ", "").contains(name, true) }?.activityInfo?.packageName
    }

    /** Gaming PCs on this network that Moonlight can stream from (GameStream / Sunshine announce themselves). */
    fun findGamingPcs(ctx: Context, waitMs: Long = 3_000): List<String> {
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as android.net.nsd.NsdManager
        val found = java.util.Collections.synchronizedSet(LinkedHashSet<String>())
        val listener = object : android.net.nsd.NsdManager.DiscoveryListener {
            override fun onServiceFound(info: android.net.nsd.NsdServiceInfo) { found += info.serviceName }
            override fun onServiceLost(info: android.net.nsd.NsdServiceInfo) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
        }
        try {
            nsd.discoverServices("_nvstream._tcp", android.net.nsd.NsdManager.PROTOCOL_DNS_SD, listener)
            Thread.sleep(waitMs)
            nsd.stopServiceDiscovery(listener)
        } catch (_: Exception) {}
        return found.toList()
    }

    /** Opens the service. Returns a message when it couldn't be opened. */
    fun open(ctx: Context, s: Service): String? {
        // Game Pass plays inside TV Hub with Better xCloud (unless you'd rather use the Xbox app);
        // GeForce NOW uses its app when installed, else plays inside TV Hub.
        if (s.name == "Xbox Game Pass" && (Opt.str("xcloud_mode", "tvhub") == "tvhub" || installed(ctx, s) == null)) {
            CloudWebActivity.open(ctx, "https://www.xbox.com/play", xcloud = true); return null
        }
        if (s.name == "GeForce NOW" && installed(ctx, s) == null) {
            CloudWebActivity.open(ctx, "https://play.geforcenow.com", xcloud = false); return null
        }
        if (s.name == "DroidDeck" && installed(ctx, s) == null) {
            // Fire TV often has no web browser.
            if (runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.web)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isFailure)
                return "Open ${s.web} on a phone to download DroidDeck."
            return "Download DroidDeck (the .apk) from its releases page. It needs a recent Snapdragon phone or handheld."
        }
        if (s.name == "Moonlight" && installed(ctx, s) == null) {
            // Moonlight is its own app (it can't be built into TV Hub): download it from its GitHub releases and install it.
            if (!Updater.canInstall(ctx)) { Updater.allowInstalls(ctx); return "Allow \"Install unknown apps\" for TV Hub, then press Moonlight again." }
            Thread {
                val ok = runCatching {
                    val (_, url) = Ports.findApk("moonlight-stream/moonlight-android") ?: error("no apk")
                    val f = java.io.File(ctx.cacheDir, "ports/moonlight.apk")
                    Ports.download(url, f) { }
                    Updater.install(ctx, f)
                }.isSuccess
                if (!ok) android.os.Handler(android.os.Looper.getMainLooper()).post {
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.limelight")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }.start()
            return "Downloading Moonlight… Android will ask to install it."
        }
        if (s.name == "Moonlight-store" && installed(ctx, s) == null) {
            return try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.limelight")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "Moonlight isn't installed: opening its store page."
            } catch (_: ActivityNotFoundException) {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/moonlight-stream/moonlight-android/releases/latest")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                "Download Moonlight (the .apk) from its releases page."
            }
        }
        val pm = ctx.packageManager
        installed(ctx, s)?.let { pkg ->
            val launch = pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(launch)
                return null
            }
        }
        // Not installed: the store page, then the web player.
        val store = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${s.packages.first()}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            ctx.startActivity(store)
            return "${s.name} isn't installed: opening its store page."
        } catch (_: ActivityNotFoundException) {
        }
        s.web?.let {
            try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(it)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return null
            } catch (_: ActivityNotFoundException) {
            }
        }
        return "Install ${s.name} to use it."
    }
}
