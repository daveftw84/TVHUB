package com.example.tvhub

import android.content.Context
import android.content.Intent
import android.net.Uri

/** Play in VLC, Nova Video Player, Just (Video) Player or MX Player instead of TV Hub's own player. */
object ExternalPlayer {
    const val KEY = "external_player"          // off, ask, vlc, nova, just, mx
    const val LIVE = "external_player_live"    // Live TV too (off by default)
    data class Player(val id: String, val name: String, val packages: List<String>)
    val players = listOf(
        Player("vlc", "VLC", listOf("org.videolan.vlc", "org.videolan.vlc.betav7neon")),
        Player("nova", "Nova Video Player", listOf("org.courville.nova")),
        Player("just", "Just (Video) Player", listOf("com.brouken.player")),
        Player("mx", "MX Player", listOf("com.mxtech.videoplayer.pro", "com.mxtech.videoplayer.ad", "com.mxtech.videoplayer.beta")),
    )
    val choices = listOf("off" to "TV Hub's player", "ask" to "Ask each time") + players.map { it.id to it.name }

    /** True when videos should open outside TV Hub. */
    val on: Boolean get() = Opt.str(KEY, "off") != "off"
    val forLive: Boolean get() = on && Opt.bool(LIVE, false)

    fun installed(ctx: Context, p: Player): String? = p.packages.firstOrNull { runCatching { ctx.packageManager.getPackageInfo(it, 0) }.isSuccess }

    /**
     * Opens [uri] in the chosen player ([which] overrides the setting). Returns null when it opened, else a message
     * (not installed: the app store opens).
     */
    fun play(ctx: Context, uri: Uri, title: String, positionMs: Long = 0, which: String = Opt.str(KEY, "off")): String? {
        // Files of TV Hub's own (recordings, downloads) go out through its file provider.
        val link = if (uri.scheme == "file") runCatching {
            androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", java.io.File(uri.path!!))
        }.getOrDefault(uri) else uri
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(link, "video/*")
            .putExtra("title", title).putExtra("filename", title)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (positionMs > 0) { i.putExtra("position", positionMs.toInt()); i.putExtra("from_start", false) }
        val p = players.firstOrNull { it.id == which }
        if (p == null) {
            return try { ctx.startActivity(Intent.createChooser(i, Ui.tr("Play with")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); null }
            catch (_: Exception) { Ui.tr("No video player app found.") }
        }
        val pkg = installed(ctx, p) ?: run {
            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + p.packages.first())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return Ui.tr("Install ${p.name} first.")
        }
        // VLC reads the position as a Long.
        if (p.id == "vlc" && positionMs > 0) i.putExtra("position", positionMs)
        return try { ctx.startActivity(i.setPackage(pkg)); null } catch (_: Exception) { Ui.tr("${p.name} couldn't open this video.") }
    }

    fun toastIf(ctx: Context, msg: String?) { if (msg != null) android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_LONG).show() }
}
