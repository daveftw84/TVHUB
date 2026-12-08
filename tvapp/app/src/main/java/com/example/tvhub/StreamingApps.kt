package com.example.tvhub

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Netflix, Hulu, Prime Video, Crunchyroll and more: open the app, or search it for a title
 * (their own apps play it; sign-in and subscriptions stay in those apps).
 */
object StreamingApps {
    /** [mode]: the language mode the app is for ("es", "in", "asia"), empty for everyone. [store] empty = search the store by name. */
    data class App(val name: String, val color: Long, val packages: List<String>, val search: String, val store: String, val mode: String = "")

    val all = listOf(
        App("Netflix", 0xFFE50914, listOf("com.netflix.ninja", "com.netflix.mediaclient"), "https://www.netflix.com/search?q=%s", "com.netflix.mediaclient"),
        App("Hulu", 0xFF1CE783, listOf("com.hulu.livingroomplus", "com.hulu.plus"), "https://www.hulu.com/search?q=%s", "com.hulu.plus"),
        App("Prime Video", 0xFF00A8E1, listOf("com.amazon.amazonvideo.livingroom", "com.amazon.avod", "com.amazon.avod.thirdpartyclient"),
            "https://www.amazon.com/gp/video/search?phrase=%s", "com.amazon.avod.thirdpartyclient"),
        App("Crunchyroll", 0xFFF47521, listOf("com.crunchyroll.crunchyroid"), "https://www.crunchyroll.com/search?q=%s", "com.crunchyroll.crunchyroid"),
        App("Disney+", 0xFF113CCF, listOf("com.disney.disneyplus"), "https://www.disneyplus.com/search?q=%s", "com.disney.disneyplus"),
        App("Max", 0xFF002BE7, listOf("com.wbd.stream", "com.hbo.hbonow"), "https://play.max.com/search?q=%s", "com.wbd.stream"),
        App("Paramount+", 0xFF0064FF, listOf("com.cbs.ott", "com.cbs.app"), "https://www.paramountplus.com/search/?q=%s", "com.cbs.app"),
        App("Peacock", 0xFF000000, listOf("com.peacocktv.peacockandroid", "com.peacock.peacocktv"), "https://www.peacocktv.com/search?q=%s", "com.peacocktv.peacockandroid"),
        App("YouTube TV", 0xFFFF0000, listOf("com.google.android.youtube.tvunplugged", "com.google.android.apps.youtube.unplugged"),
            "https://tv.youtube.com/search/%s", "com.google.android.apps.youtube.unplugged"),
        App("Sling TV", 0xFF0F8CFF, listOf("com.sling"), "https://watch.sling.com/search?q=%s", "com.sling"),
        App("Fubo", 0xFFFA4616, listOf("com.fubo.firetv.screen", "com.fubotv.android", "com.fubo.mobile"), "https://www.fubo.tv/search?q=%s", ""),
        App("Pluto TV", 0xFFFFF200, listOf("tv.pluto.android"), "https://pluto.tv/search/details?query=%s", "tv.pluto.android"),
        App("Tubi", 0xFFFA382F, listOf("com.tubitv", "com.tubitv.ott"), "https://tubitv.com/search/%s", "com.tubitv"),
        App("Twitch", 0xFF9146FF, listOf("tv.twitch.android.viewer", "tv.twitch.android.app"), "https://www.twitch.tv/search?term=%s", "tv.twitch.android.app"),
        App("ViX", 0xFFFF5A00, listOf("com.univision.prendetv"), "https://vix.com/es/buscar?q=%s", "com.univision.prendetv", "es"),
        App("YuppTV", 0xFFFFB400, listOf("com.yupptv.androidtv", "com.tru", "com.yupptv.firetv"), "https://www.yupptv.com/search?q=%s", "", "in"),
        App("JioHotstar", 0xFF0F1014, listOf("in.startv.hotstar.dplus.tv", "in.startv.hotstar"), "https://www.hotstar.com/in/explore?search_query=%s", "in.startv.hotstar", "in"),
        App("ZEE5", 0xFF8230C6, listOf("com.graymatrix.did"), "https://www.zee5.com/search?q=%s", "com.graymatrix.did", "in"),
        App("Sony LIV", 0xFF1A1A1A, listOf("com.sonyliv"), "https://www.sonyliv.com/search?searchTerm=%s", "com.sonyliv", "in"),
        App("Viki", 0xFF1D9BF0, listOf("com.viki.android"), "https://www.viki.com/search?q=%s", "com.viki.android", "asia"),
        App("iQIYI", 0xFF00CC36, listOf("com.iqiyi.i18n.tv", "com.iqiyi.i18n"), "https://www.iq.com/search?query=%s", "com.iqiyi.i18n", "asia"),
        App("WeTV", 0xFFFF6A00, listOf("com.tencent.qqlivei18n"), "https://wetv.vip/search?q=%s", "com.tencent.qqlivei18n", "asia"),
    )

