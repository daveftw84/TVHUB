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
    @Volatile var split = "full"
    @Volatile private var frame: Bitmap? = null
    @Volatile var viewers = 0
        private set
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    @Volatile private var running = false

    val modes = listOf("full" to "Whole screen for everyone", "h2" to "Top / bottom (2 players)",
        "v2" to "Left / right (2 players)", "q4" to "Four quarters (4 players)")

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
                        PixelCopy.request(view, bmp, { r -> if (r == PixelCopy.SUCCESS) frame = bmp }, h)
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
