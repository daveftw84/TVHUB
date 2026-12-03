package com.example.tvhub

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress

/**
 * Network check for the assistant: does Cloudflare DNS (1.1.1.1) fix it, does it need a VPN, or neither?
 * - DNS: the system's answer vs Cloudflare's for the provider's host (missing, 0.0.0.0/127.x/private = blocked by DNS).
 * - Connection: connect straight to Cloudflare's address; a reset/timeout to the provider while other sites work
 *   means the internet provider blocks or throttles it, which DNS can't fix (a VPN can).
 * - Speed: the provider vs Cloudflare's speed test; much slower to the provider only = throttling or a busy provider.
 */
object NetDoctor {
    private fun bad(a: InetAddress) = a.isAnyLocalAddress || a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress

    fun hosts(plex: PlexViewModel): List<String> = listOfNotNull(
        Playlists.active?.let { p -> (if (p.type == "xc") p.server else p.url).let { runCatching { android.net.Uri.parse(if (it.startsWith("http")) it else "http://$it").host }.getOrNull() } },
        plex.server?.url?.let { android.net.Uri.parse(it).host },
    ).filter { it.isNotBlank() }.distinct()

    private fun mbps(client: okhttp3.OkHttpClient, url: String): Double? = runCatching {
        val t0 = System.nanoTime(); var n = 0L
        client.newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).build()).execute().use { r ->
            val src = r.body?.byteStream() ?: return null
            val buf = ByteArray(64 * 1024)
            while (System.nanoTime() - t0 < 5_000_000_000L) { val k = src.read(buf); if (k < 0) break; n += k }
        }
        n * 8 / ((System.nanoTime() - t0) / 1e9) / 1e6
    }.getOrNull()

    /** Blocking. [host] empty = the active playlist's server and the Plex server. Returns JSON for the assistant. */
    fun check(ctx: Context, plex: PlexViewModel, host: String?, streamUrl: String?): String {
        val out = JSONObject()
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        out.put("vpn_on", caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true)
        out.put("connection", when { caps == null -> "offline"; caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"; caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"; else -> "other" })
        out.put("cloudflare_dns_setting_on", Net.cloudflareOn)
        val internetOk = runCatching { Net.client(10).newCall(Request.Builder().url("https://www.cloudflare.com/cdn-cgi/trace").build()).execute().use { it.isSuccessful } }.getOrDefault(false)
        out.put("internet_ok", internetOk)
        val list = host?.takeIf { it.isNotBlank() }?.let { listOf(it.removePrefix("http://").removePrefix("https://").substringBefore('/').substringBefore(':')) } ?: hosts(plex)
        val checks = org.json.JSONArray()
        for (h in list) {
            val o = JSONObject().put("host", h)
            val sys = runCatching { InetAddress.getAllByName(h).toList() }.getOrNull()
            val cf = runCatching { Net.cloudflareLookup(h) }.getOrNull()
            o.put("system_dns", sys?.joinToString { it.hostAddress ?: "" } ?: "no answer")
            o.put("cloudflare_dns", cf?.joinToString { it.hostAddress ?: "" } ?: "no answer")
            val sysBlocked = sys == null || sys.isEmpty() || sys.all { bad(it) }
            val cfOk = !cf.isNullOrEmpty() && cf.any { !bad(it) }
            val differs = cfOk && sys != null && sys.map { it.hostAddress }.toSet().intersect(cf!!.map { it.hostAddress }.toSet()).isEmpty()
            o.put("dns_blocked_by_isp", sysBlocked && cfOk)
            o.put("dns_answers_differ", differs)
            // Connect directly to the real address.
            val ip = cf?.firstOrNull { !bad(it) } ?: sys?.firstOrNull { !bad(it) }
            if (ip != null) {
                val probe = "http://$h/"
                val r = runCatching { Net.pinned(ip).newCall(Request.Builder().url(probe).header("User-Agent", USER_AGENT).build()).execute().use { it.code } }
                o.put("connect", r.fold({ "ok (HTTP $it)" }, { "failed: " + (it.javaClass.simpleName + " " + (it.message ?: "")).take(80) }))
                o.put("connect_blocked", r.isFailure && internetOk)
            }
            checks.put(o)
        }
        out.put("hosts", checks)
        // Speed: the stream vs Cloudflare.
        val cdn = mbps(Net.client(10), "https://speed.cloudflare.com/__down?bytes=25000000")
        out.put("speed_to_cloudflare_mbps", cdn?.let { "%.1f".format(it) } ?: "failed")
        streamUrl?.let { u -> out.put("speed_to_stream_mbps", mbps(Net.client(10), u)?.let { "%.1f".format(it) } ?: "failed") }
        // A plain verdict for the assistant to explain.
        val hostsList = (0 until checks.length()).map { checks.getJSONObject(it) }
        val verdict = when {
            !internetOk -> "The internet itself isn't working: check Wi-Fi/Ethernet and the router. Neither DNS nor a VPN will help."
            hostsList.any { it.optBoolean("dns_blocked_by_isp") } -> "The internet provider's DNS blocks or can't find the server; Cloudflare DNS (1.1.1.1) finds it. Turn on Cloudflare DNS (setting ${Net.CLOUDFLARE}) — this should fix it, no VPN needed."
            hostsList.any { it.optBoolean("connect_blocked") } -> "DNS is fine but connections to the server are cut off while other sites work: the internet provider is likely blocking it. 1.1.1.1 won't fix this; a VPN will (or the provider's other server address)."
            streamUrl != null && cdn != null && (out.optString("speed_to_stream_mbps").toDoubleOrNull() ?: cdn) < cdn / 4 && cdn > 10 ->
                "The connection is fast (${"%.0f".format(cdn)} Mbps) but the stream is much slower: the provider is busy or the internet provider throttles it. A VPN helps only with throttling; try another server/region from the provider first. DNS won't change speed."
            cdn != null && cdn < 8 -> "The connection itself is slow (${"%.1f".format(cdn)} Mbps): use Ethernet or 5 GHz Wi-Fi, restart the router. DNS or a VPN won't make it faster (a VPN usually makes it slower)."
            else -> "No DNS blocking or connection blocking found. Cloudflare DNS can still speed up the first connection; a VPN isn't needed."
        }
        out.put("verdict", verdict)
        return out.toString()
    }
}
