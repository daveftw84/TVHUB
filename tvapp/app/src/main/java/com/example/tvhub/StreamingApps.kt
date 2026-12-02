package com.example.tvhub

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Netflix, Hulu, Prime Video, Crunchyroll and more: open the app, or search it for a title
 * (their own apps play it; sign-in and subscriptions stay in those apps).
 */
object StreamingApps {
    data class App(val name: String, val color: Long, val packages: List<String>, val search: String, val store: String)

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
    )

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
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${a.store}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); "Opening ${a.name} in the store."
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
