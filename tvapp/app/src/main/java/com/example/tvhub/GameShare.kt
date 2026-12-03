package com.example.tvhub

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.PixelCopy
import android.view.SurfaceView
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * Split screen on phones: the game's picture is shared with players' phones (on the controller page),
 * each cropped to that player's part of the screen. Split mode: whole screen, top/bottom, left/right or
 * four quarters; player 1 gets the first part, player 2 the next, and so on.
 */
object GameShare {
    /** full, h2 (top/bottom), v2 (left/right), q4 (quarters). */
    /** The game player listens, to show only the top screen on the TV in "ds" mode. */
    var onSplit: ((String) -> Unit)? = null
    @Volatile var split = "full"
        set(v) { field = v; if (v == "auto") { detected = ""; lastDetect = 0L }; onSplit?.invoke(v) }
    /** In "auto": what the picture looks like it is (a split-screen game's dividing line), sent to guests when it changes. */
    @Volatile var detected = "full"; private set
    private var lastDetect = 0L
    @Volatile private var frame: Bitmap? = null
    @Volatile var viewers = 0
        private set
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var running = false

    val modes = listOf("full" to "Whole screen for everyone", "auto" to "✨ Auto: find each player's part", "h2" to "Top / bottom (2 players)",
        "v2" to "Left / right (2 players)", "q4" to "Four quarters (4 players)", "ds" to "📱 Second screen: phone = DS bottom screen (touch)")

    /**
     * Split-screen games draw a thin line (or a gap) across the middle. Finds it: a middle row and/or column that's
     * nearly one colour while the picture around it isn't. Returns h2, v2, q4 or full.
     */
    fun detectSplit(b: Bitmap): String {
        val w = b.width; val h = b.height
        if (w < 32 || h < 32) return "full"
        fun lum(x: Int, y: Int) = b.getPixel(x, y).let { ((it shr 16 and 255) * 3 + (it shr 8 and 255) * 6 + (it and 255)) / 10 }
        fun rowFlat(y: Int): Boolean { val v = (0 until w step 4).map { lum(it, y) }; val m = v.average(); return v.all { kotlin.math.abs(it - m) < 18 } }
        fun colFlat(x: Int): Boolean { val v = (0 until h step 4).map { lum(x, it) }; val m = v.average(); return v.all { kotlin.math.abs(it - m) < 18 } }
        fun busyRow(y: Int): Boolean { val v = (0 until w step 4).map { lum(it, y) }; val m = v.average(); return v.count { kotlin.math.abs(it - m) > 30 } > v.size / 6 }
        fun busyCol(x: Int): Boolean { val v = (0 until h step 4).map { lum(x, it) }; val m = v.average(); return v.count { kotlin.math.abs(it - m) > 30 } > v.size / 6 }
        val hy = (h / 2 - 3..h / 2 + 3).any { rowFlat(it) } && busyRow(h / 4) && busyRow(h * 3 / 4)
        val vx = (w / 2 - 3..w / 2 + 3).any { colFlat(it) } && busyCol(w / 4) && busyCol(w * 3 / 4)
        return when { hy && vx -> "q4"; hy -> "h2"; vx -> "v2"; else -> "full" }
    }
    /** Called with each new picture while "auto" is picked: re-checks every 3 seconds, tells guests when it changes. */
    private fun autoSplit(b: Bitmap) {
        if (split != "auto" || System.currentTimeMillis() - lastDetect < 3000) return
        lastDetect = System.currentTimeMillis()
        val d = runCatching { detectSplit(b) }.getOrDefault("full")
        if (d != detected) { detected = d; OnlineRooms.setSplit(d) }
    }

    /** Starts copying the game's picture ~12 times a second while anyone is watching. */
    fun start(view: SurfaceView) {
        if (running || Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
        running = true
        val t = HandlerThread("gameshare").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        val tick = object : Runnable {
            override fun run() {
                if (!running) return
                if ((viewers > 0 || online) && view.width > 0 && view.holder.surface.isValid) {
                    val w = 640
                    val hgt = (w * view.height / view.width.toFloat()).toInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(w, hgt, Bitmap.Config.ARGB_8888)
                    try {
                        PixelCopy.request(view, bmp, { r -> if (r == PixelCopy.SUCCESS) { frame = bmp; autoSplit(bmp) } }, h)
                    } catch (_: Exception) {}
                }
                h.postDelayed(this, if (online) 50L else 80L)   // ~20 pictures a second for online guests
            }
        }
        h.post(tick)
    }

    /** A picture from somewhere else (the whole screen, from [ShareService]). */
    fun offer(b: Bitmap) { frame = b }

    /** True while an online room is open (it needs the picture even with no one on the local Wi-Fi watching). */
    @Volatile var online = false

    /** The newest whole picture as JPEG, or null if there's no new one since [after]. */
    private var lastSent: Bitmap? = null
    fun nextJpeg(quality: Int = 60): ByteArray? {
        val f = frame ?: return null
        if (f === lastSent) return null
        lastSent = f
        return ByteArrayOutputStream().also { f.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }

    fun stop() {
        running = false
        thread?.quitSafely()
        thread = null
        frame = null
    }

    /** The part of the screen for [player] (0-based) in the current split mode. */
    private fun crop(b: Bitmap, player: Int): Rect {
        val w = b.width; val h = b.height
        return when (split) {
            "h2" -> if (player % 2 == 0) Rect(0, 0, w, h / 2) else Rect(0, h / 2, w, h)
            "v2" -> if (player % 2 == 0) Rect(0, 0, w / 2, h) else Rect(w / 2, 0, w, h)
            "q4" -> when (player % 4) { 0 -> Rect(0, 0, w / 2, h / 2); 1 -> Rect(w / 2, 0, w, h / 2); 2 -> Rect(0, h / 2, w / 2, h); else -> Rect(w / 2, h / 2, w, h) }
            else -> Rect(0, 0, w, h)
        }
    }

    /** Streams [player]'s part as MJPEG until the phone disconnects. */
    fun stream(out: OutputStream, player: Int) {
        synchronized(this) { viewers++ }
        try {
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\nCache-Control: no-cache\r\n" +
                "Access-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n").toByteArray())
            var last: Bitmap? = null
            val buf = ByteArrayOutputStream()
            while (true) {
                val f = frame
                if (f == null || f === last) { Thread.sleep(30); continue }
                last = f
                val r = crop(f, player)
                val part = Bitmap.createBitmap(f, r.left, r.top, r.width().coerceAtLeast(1), r.height().coerceAtLeast(1))
                buf.reset()
                part.compress(Bitmap.CompressFormat.JPEG, 70, buf)
                out.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${buf.size()}\r\n\r\n".toByteArray())
                buf.writeTo(out)
                out.write("\r\n".toByteArray())
                out.flush()
            }
        } catch (_: Exception) {
        } finally {
            synchronized(this) { viewers-- }
        }
    }
}
