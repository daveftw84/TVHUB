package com.example.tvhub

/**
 * Studio and network brands for the tiles under the billboard on Movies / TV Shows and their Brand Hub pages.
 * Movies use TMDB's production companies (with_companies), TV shows TMDB's networks (with_networks).
 */
object Brands {
    data class Brand(val name: String, val id: Int, val network: Boolean)

    val studios = listOf(
        Brand("Marvel Studios", 420, false), Brand("A24", 41077, false), Brand("Pixar", 3, false), Brand("Warner Bros.", 174, false),
        Brand("Universal", 33, false), Brand("Blumhouse", 3172, false), Brand("Lucasfilm", 1, false), Brand("DreamWorks", 521, false),
        Brand("20th Century", 127928, false), Brand("DC", 9993, false),
        // The rest of the big studios (the same ones the library pages' studio pills list).
        Brand("Walt Disney Pictures", 2, false), Brand("Paramount", 4, false), Brand("Columbia Pictures", 5, false),
        Brand("Sony Pictures Animation", 2251, false), Brand("Lionsgate", 1632, false), Brand("Neon", 90733, false),
        Brand("Legendary", 923, false), Brand("New Line Cinema", 12, false), Brand("Illumination", 6704, false),
        Brand("Studio Ghibli", 10342, false), Brand("Focus Features", 10146, false), Brand("Searchlight Pictures", 127929, false),
        Brand("MGM", 21, false), Brand("Miramax", 14, false), Brand("Summit Entertainment", 491, false), Brand("Toho", 882, false),
    )
    val networks = listOf(
        Brand("HBO", 49, true), Brand("Netflix", 213, true), Brand("Apple TV+", 2552, true), Brand("FX", 88, true),
        Brand("Disney+", 2739, true), Brand("Hulu", 453, true), Brand("AMC", 174, true), Brand("Showtime", 67, true),
        Brand("Paramount+", 4330, true), Brand("Peacock", 3353, true),
    )

    /** The brand's logo from TMDB (PNG preferred, so it can be drawn white), kept on the device for a month. */
    fun logo(b: Brand): String? = runCatching {
        if (!Tmdb.configured) return null
        val o = Tmdb.get("/" + (if (b.network) "network" else "company") + "/${b.id}/images", 30L * 86_400_000L)
        val logos = o.optJSONArray("logos") ?: return null
        val all = (0 until logos.length()).mapNotNull { logos.optJSONObject(it) }
        val pick = all.firstOrNull { it.optString("file_type") == ".png" } ?: all.firstOrNull() ?: return null
        pick.optString("file_path").takeIf { it.isNotEmpty() }?.let { "https://image.tmdb.org/t/p/w300$it" }
    }.getOrNull()

    /** TMDB discover for this brand: "/discover/movie?…with_companies=420" or "/discover/tv?…with_networks=49". */
    fun discover(b: Brand, extra: String): String =
        "/discover/" + (if (b.network) "tv" else "movie") + "?include_adult=false&" +
            (if (b.network) "with_networks=" else "with_companies=") + b.id + "&" + extra
}
