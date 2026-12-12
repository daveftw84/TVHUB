package com.example.tvhub

import android.content.Context
import org.json.JSONObject

/**
 * The big picture behind "Who's watching?": your team's next game, a new episode of a show you follow, or something
 * new on your Plex. Chosen while TV Hub is in use and kept on this device (not per profile), so the picker can show it
 * at once. Nothing rated for adults only, since kids pick from this screen too.
 */
object PickerArt {
    data class Art(val image: String, val title: String, val line: String)
    private const val PREFS = "tvhub_device"
    private val adult = setOf("R", "NC-17", "X", "TV-MA", "18", "18+", "NC17")

    fun load(ctx: Context): Art? = runCatching {
        val o = JSONObject(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("picker_art", null) ?: return null)
        Art(o.getString("img"), o.optString("title"), o.optString("line"))
    }.getOrNull()

    private fun save(ctx: Context, a: Art) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("picker_art", JSONObject().put("img", a.image).put("title", a.title).put("line", a.line).toString()).apply()
    }

    /** Picks today's picture. Runs off the main thread. */
    suspend fun refresh(ctx: Context, plex: PlexViewModel) {
        if (Profiles.kids) return
        val out = ArrayList<Art>()
        var game = false
        // 1. Your team's next game in the next 3 days (TheSportsDB has event artwork).
        if (SportsDb.on) runCatching {
            val favs = AppPrefs(ctx).sportsFavorites.filter { it.isNotBlank() }
            val soon = System.currentTimeMillis() + 3 * 86_400_000L
            SportsDb.followed(favs).mapNotNull { it.next }.filter { it.start < soon && it.thumb != null }.minByOrNull { it.start }?.let { e ->
                val now = System.currentTimeMillis()
                val whenTxt = if (e.start <= now) Ui.tr("Live now") else java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault()).format(java.util.Date(e.start))
                out += Art(e.thumb!!, e.title, "${e.league} · $whenTxt"); game = true
            }
        }
        // 2. A new episode of a show you follow (Trakt), with its TMDB backdrop.
        plex.hubUpcoming.firstOrNull { it.traktId != null && (it.item?.contentRating ?: "") !in adult }?.let { t ->
            val id = t.traktId!!
            Tmdb.art(true, id.imdb, id.tmdb)?.backdrop?.let { out += Art(it, t.title, Ui.tr("New episode") + " · " + t.subtitle.trim(' ', '·')) }
        }
        // 3. Something new on your Plex.
        plex.recentByLibrary.flatMap { it.second }.firstOrNull { it.art != null && (it.contentRating ?: "") !in adult && plex.libraries.none { l -> l.id == it.sectionId && plex.isSportsLibrary(l) } }?.let { m ->
            plex.backdrop(m)?.let { out += Art(it, m.displayTitle, Ui.tr("New on your Plex")) }
        }
        if (out.isEmpty()) return
        // A game comes first; otherwise a different one each day.
        val pick = if (game) out[0] else out[(java.time.LocalDate.now().toEpochDay() % out.size).toInt()]
        save(ctx, pick)
    }
}
