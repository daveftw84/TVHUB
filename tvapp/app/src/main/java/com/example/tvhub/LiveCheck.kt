package com.example.tvhub

import android.content.Context
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Your TV Hub server's live channel check (server/catalog/livecheck.js), for playlists from your own Xtream Codes /
 * XUI panel: channels the server found down are left out until a later test finds them working (never in event
 * categories), channels with no guide id get the one the server matched by name, and channels with no category get
 * the one the server worked out. Only channels from that panel are touched (its addresses come as hashes).
 */
object LiveCheck {
    const val HIDE = "live_hide_down"

    data class Report(val hosts: Set<String>, val down: Set<String>, val epg: Map<String, String>, val cats: Map<String, String>)

    /** How many channels the last playlist load left out, for Settings. */
    @Volatile var hidden = 0
    @Volatile private var cached: Report? = null

    private fun file(ctx: Context) = File(ctx.filesDir, "livecheck.json")

    private fun parse(text: String): Report {
        val o = JSONObject(text)
        fun strings(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty().toSet()
        fun map(k: String) = o.optJSONObject(k)?.let { m -> m.keys().asSequence().associateWith { m.optString(it) } }.orEmpty()
        return Report(strings("hosts"), strings("down"), map("epg"), map("categories"))
    }

    @Volatile private var failedAt = 0L

    /**
     * The server's latest report, else the last one saved (so channels don't come back while the server is away).
     * Never holds up Live TV for long: 3 seconds at most, and an unreachable server isn't asked again for 30 minutes.
     */
    private fun report(ctx: Context): Report? {
        val base = HubServer.base(ctx) ?: return null
        val fresh = if (System.currentTimeMillis() - failedAt < 30 * 60_000L) null else runCatching {
            Net.client().newBuilder().connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(3, java.util.concurrent.TimeUnit.SECONDS).build()
                .newCall(Request.Builder().url("$base/live/report").build()).execute().use { r ->
                    // 404: this server doesn't run the check (no panel set), so there's nothing to apply.
                    if (r.code == 404) { file(ctx).delete(); "" } else if (!r.isSuccessful) null else r.body!!.string().also { parse(it); file(ctx).writeText(it) }
                }
        }.getOrNull().also { if (it == null) failedAt = System.currentTimeMillis() }
        if (fresh == "") { cached = null; return null }
        return (fresh ?: runCatching { file(ctx).readText() }.getOrNull())?.let { runCatching { parse(it) }.getOrNull() }
            .also { cached = it }
    }

    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.lowercase().toByteArray()).joinToString("") { "%02x".format(it) }

    /** The panel's stream id for [c] when it comes from the checked panel. */
    private fun streamId(c: Channel, hosts: Set<String>): String? {
        val host = runCatching { java.net.URI(c.url).host }.getOrNull() ?: return null
        if (sha1(host) !in hosts) return null
        return c.uid?.takeIf { it.startsWith("xc:") }?.removePrefix("xc:")
            ?: Regex("/(\\d+)(\\.\\w+)?$").find(c.url.substringBefore('?'))?.groupValues?.get(1)
    }

    /** [list] with the server's findings applied (blocking). [events] are the event categories: never hidden. */
    fun apply(ctx: Context, list: List<Channel>, events: Set<String>): List<Channel> {
        val r = report(ctx) ?: return list.also { hidden = 0 }
        if (r.hosts.isEmpty()) return list
        val hide = Opt.bool(HIDE, true)
        var n = 0
        val out = list.mapNotNull { c ->
            val id = streamId(c, r.hosts) ?: return@mapNotNull c
            if (hide && id in r.down && (c.origGroup ?: c.group) !in events) { n++; return@mapNotNull null }
            var ch = c
            // Only channels with a provider id: a guide id is part of the others' saved key (favorites).
            if (ch.tvgId.isNullOrBlank() && ch.uid != null) r.epg[id]?.let { ch = ch.copy(tvgId = it) }
            if (ch.group.isBlank() || ch.group.equals("Other", true) || ch.group.equals("Uncategorized", true))
                r.cats[id]?.let { ch = ch.copy(group = it, origGroup = ch.origGroup ?: ch.group) }
            ch
        }
        hidden = n
        return out
    }
}
