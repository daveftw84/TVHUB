package com.example.tvhub

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.graphics.drawable.toBitmap
import androidx.tvprovider.media.tv.PreviewChannel
import androidx.tvprovider.media.tv.PreviewChannelHelper
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram

/**
 * TV Hub's rows on the TV's own home screen (Google TV / Android TV "Home screen channels", like Kodi's and Plex's):
 * Continue Watching, your Live TV channels (favorites, then recent), Trending Movies and Trending TV Shows. Each card
 * opens straight into TV Hub (plays the movie or episode, tunes the channel, or shows the title's page). Continue
 * Watching also goes to the Play Next row. Rows refresh whenever TV Hub has new data; nothing runs in the background.
 * Turn rows on or off on the TV: Settings > Customize channels (or long-press a row on the home screen).
 */
object TvHomeRows {
    const val ENABLED = "tv_home_rows"
    private const val PREFS = "tv_home_rows"

    data class Card(val id: String, val title: String, val description: String?, val art: String?, val target: String,
                    val kind: Int, val wide: Boolean = false, val positionMs: Long = 0, val durationMs: Long = 0)

    // Home-screen rows came with Android 8 (the older launcher's single row isn't used).
    private fun supported(ctx: Context) = android.os.Build.VERSION.SDK_INT >= 26 &&
        ctx.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) && !AppLauncher.isFireTv()

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Opens TV Hub at [target] (handled by App.kt through [Shortcuts]). */
    private fun link(ctx: Context, target: String): Uri =
        Uri.parse(Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra(Shortcuts.EXTRA, target)
            .toUri(Intent.URI_INTENT_SCHEME))

    /** Publishes all rows (blocking: call off the main thread). Rows whose cards didn't change are left alone. */
    fun publish(ctx: Context, rows: List<Pair<String, List<Card>>>, continueWatching: List<Card>) {
        if (!supported(ctx)) return
        if (!Opt.bool(ENABLED, true)) { clear(ctx); return }
        val helper = PreviewChannelHelper(ctx)
        val mine = runCatching { helper.allChannels }.getOrDefault(emptyList())
        rows.forEachIndexed { i, (name, cards) ->
            runCatching { publishRow(ctx, helper, mine, name, cards, default = i == 0) }
                .onFailure { android.util.Log.w("TvHomeRows", "row $name", it) }
        }
        runCatching { publishWatchNext(ctx, continueWatching) }
    }

    private fun publishRow(ctx: Context, helper: PreviewChannelHelper, mine: List<PreviewChannel>, name: String, cards: List<Card>, default: Boolean) {
        val key = "row:$name"
        val sign = cards.joinToString("|") { it.id + "@" + it.positionMs / 60_000 }
        val p = prefs(ctx)
        var channelId = mine.firstOrNull { it.internalProviderId == key }?.id ?: -1L
        if (channelId >= 0 && p.getString("$key:sign", null) == sign) return
        if (channelId < 0) {
            val logo = ctx.packageManager.getApplicationIcon(ctx.packageName).toBitmap(256, 256)
            val channel = PreviewChannel.Builder()
                .setDisplayName("TV Hub · ${Ui.tr(name)}")
                .setAppLinkIntentUri(link(ctx, "tab:HOME"))
                .setInternalProviderId(key)
                .setLogo(logo)
                .build()
            // The first row is TV Hub's default row: the home screen shows it without asking.
            channelId = if (default) helper.publishDefaultChannel(channel) else helper.publishChannel(channel)
            if (channelId < 0) return
        }
        // Replace the row's cards.
        p.getStringSet("$key:programs", emptySet())!!.forEach { id -> id.toLongOrNull()?.let { runCatching { helper.deletePreviewProgram(it) } } }
        val ids = HashSet<String>()
        cards.take(25).forEachIndexed { i, c ->
            val b = PreviewProgram.Builder()
                .setChannelId(channelId)
                .setType(c.kind)
                .setTitle(c.title)
                .setIntentUri(link(ctx, c.target))
                .setInternalProviderId(c.id)
                .setWeight(1000 - i)
                .setPosterArtAspectRatio(if (c.wide) TvContractCompat.PreviewProgramColumns.ASPECT_RATIO_16_9 else TvContractCompat.PreviewProgramColumns.ASPECT_RATIO_2_3)
            c.description?.takeIf { it.isNotBlank() }?.let { b.setDescription(it.take(300)) }
            c.art?.let { b.setPosterArtUri(Uri.parse(it)) }
            if (c.durationMs > 0) { b.setDurationMillis(c.durationMs.toInt()); b.setLastPlaybackPositionMillis(c.positionMs.toInt()) }
            val id = helper.publishPreviewProgram(b.build())
            if (id >= 0) ids += id.toString()
        }
        p.edit().putStringSet("$key:programs", ids).putString("$key:sign", sign).apply()
    }

    /** Continue Watching in the TV's Play Next row. */
    private fun publishWatchNext(ctx: Context, cards: List<Card>) {
        val p = prefs(ctx)
        val sign = cards.joinToString("|") { it.id + "@" + it.positionMs / 60_000 }
        if (p.getString("watchnext:sign", null) == sign) return
        p.getStringSet("watchnext:programs", emptySet())!!.forEach { id ->
            id.toLongOrNull()?.let { runCatching { ctx.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(it), null, null) } }
        }
        val helper = PreviewChannelHelper(ctx)
        val ids = HashSet<String>()
        val now = System.currentTimeMillis()
        cards.take(10).forEachIndexed { i, c ->
            val b = WatchNextProgram.Builder()
                .setType(c.kind)
                .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                .setLastEngagementTimeUtcMillis(now - i * 60_000L)
                .setTitle(c.title)
                .setIntentUri(link(ctx, c.target))
                .setInternalProviderId(c.id)
                .setPosterArtAspectRatio(TvContractCompat.PreviewProgramColumns.ASPECT_RATIO_2_3)
            c.description?.takeIf { it.isNotBlank() }?.let { b.setDescription(it.take(300)) }
            c.art?.let { b.setPosterArtUri(Uri.parse(it)) }
            if (c.durationMs > 0) { b.setDurationMillis(c.durationMs.toInt()); b.setLastPlaybackPositionMillis(c.positionMs.toInt()) }
            val id = runCatching { helper.publishWatchNextProgram(b.build()) }.getOrDefault(-1L)
            if (id >= 0) ids += id.toString()
        }
        p.edit().putStringSet("watchnext:programs", ids).putString("watchnext:sign", sign).apply()
    }

    /** Removes every TV Hub row and Play Next card (the setting was turned off). */
    fun clear(ctx: Context) {
        if (!supported(ctx)) return
        val helper = PreviewChannelHelper(ctx)
        runCatching { helper.allChannels.forEach { helper.deletePreviewChannel(it.id) } }
        val p = prefs(ctx)
        p.getStringSet("watchnext:programs", emptySet())!!.forEach { id ->
            id.toLongOrNull()?.let { runCatching { ctx.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(it), null, null) } }
        }
        p.edit().clear().apply()
    }

    // ------------------------------------------------------------------ cards from TV Hub's own data

    private fun art(t: HubTitle): String? = (t.traktId?.imdb ?: t.item?.imdb)?.let { Cinemeta.poster(it) } ?: TmdbPosters.plain(t.poster)

    /** A title: plays from Plex when it's there (at its resume point), else opens its page in TV Hub. */
    fun titleCard(t: HubTitle): Card {
        val item = t.item
        val show = t.isShow()
        val kind = when {
            item?.type == "episode" -> TvContractCompat.PreviewProgramColumns.TYPE_TV_EPISODE
            show -> TvContractCompat.PreviewProgramColumns.TYPE_TV_SERIES
            else -> TvContractCompat.PreviewProgramColumns.TYPE_MOVIE
        }
        val target = item?.ratingKey?.let { "plex:$it:${item.viewOffset}" }
            ?: "title:${if (show) "s" else "m"}:${t.traktId?.imdb.orEmpty()}:${t.title}"
        return Card(item?.ratingKey?.let { "plex:$it" } ?: ("t:" + (t.traktId?.imdb ?: t.title)), t.title,
            t.overview ?: item?.summary, art(t), target, kind,
            positionMs = item?.viewOffset ?: 0, durationMs = item?.duration ?: 0)
    }

    fun channelCard(ch: Channel, now: String?): Card =
        Card("chan:" + ch.key, ch.name, now, ch.logo, "chan:" + ch.key, TvContractCompat.PreviewProgramColumns.TYPE_CHANNEL, wide = true)
}
