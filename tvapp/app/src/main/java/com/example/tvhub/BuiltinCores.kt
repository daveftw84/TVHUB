package com.example.tvhub

import android.content.Context
import android.os.Build
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Emulator cores for the built-in player. They're the prebuilt libretro cores published for Lemuroid
 * (github.com/Swordfish90/LemuroidCores), downloaded the first time a console is played.
 */
object BuiltinCores {
    private const val VERSION = "1.17.0"

    fun libName(core: String) = "lib${core}_libretro_android.so"

    fun coresDir(ctx: Context) = File(ctx.filesDir, "cores/$VERSION")
    fun systemDir(ctx: Context) = File(ctx.filesDir, "system").apply { mkdirs() }

    /** Where games for the built-in player are kept (the app's own storage). */
    fun gamesRoot(ctx: Context): File = ctx.getExternalFilesDir("games") ?: File(ctx.filesDir, "games")

    /** Returns the core's file, downloading it first if needed. */
    fun ensureCore(ctx: Context, core: String): String {
        val dir = coresDir(ctx).apply { mkdirs() }
        val f = File(dir, libName(core))
        if (f.exists() && f.length() > 0) return f.absolutePath
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
        val url = "https://github.com/Swordfish90/LemuroidCores/raw/$VERSION/lemuroid_core_$core/src/main/jniLibs/$abi/${libName(core)}"
        // Your PC (TV Hub for Windows) first: it hands out your own custom cores, and keeps every libretro core it has fetched.
        if (PcHub.paired && Opt.bool("cores_from_pc", true)) runCatching {
            val zip = File(dir, libName(core) + ".pc.zip")
            download("${PcHub.base}/buildbot/android/$abi/${libName(core)}.zip", null, zip)
            unzip(zip, dir); zip.delete()
        }
        if (f.exists() && f.length() > 0) return f.absolutePath.also { fetchSystem(ctx, core) }
        try {
            if (core in BUILDBOT) throw IOException("not a Lemuroid core")
            download(url, null, f)
        } catch (e: IOException) {
            // Cores Lemuroid doesn't publish (Dolphin, Play!, Flycast, Yaba Sanshiro...): libretro's own build server.
            val zip = File(dir, libName(core) + ".zip")
            download("https://buildbot.libretro.com/nightly/android/latest/$abi/${libName(core)}.zip", null, zip)
            unzip(zip, dir)
            zip.delete()
            if (!f.exists()) throw IOException("Couldn't get the ${core} core")
        }
        fetchSystem(ctx, core)
        return f.absolutePath
    }

    private fun fetchSystem(ctx: Context, core: String) {
        systemFiles[core]?.let { name ->
            // Some cores need their data files in the system folder (Dolphin's Sys, PPSSPP's assets).
            val marker = File(systemDir(ctx), ".$name.done")
            if (!marker.exists()) runCatching {
                val zip = File(systemDir(ctx), "$name.zip")
                download("https://buildbot.libretro.com/assets/system/$name.zip", null, zip)
                unzip(zip, systemDir(ctx)); zip.delete(); marker.createNewFile()
            }
        }
    }

    /** Cores taken from libretro's build server (not in Lemuroid's set). */
    private val BUILDBOT = setOf("dolphin", "play", "flycast", "yabasanshiro", "dosbox_pure", "vice_x64", "puae", "bluemsx", "mednafen_saturn")
    private val systemFiles = mapOf("dolphin" to "Dolphin", "ppsspp" to "PPSSPP")

    private fun unzip(zip: File, into: File) {
        java.util.zip.ZipInputStream(zip.inputStream().buffered()).use { z ->
            var e = z.nextEntry
            while (e != null) {
                val out = File(into, e.name)
                if (!out.canonicalPath.startsWith(into.canonicalPath)) { e = z.nextEntry; continue }   // no escaping the folder
                if (e.isDirectory) out.mkdirs() else { out.parentFile?.mkdirs(); FileOutputStream(out).use { z.copyTo(it) } }
                e = z.nextEntry
            }
        }
    }

    // --- Best settings for this device: how hard the emulators can push (internal resolution = real upscaling) ---

