package com.example.tvhub

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat

/**
 * Menus on your Android home screen: pin any TV Hub menu (a Live TV group, Favorites, the Guide, Trakt,
 * a Plex library...) as its own icon, and the app icon's long-press menu offers the main ones.
 * Opening one sends an intent with [EXTRA] (e.g. "tab:GUIDE", "group:NEWS", "trakt", "plexlib:3").
 */
object Shortcuts {
    const val EXTRA = "tvhub_open"

    /** The menu a shortcut asked to open; App handles it and clears it. */
    var pending by mutableStateOf<String?>(null)

    fun handle(intent: Intent?) {
        intent?.getStringExtra(EXTRA)?.let { pending = it }
    }

    fun done() { pending = null }

    private fun intent(ctx: Context, target: String) =
        Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(EXTRA, target)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    private fun info(ctx: Context, target: String, label: String): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(ctx, "tvhub:" + target.take(60))
            .setShortLabel(label.take(24))
            .setLongLabel(label.take(40))
            .setIcon(IconCompat.createWithResource(ctx, ctx.applicationInfo.icon))
            .setIntent(intent(ctx, target))
            .build()

    /** Asks the launcher to put [label] on the home screen. Returns a message for the user. */
    fun pin(ctx: Context, target: String, label: String): String =
        if (ShortcutManagerCompat.isRequestPinShortcutSupported(ctx)) {
            ShortcutManagerCompat.requestPinShortcut(ctx, info(ctx, target, label), null)
            "Added \"$label\" — confirm on the home screen if asked."
        } else {
            // Most TV launchers can't pin; it's still in the app icon's menu where supported.
            try { ShortcutManagerCompat.pushDynamicShortcut(ctx, info(ctx, target, label)) } catch (_: Exception) {}
            "This home screen doesn't allow pinned shortcuts. \"$label\" was added to the app icon's long-press menu instead (where supported)."
        }

    /** The app icon's long-press menu: Live TV, Guide, Favorites, Trakt. */
    fun setDefaults(ctx: Context) {
        try {
            val list = listOf("tab:LIVE" to "Live TV", "tab:GUIDE" to "TV Guide", "group:Favorites" to "Favorite Channels", "trakt" to "Trakt")
                .map { (t, l) -> info(ctx, t, l) }
            ShortcutManagerCompat.setDynamicShortcuts(ctx, list.take(ShortcutManagerCompat.getMaxShortcutCountPerActivity(ctx).coerceAtLeast(1)))
        } catch (_: Exception) {}
    }
}
