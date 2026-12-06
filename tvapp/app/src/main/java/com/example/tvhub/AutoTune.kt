package com.example.tvhub

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.Request

/**
 * Auto-tune playback for this device. The first time TV Hub runs on a device (and whenever the user asks), it looks at
 * the device's memory and measures the internet speed, then sets the best buffer ("cache") size by itself — big enough
 * to ride out dips on a slow line, small on a low-memory stick so it doesn't run out. No AI key needed. It pairs with
 * the player's own failover (a channel that buffers or freezes switches to a backup link on its own).
 */
object AutoTune {
    const val KEY = "autotune"            // on by default
    private const val DONE = "autotune_done"   // "model|buffer|mbps|time" once tuned on this device
    var status by mutableStateOf<String?>(null); private set
    @Volatile private var running = false

    fun on(): Boolean = Opt.bool(KEY, true)
    private fun model() = Build.MANUFACTURER + " " + Build.MODEL
    fun lastResult(): String? = Opt.str(DONE, "").takeIf { it.isNotEmpty() }

    private fun ramGb(ctx: Context): Double {
        val mi = ActivityManager.MemoryInfo(); (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        return mi.totalMem / 1_073_741_824.0
    }

    /** Runs once per device on startup, unless the user turned it off or it has already tuned this device. */
    fun maybeRun(ctx: Context) {
        if (!on()) return
        if (Opt.str(DONE, "").substringBefore("|") == model()) return
        run(ctx)
    }

    /** Measures the connection (off the main thread) and sets the best buffer. Safe to call again (the Re-tune button). */
    fun run(ctx: Context) {
        if (running) return
        running = true
        status = "Tuning playback for this device…"
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val mbps = measure()
                val buffer = buffer(ctx, mbps)
                Opt.set("buffer_size", buffer)
                Opt.set(DONE, listOf(model(), buffer, "%.1f".format(mbps ?: -1.0), System.currentTimeMillis()).joinToString("|"))
                status = describe(buffer, mbps)
            } catch (_: Exception) {
                status = "Couldn't measure the connection. You can set Buffer size yourself below."
            } finally { running = false }
        }
    }

    /** Download speed to Cloudflare in Mbps (about 5 seconds), or null when it can't be measured. */
    private fun measure(): Double? = runCatching {
        val t0 = System.nanoTime(); var n = 0L
        Net.client(10).newCall(Request.Builder().url("https://speed.cloudflare.com/__down?bytes=25000000").header("User-Agent", USER_AGENT).build())
            .execute().use { r ->
                val src = r.body?.byteStream() ?: return@runCatching null
                val buf = ByteArray(64 * 1024)
                while (System.nanoTime() - t0 < 5_000_000_000L) { val k = src.read(buf); if (k < 0) break; n += k }
            }
        val sec = (System.nanoTime() - t0) / 1e9
        if (sec > 0 && n > 0) n * 8 / sec / 1e6 else null
    }.getOrNull()

    /** The best buffer for this device and connection: capped by memory, bigger on a slow line. */
    fun buffer(ctx: Context, mbps: Double?): String {
        val ram = ramGb(ctx)
        val cap = when { ram < 1.6 -> "default"; ram < 2.5 -> "big"; else -> "xl" }   // low-memory sticks can't hold a huge buffer
        val order = listOf("xs", "s", "default", "big", "xl")
        val target = when {
            mbps == null -> "big"       // couldn't measure: lean safe
            mbps < 6 -> "xl"            // slow: buffer as much as memory allows
            mbps < 12 -> "big"
            mbps < 30 -> "default"
            else -> "s"                 // plenty of speed: start faster
        }
        return if (order.indexOf(target) > order.indexOf(cap)) cap else target
    }

    private fun label(b: String) = when (b) { "xs" -> "Extra Small"; "s" -> "Small"; "big" -> "Big"; "xl" -> "Extra Big"; else -> "Default" }

    private fun describe(buffer: String, mbps: Double?): String {
        val speed = mbps?.let { String.format(Ui.tr("Measured %.0f Mbps."), it) } ?: Ui.tr("Couldn't measure your speed.")
        return speed + " " + Ui.tr("Set the buffer to {0} for this device. It takes effect the next time TV Hub starts.").replace("{0}", Ui.tr(label(buffer)))
    }
}
