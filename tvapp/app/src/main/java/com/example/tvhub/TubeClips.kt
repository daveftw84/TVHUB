package com.example.tvhub

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Reviews and behind-the-scenes clips for a movie or show, shown on its title page.
 * Uses the YouTube Data API v3 (search) with your key from Settings, else the built-in one (Actions secret
 * YOUTUBE_API_KEY). Without either, the app's own keyless YouTube search is used. Answers are saved on the device for
 * a day: each API search costs 100 of the key's 10,000 daily units, so a shared key lasts about 50 title pages a day.
 */
object TubeClips {
    const val KEY = "youtube_api_key"
    val key: String get() = Opt.str(KEY, "").trim().ifEmpty { BuiltInKeys.youtube }
    val configured: Boolean get() = key.isNotEmpty()

    data class Clip(val video: TubeVideo, val kind: String)

    /** Opens a clip in the YouTube player (App watches this). */
    var open by mutableStateOf<TubeVideo?>(null)

    /** Blocking. Reviews first, then behind the scenes and interviews; only videos whose title names the title. */
    fun forTitle(title: String, year: Int, show: Boolean): List<Clip> {
        if (title.isBlank()) return emptyList()
        val words = title.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 2 && it != "the" }.take(3)
        fun fits(v: TubeVideo) = !v.isShort && !v.isLive && words.all { v.title.lowercase().contains(it) } &&
            !v.title.contains("trailer", true) && (v.durationSec == 0L || v.durationSec in 60..3600)
        val kind = if (show) "series" else "movie"
        val y = if (year > 0) " $year" else ""
        val reviews = search("$title$y $kind review", 10).filter(::fits).take(8).map { Clip(it, Ui.tr("Review")) }
        val bts = search("$title$y behind the scenes making of interview", 10).filter(::fits).take(8).map { Clip(it, Ui.tr("Behind the scenes")) }
        return (reviews + bts).distinctBy { YouTube.videoId(it.video.url) ?: it.video.url }.take(14)
    }

    /** YouTube search: the Data API with a key (optionally only medium-length videos, 4-20 min), else keyless. */
    fun search(q: String, max: Int, duration: String? = null): List<TubeVideo> =
        if (configured) runCatching { api(q, max, duration) }.getOrNull()?.takeIf { it.isNotEmpty() } ?: keyless(q)
        else keyless(q)

    private fun keyless(q: String): List<TubeVideo> = runCatching { YouTube.search(q).first }.getOrDefault(emptyList())

    private fun api(q: String, max: Int, duration: String? = null): List<TubeVideo> {
        val url = "https://www.googleapis.com/youtube/v3/search?part=snippet&type=video&videoEmbeddable=true&safeSearch=moderate" +
            "&maxResults=$max" + (duration?.let { "&videoDuration=$it" } ?: "") + "&relevanceLanguage=" + (LangMode.storyLang ?: "en") + "&q=" + URLEncoder.encode(q, "UTF-8") + "&key=" + key
        val items = JSONObject(Net.cachedText(url, 86_400_000L, "YouTube")).optJSONArray("items") ?: return emptyList()
        return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.mapNotNull { o ->
            val id = o.optJSONObject("id")?.optString("videoId").orEmpty().ifEmpty { return@mapNotNull null }
            val s = o.optJSONObject("snippet") ?: return@mapNotNull null
            val th = s.optJSONObject("thumbnails")
            val thumb = listOf("high", "medium", "default").firstNotNullOfOrNull { th?.optJSONObject(it)?.optString("url")?.takeIf(String::isNotEmpty) }
            val published = runCatching { java.time.Instant.parse(s.optString("publishedAt")).toEpochMilli() }.getOrDefault(0L)
            TubeVideo("https://www.youtube.com/watch?v=$id", (if (android.os.Build.VERSION.SDK_INT >= 24) android.text.Html.fromHtml(s.optString("title"), 0) else @Suppress("DEPRECATION") android.text.Html.fromHtml(s.optString("title"))).toString(),
                s.optString("channelTitle"), s.optString("channelId").takeIf { it.isNotEmpty() }?.let { "https://www.youtube.com/channel/$it" },
                thumb, 0L, -1L, null, false, s.optString("liveBroadcastContent") == "live", published)
        }
    }
}
