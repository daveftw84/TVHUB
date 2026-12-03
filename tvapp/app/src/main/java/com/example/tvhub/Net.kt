package com.example.tvhub

import android.content.Context
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * One shared, fast HTTP client (HTTP/2, kept-alive connections) for streams, playlists and guides.
 *
 * Settings > Network > Cloudflare DNS (1.1.1.1): looks up server names with Cloudflare's encrypted
 * DNS-over-HTTPS instead of your internet provider's DNS. That avoids slow or broken provider DNS and
 * DNS-based blocking, and keeps lookups private. If Cloudflare can't be reached, the normal DNS is used.
 */
object Net {
    const val CLOUDFLARE = "cloudflare_dns"

    private val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private val cloudflare: OkHttpClient by lazy {
        val doh = DnsOverHttps.Builder().client(base)
            .url(okhttp3.HttpUrl.Builder().scheme("https").host("cloudflare-dns.com").addPathSegment("dns-query").build())
            .bootstrapDnsHosts(listOf("1.1.1.1", "1.0.0.1", "2606:4700:4700::1111", "2606:4700:4700::1001").map { InetAddress.getByName(it) })
            .includeIPv6(true)
            .build()
        // Fall back to the system DNS when Cloudflare doesn't answer (captive portals, blocked DoH).
        val dns = object : okhttp3.Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                try { doh.lookup(hostname).ifEmpty { okhttp3.Dns.SYSTEM.lookup(hostname) } } catch (_: Exception) { okhttp3.Dns.SYSTEM.lookup(hostname) }
        }
        base.newBuilder().dns(dns).build()
    }

    /** [text] through the device database: kept [ttlMs], the last copy used when the site can't be reached. */
    fun cachedText(url: String, ttlMs: Long, what: String = "The server"): String = MetaDb.cached("net:$url", ttlMs) { text(url, USER_AGENT, 30, what) }

    /** Cloudflare (1.1.1.1) DNS answer only, no fallback: for the network check. */
    fun cloudflareLookup(host: String): List<InetAddress> = DnsOverHttps.Builder().client(base)
        .url(okhttp3.HttpUrl.Builder().scheme("https").host("cloudflare-dns.com").addPathSegment("dns-query").build())
        .bootstrapDnsHosts(listOf("1.1.1.1", "1.0.0.1").map { InetAddress.getByName(it) }).build().lookup(host)

    /** A client that skips DNS and connects to [ip] for every host: tells DNS problems from blocked connections. */
    fun pinned(ip: InetAddress): OkHttpClient = base.newBuilder().dns(object : okhttp3.Dns { override fun lookup(hostname: String) = listOf(ip) }).connectTimeout(8, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()

    val cloudflareOn: Boolean get() = try { Opt.bool(CLOUDFLARE, false) } catch (_: Exception) { false }

    /** The client to use now (Cloudflare DNS when it's turned on). */
    fun client(readTimeoutSec: Long = 60): OkHttpClient {
        val c = if (cloudflareOn) cloudflare else base
        return if (readTimeoutSec == 60L) c else c.newBuilder().readTimeout(readTimeoutSec, TimeUnit.SECONDS).build()
    }

    /** GET [url]; throws with the HTTP code when it fails. Close the response when done. */
    fun get(url: String, userAgent: String = USER_AGENT, readTimeoutSec: Long = 60, what: String = "The server"): Response {
        val r = client(readTimeoutSec).newCall(Request.Builder().url(url).header("User-Agent", userAgent).build()).execute()
        if (!r.isSuccessful) { val code = r.code; r.close(); throw IOException("$what returned HTTP $code") }
        return r
    }

    fun text(url: String, userAgent: String = USER_AGENT, readTimeoutSec: Long = 60, what: String = "The server"): String =
        get(url, userAgent, readTimeoutSec, what).use { it.body?.string().orEmpty() }

    /** Stream loader for the players (keeps connections open between segments, uses Cloudflare DNS when on). */
    fun dataSource(userAgent: String): OkHttpDataSource.Factory = OkHttpDataSource.Factory(client()).setUserAgent(userAgent)

    fun mediaSources(ctx: Context, userAgent: String = USER_AGENT): DefaultMediaSourceFactory =
        DefaultMediaSourceFactory(ctx).setDataSourceFactory(androidx.media3.datasource.DefaultDataSource.Factory(ctx, dataSource(userAgent)))

    /** How long a lookup takes with the current DNS (for Settings). */
    fun testLookup(host: String = "api.trakt.tv"): String {
        val t0 = System.nanoTime()
        val ips = client().dns.lookup(host)
        val ms = (System.nanoTime() - t0) / 1_000_000
        return "${if (cloudflareOn) "Cloudflare 1.1.1.1" else "Device DNS"}: $host → ${ips.firstOrNull()?.hostAddress ?: "?"} in $ms ms"
    }
}
