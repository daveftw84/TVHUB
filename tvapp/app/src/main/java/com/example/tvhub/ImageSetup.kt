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
            .components { add(TmdbPosterInterceptor()) }
            .respectCacheHeaders(false)
            .allowRgb565(lowRam)
            .crossfade(false)
            .build()
        Coil.setImageLoader(loader)
    }
}

/**
 * Posters from TMDB's image network instead of the Plex server. A poster address of the form
 * `tvhub-tmdb://movie/603?w=342&fb=<plex address>` is turned into TMDB's picture when the image loads (the title's
 * TMDB number, or its IMDb number looked up once); the Plex picture is used when TMDB has none or can't be reached.
 * TMDB's pictures come from a fast worldwide network; Plex has to resize each poster on your (often far-away) server.
 */
object TmdbPosters {
    const val SCHEME = "tvhub-tmdb://"
    private val resolved = java.util.Collections.synchronizedMap(HashMap<String, String?>())

    /** The address to load for a title's poster: TMDB when there's a key and an ID, otherwise [fallback]. */
    fun url(isShow: Boolean, tmdb: String?, imdb: String?, width: Int, fallback: String?, backdrop: Boolean = false): String? {
        if (!Tmdb.configured) return fallback
        val id = tmdb?.takeIf { it.isNotBlank() && it.all(Char::isDigit) } ?: imdb?.takeIf { it.startsWith("tt") }?.let { "imdb:$it" } ?: return fallback
        val size = if (backdrop) (if (width <= 800) "w780" else "w1280") else if (width <= 400) "w342" else if (width <= 600) "w500" else "w780"
        return SCHEME + (if (isShow) "tv" else "movie") + "/" + id + "?w=" + size + (if (backdrop) "&k=b" else "") +
            (fallback?.let { "&fb=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
    }

    /** For places outside the app's image loader (the TV launcher's rows): the plain Plex address. */
    fun plain(u: String?): String? = if (u != null && u.startsWith(SCHEME)) parse(u).third else u

    private fun parse(u: String): Triple<String, String, String?> {
        val rest = u.removePrefix(SCHEME)
        val path = rest.substringBefore('?')
        val q = rest.substringAfter('?', "").split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
        // The picture kind rides along in the path so posters and backgrounds are cached separately.
        return Triple(path + (if (q["k"] == "b") "#b" else ""), q["w"] ?: "w342", q["fb"]?.let { java.net.URLDecoder.decode(it, "UTF-8") })
    }

    /** TMDB's picture address for [u] (null if it has none) and the Plex fallback. Blocking; cached. */
    fun resolve(u: String): Pair<String?, String?> {
        val (full, size, fb) = parse(u)
        val back = full.endsWith("#b")
        val path = full.removeSuffix("#b")
        val type = path.substringBefore('/')
        val cacheKey = "$full/$size"
        synchronized(resolved) { if (resolved.containsKey(cacheKey)) return resolved[cacheKey] to fb }
        val img = runCatching {
            var id = path.substringAfter('/')
            if (id.startsWith("imdb:")) {
                val o = Tmdb.get("/find/" + id.removePrefix("imdb:") + "?external_source=imdb_id")
                id = o.optJSONArray(if (type == "tv") "tv_results" else "movie_results")?.optJSONObject(0)?.optLong("id")
                    ?.takeIf { it > 0 }?.toString() ?: return@runCatching null
            }
            Tmdb.get("/$type/$id?language=" + Tmdb.lang(), 30L * 86_400_000L).optString(if (back) "backdrop_path" else "poster_path").ifEmpty { null }
                ?.let { "https://image.tmdb.org/t/p/$size$it" }
        }.getOrNull()
        resolved[cacheKey] = img
        return img to fb
    }
}

/** Loads `tvhub-tmdb://` posters from TMDB, falling back to the Plex picture. */
class TmdbPosterInterceptor : coil.intercept.Interceptor {
    override suspend fun intercept(chain: coil.intercept.Interceptor.Chain): coil.request.ImageResult {
        val data = chain.request.data as? String
        if (data == null || !data.startsWith(TmdbPosters.SCHEME)) return chain.proceed(chain.request)
        val (tmdb, fb) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { TmdbPosters.resolve(data) }
        val first = tmdb ?: fb ?: return chain.proceed(chain.request)
        val r = chain.proceed(chain.request.newBuilder().data(first).build())
        if (r is coil.request.ErrorResult && tmdb != null && fb != null) return chain.proceed(chain.request.newBuilder().data(fb).build())
        return r
    }
}
