package com.example.tvhub

import java.util.Calendar

/**
 * Netflix-style dynamic rows (inspired by Kodi's AutoWidget): rows that change every visit and follow the
 * calendar, so the home screens always have something new without piling up dozens of rows.
 */
object DynamicRows {
    /** A row to build from Trakt: a title, a genre and/or years, Trakt's list (popular, trending...) and extra filters. */
    data class Pick(val title: String, val genre: String?, val years: String? = null, val list: String = "popular", val extra: String? = null)

    /** Counts visits, so cycling rows show a different set each time (like AutoWidget's cycling groups). */
    fun nextVisit(key: String): Int {
        val p = Opt.prefs() ?: return 0
        val n = p.getInt("visit_$key", 0) + 1
        p.edit().putInt("visit_$key", n).apply()
        return n
    }

    /** Words in a title that mark it as a holiday one (for the Holiday rows from your own library). */
    val HOLIDAY_WORDS = listOf("christmas", "xmas", "santa", "holiday", "grinch", "noel", "hanukkah", "elf", "scrooge", "ebenezer",
        "nutcracker", "mistletoe", "snowman", "frosty", "rudolph", "jingle", "yule", "sleigh", "north pole", "silent night", "winter wonderland")

    /** The season's row, from the date (null between seasons). */
    fun seasonal(movies: Boolean, now: Calendar = Calendar.getInstance()): Pick? {
        val m = now.get(Calendar.MONTH) + 1; val d = now.get(Calendar.DAY_OF_MONTH)
        val what = if (movies) "Movies" else "Shows"
        return when {
            m == 12 || (m == 11 && d >= 25) -> Pick("🎄 Holiday $what", "holiday")
            m == 1 && d <= 7 -> Pick("🎆 New Year, New Favourites", null, list = "trending")
            m == 2 && d <= 15 -> Pick("❤️ Valentine's Date Night", "romance")
            m == 3 && d in 10..17 -> Pick("🍀 Lucky Picks", "comedy")
            m == 4 && d <= 20 -> Pick("🌷 Spring Family Picks", "family")
            m in 6..8 -> Pick(if (movies) "☀️ Summer Blockbusters" else "☀️ Summer Binge", if (movies) "action" else "adventure", list = if (movies) "popular" else "trending")
            m == 9 -> Pick("🎒 Back-to-School Laughs", "comedy")
            m == 10 -> Pick("🎃 Halloween Scares", "horror")
            m == 11 -> Pick("🦃 Thanksgiving Family Night", "family")
            else -> null
        }
    }

    private val movieGenres = listOf("action" to "Action", "comedy" to "Comedies", "horror" to "Horror", "animation" to "Animated Movies",
        "science-fiction" to "Sci-Fi", "thriller" to "Thrillers", "family" to "Family Movies", "romance" to "Romances", "crime" to "Crime Movies",
        "adventure" to "Adventures", "fantasy" to "Fantasy", "mystery" to "Mysteries", "documentary" to "Documentaries", "war" to "War Movies",
        "western" to "Westerns", "superhero" to "Superhero Movies", "music" to "Music Movies", "sporting-event" to "Sports Movies", "drama" to "Dramas")
    private val showGenres = listOf("drama" to "Dramas", "comedy" to "Comedy Series", "crime" to "Crime Shows", "animation" to "Animated Series",
        "reality" to "Reality TV", "science-fiction" to "Sci-Fi Series", "documentary" to "Docuseries", "anime" to "Anime", "mystery" to "Mystery Shows",
        "fantasy" to "Fantasy Series", "action" to "Action Series", "thriller" to "Thriller Series", "family" to "Family Shows", "horror" to "Horror Series")
    private val decades = listOf("1970-1979" to "70s", "1980-1989" to "80s", "1990-1999" to "90s", "2000-2009" to "2000s", "2010-2019" to "2010s")

    /** Every micro-genre this library could show ("90s Comedies", "Critically Acclaimed Thrillers", "Trending Horror"...). */
    fun pool(movies: Boolean): List<Pick> {
        val out = ArrayList<Pick>()
        for ((g, label) in if (movies) movieGenres else showGenres) {
            out += Pick(label, g)
            out += Pick("Critically Acclaimed $label", g, extra = "ratings=75-100")
            out += Pick("Trending $label", g, list = "trending")
            out += Pick("Hidden-Gem $label", g, list = "popular", extra = "ratings=70-100&votes=100-5000")
            for ((y, d) in decades) out += Pick("$d $label", g, y)
        }
        for ((y, d) in decades) out += Pick("Best of the $d", null, y, extra = "ratings=75-100")
        out += Pick("Award-Worthy Picks", null, extra = "ratings=80-100")
        out += Pick("Short & Sweet (under 90 min)", null, extra = "runtimes=60-90").takeIf { movies } ?: Pick("Quick Episodes", null, extra = "runtimes=10-30")
        return out
    }

    /** [n] different picks for this visit: they rotate every time, so the rows stay fresh. */
    fun forVisit(movies: Boolean, visit: Int, n: Int): List<Pick> {
        val all = pool(movies)
        val rnd = java.util.Random(visit.toLong() * 7919 + if (movies) 1 else 2)
        return all.shuffled(rnd).distinctBy { it.genre ?: it.title }.take(n)
    }
}
