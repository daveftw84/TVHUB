package com.example.tvhub

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * More VPNs: besides TV Hub's own WireGuard tunnel (above), open or install the big VPN apps, see whether a VPN is
 * on, and Tailscale / ZeroTier to reach your PC hub and servers from anywhere without opening ports.
 */
object VpnApps {
    data class App(val name: String, val pkg: String, val note: String)
    val apps = listOf(
        App("Tailscale", "com.tailscale.ipn", "Private network to your PC hub, Plex and servers from anywhere (free)."),
        App("WireGuard", "com.wireguard.android", "Any provider's WireGuard file; or paste it into TV Hub's tunnel above."),
        App("Proton VPN", "ch.protonvpn.android", "Free plan; Android TV app. WireGuard files for TV Hub's tunnel too."),
        App("Mullvad VPN", "net.mullvad.mullvadvpn", "No account details; WireGuard files available."),
        App("NordVPN", "com.nordvpn.android", "Android TV app."),
        App("Surfshark", "com.surfshark.vpnclient.android", "Android TV app; WireGuard files available."),
        App("ExpressVPN", "com.expressvpn.vpn", "Android TV and Fire TV app."),
        App("Private Internet Access", "com.privateinternetaccess.android", "Android TV app; WireGuard."),
        App("Windscribe", "com.windscribe.vpn", "Free plan; Android TV app; WireGuard files."),
        App("Cloudflare WARP (1.1.1.1)", "com.cloudflare.onedotonedotonedotone", "Free; speeds up and encrypts, doesn't change your country."),
        App("OpenVPN Connect", "net.openvpn.openvpn", "For .ovpn files from your provider or router."),
        App("ZeroTier", "com.zerotier.one", "Private network like Tailscale."),
    )
    fun installed(ctx: Context, pkg: String) = runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    fun active(ctx: Context): Boolean {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }
    fun open(ctx: Context, a: App) {
        val launch = ctx.packageManager.getLeanbackLaunchIntentForPackage(a.pkg) ?: ctx.packageManager.getLaunchIntentForPackage(a.pkg)
        val i = launch ?: (if (android.os.Build.MANUFACTURER.equals("Amazon", true)) Intent(Intent.ACTION_VIEW, Uri.parse("amzn://apps/android?p=${a.pkg}"))
            else Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${a.pkg}")))
        try { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: Exception) { runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${a.pkg}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
    }
}

@Composable
fun VpnApps() {
    val ctx = LocalContext.current
    val on = remember { VpnApps.active(ctx) }
    Column(Modifier.padding(top = 12.dp)) {
        Text("Other VPN apps", style = MaterialTheme.typography.titleMedium)
        Text(if (on) "A VPN is on right now." else "No VPN is on right now.", style = MaterialTheme.typography.bodySmall)
        VpnApps.apps.forEach { a ->
            val has = remember(a.pkg) { VpnApps.installed(ctx, a.pkg) }
            TextButton(onClick = { VpnApps.open(ctx, a) }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) {
                Column(Modifier.weight(1f)) { Text((if (has) "Open " else "Get ") + a.name); Text(a.note, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}
