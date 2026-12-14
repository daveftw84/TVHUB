package com.example.tvhub

import android.app.ActivityManager
import android.content.Context
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache

/**
 * One image loader for the whole app, tuned for TVs: posters are kept on disk (Plex's picture addresses often
 * say "don't cache", which made every poster download again each time you scrolled back), a bigger memory cache,
 * and on low-memory TV sticks pictures use half the memory (16-bit colour), so scrolling doesn't stall.
 */
object ImageSetup {
    @Volatile private var done = false

    fun install(ctx: Context) {
        if (done) return
        done = true
        val app = ctx.applicationContext
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val lowRam = am?.isLowRamDevice == true || (am?.memoryClass ?: 256) <= 192
        val loader = ImageLoader.Builder(app)
            .memoryCache { MemoryCache.Builder(app).maxSizePercent(if (lowRam) 0.2 else 0.3).build() }
            .diskCache { DiskCache.Builder().directory(app.cacheDir.resolve("images")).maxSizeBytes(300L * 1024 * 1024).build() }
            // Many pictures at once: the default allows only 5 per server, so a row of Plex posters waited in line.
            .okHttpClient {
                Net.client().newBuilder().dispatcher(okhttp3.Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 16 }).build()
            }
            .respectCacheHeaders(false)
            .allowRgb565(lowRam)
            .crossfade(false)
            .build()
        Coil.setImageLoader(loader)
    }
}
