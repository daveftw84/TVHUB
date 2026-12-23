package com.example.tvhub

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Trailers: a video that won't play is skipped for the next one (trailer_problems.txt), and how YouTube answers today (trailer_youtube.txt, for information). */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class TrailerScreens {
    private val out = File("build/shots").apply { mkdirs() }

    @Test
    fun nextOne() {
        val problems = StringBuilder()
        fun expect(what: String, got: Any?, want: Any?) { if (got != want) problems.append("$what: got $got, wanted $want\n") }
        try {
            val blocked = setOf("private")
            val resolve = { u: String -> if (u in blocked) null else Previews.Trailer(u, key = "k") }
            var searches = 0
            val h = Previews.Hunt("k", ArrayDeque(listOf({ listOf("plex") }, { listOf("private", "official", "plex") },
                { throw java.io.IOException("offline") }, { searches++; listOf("official", "found") })))
            Previews.advance(h, resolve); expect("first", h.now?.url, "plex")
            Previews.advance(h, resolve); expect("skips the private one", h.now?.url, "official"); expect("no search yet", searches, 0)
            Previews.advance(h, resolve); expect("a failed lookup and repeats are passed over", h.now?.url, "found"); expect("trouble noted", h.trouble, true)
            Previews.advance(h, resolve); expect("none left", h.now, null)
        } catch (e: Throwable) { problems.append(e.stackTraceToString().take(3000)) }
        File(out, "trailer_problems.txt").writeText(problems.toString().ifEmpty { "none\n" })
    }

    @Test
    fun youtubeToday() {
        val r = StringBuilder()
        for ((title, year) in listOf("Dune Part Two" to 2024, "Oppenheimer" to 2023, "Inside Out 2" to 2024, "The Batman" to 2022)) try {
            val urls = Previews.youtube(title, year, "movie")
            r.append("$title: ${urls.size} videos\n")
            for (u in urls) {
                val err = runCatching { YouTube.stream(u) }.exceptionOrNull()
                val t = Previews.resolve("k", u)
                val v = t?.yt?.let { i -> (i.videoOnlyStreams + i.videoStreams).firstOrNull { it.height in 1..720 }?.content }
                val code = v?.let { runCatching {
                    (URL(it).openConnection() as HttpURLConnection).run { setRequestProperty("Range", "bytes=0-1000"); connectTimeout = 8000; readTimeout = 8000; responseCode }
                }.getOrElse { e -> e.toString() } }
                r.append("  $u streams=${t?.yt != null} video=$code ${err?.let { it.javaClass.simpleName + ": " + it.message?.take(160) } ?: ""}\n")
            }
        } catch (e: Throwable) { r.append("$title: ${e.javaClass.simpleName} ${e.message?.take(200)}\n") }
        File(out, "trailer_youtube.txt").writeText(r.toString())
    }
}