    /** high: Shield / flagship phones; mid: most TV boxes and phones; low: Fire TV Stick and older. */
    fun tier(ctx: Context): String {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mem = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem / (1024L * 1024 * 1024)
        val cores = Runtime.getRuntime().availableProcessors()
        val model = (Build.MANUFACTURER + " " + Build.MODEL).lowercase()
        return when {
            Opt.str("game_tier", "auto") != "auto" -> Opt.str("game_tier", "auto")
            "shield" in model || (mem >= 6 && cores >= 8) -> "high"
            model.startsWith("amazon aft") && mem < 2 -> "low"
            mem < 2 || cores < 4 -> "low"
            else -> "mid"
        }
    }

    /** Core options for [core] that render above native resolution when the device can (sharper on a 4K TV). */
    fun options(ctx: Context, core: String): Map<String, String> {
        if (!Opt.bool("game_upscale", true)) return emptyMap()
        val t = tier(ctx)
        val hi = t == "high"; val mid = t == "mid"
        return when (core) {
            "mupen64plus_next_gles3" -> mapOf("mupen64plus-43screensize" to if (hi) "1280x960" else if (mid) "960x720" else "640x480",
                "mupen64plus-BilinearMode" to "3point")
            "pcsx_rearmed" -> mapOf("pcsx_rearmed_neon_enhancement_enable" to if (hi) "enabled" else "disabled")
            "ppsspp" -> mapOf("ppsspp_internal_resolution" to if (hi) "1920x1088" else if (mid) "1440x816" else "480x272",
                "ppsspp_texture_scaling_level" to if (hi) "2" else "1")
            "flycast" -> (if (hi) "1920x1440" else if (mid) "1280x960" else "640x480").let { r ->
                mapOf("flycast_internal_resolution" to r, "reicast_internal_resolution" to r) }
            "dolphin" -> mapOf("dolphin_efb_scale" to if (hi) "x2 (1280 x 1056)" else "x1 (640 x 528)")
            "yabasanshiro" -> mapOf("yabasanshiro_resolution_mode" to if (hi) "2x" else "original")
            "melonds" -> mapOf("melonds_touch_mode" to "Touch", "melonds_screen_layout" to "Top/Bottom", "melonds_opengl_resolution" to if (hi) "3x native (768x576)" else if (mid) "2x native (512x384)" else "1x native (256x192)")
            else -> emptyMap()
        }
    }

    /** Copies the console's BIOS/firmware files from RomM into the system folder (and arcade BIOS zips next to the game). */
    fun ensureFirmware(ctx: Context, base: String, token: String, platformId: Int, gameDir: File?): List<File> {
        val files = ArrayList<File>()
        val text = httpGet("${base.trimEnd('/')}/api/firmware?platform_id=$platformId", token)
        val a = JSONArray(text)
        val system = systemDir(ctx)
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            val name = o.optString("file_name")
            if (name.isEmpty() || name.contains('/') || name.contains("..")) continue
            val dest = File(system, name)
            if (!dest.exists()) {
                val url = "${base.trimEnd('/')}/api/firmware/${o.getInt("id")}/content/" +
                    URLEncoder.encode(name, "UTF-8").replace("+", "%20")
                download(url, token, dest)
            }
            files += dest
            // Arcade cores look for BIOS zips (e.g. neogeo.zip) beside the game too.
            if (gameDir != null && name.endsWith(".zip", ignoreCase = true)) {
                val beside = File(gameDir, name)
                if (!beside.exists()) dest.copyTo(beside, overwrite = false)
            }
        }
        return files
    }

    private fun httpGet(url: String, token: String?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
        if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode}")
        return c.inputStream.bufferedReader().use { it.readText() }
    }

    private fun download(url: String, token: String?, dest: File) {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "TVHub/1.8")
        if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
        if (c.responseCode !in 200..299) throw IOException("HTTP ${c.responseCode} for ${dest.name}")
        val tmp = File(dest.parentFile, dest.name + ".part")
        try {
            c.inputStream.use { input -> FileOutputStream(tmp).use { input.copyTo(it, 64 * 1024) } }
            dest.delete()
            if (!tmp.renameTo(dest)) throw IOException("Couldn't save ${dest.name}")
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }
}