    /** The apps for the current language mode first, then the rest (apps for other modes left out). */
    val forMode: List<App> get() {
        val m = LangMode.mode?.id?.let { if (it in setOf("ko", "zh", "th", "ja")) "asia" else it }
        return all.filter { it.mode.isEmpty() || it.mode == m }.sortedBy { if (m != null && it.mode == m) 0 else 1 }
    }

    /** Our app for one of TMDB's service names ("Netflix Standard with Ads" → Netflix, "Disney Plus" → Disney+). */
    fun forProvider(name: String): App? {
        val n = name.lowercase().replace("+", " plus").replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
        return all.firstOrNull { a ->
            val k = a.name.lowercase().replace("+", " plus").replace(Regex("[^a-z0-9 ]"), " ").trim()
            n == k || n.startsWith("$k ") || (k == "prime video" && n.startsWith("amazon prime video")) ||
                (k == "max" && (n == "hbo max" || n.startsWith("max "))) || (k == "tubi" && n.startsWith("tubi")) ||
                (k == "peacock" && n.startsWith("peacock")) || (k == "paramount plus" && n.startsWith("paramount plus"))
        }
    }

    /** Opened from TV Hub to watch something (so the app can ask "did you finish it?" when you come back). */
    data class Away(val id: TraktId, val title: String, val app: String, val at: Long)
    @Volatile var away: Away? = null

    fun installed(ctx: Context, a: App): String? = a.packages.firstOrNull { p ->
        try { ctx.packageManager.getPackageInfo(p, 0); true } catch (_: Exception) { false }
    }

    fun open(ctx: Context, a: App): String? {
        val pkg = installed(ctx, a)
        val pm = ctx.packageManager
        if (pkg != null) {
            (pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg))?.let { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return null }
        }
        return try {
            val link = if (a.store.isNotEmpty()) "market://details?id=${a.store}" else "market://search?q=" + Uri.encode(a.name) + "&c=apps"
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "Opening ${a.name} in the store."
        } catch (_: Exception) { "Install ${a.name} from your app store." }
    }

    /** Searches [a] for [title]: its search page in the app when it supports that, else opens the app with the title copied. */
    fun search(ctx: Context, a: App, title: String): String? {
        val pkg = installed(ctx, a) ?: return open(ctx, a)
        val url = a.search.format(java.net.URLEncoder.encode(title, "UTF-8"))
        // Android TV's search intent first (most TV apps take it), then the app's web link.
        val tries = listOf(
            Intent(Intent.ACTION_SEARCH).setPackage(pkg).putExtra(android.app.SearchManager.QUERY, title),
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(pkg),
        )
        for (i in tries) try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return null } catch (_: Exception) {}
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("title", title))
        open(ctx, a)
        return "Opened ${a.name}: search for \"$title\" (copied)."
    }
}
