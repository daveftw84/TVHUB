package com.example.tvhub

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/**
 * Video calls: open (or install) the popular calling apps, or join a call link (FaceTime, Meet, Zoom, Teams, WhatsApp).
 * On a TV most of them need a USB webcam (Google TV / Shield / Fire TV Cube). Calls keep going in a small window
 * (picture-in-picture) where the app supports it, so you can call while you watch.
 */
object CallApps {
    data class App(val name: String, val pkg: String, val note: String, val tv: Boolean)
    val apps = listOf(
        App("Google Meet", "com.google.android.apps.tachyon", "Calls and meetings; works on Google TV with a USB camera. FaceTime friends can join by link.", true),
        App("Zoom", "us.zoom.videomeetings", "Meetings and calls; Fire TV Cube and Android TV with a camera.", true),
        App("WhatsApp", "com.whatsapp", "Video calls to your contacts (phones and tablets).", false),
        App("Messenger", "com.facebook.orca", "Facebook video calls and rooms.", false),
        App("Instagram", "com.instagram.android", "Video chat in messages.", false),
        App("Microsoft Teams", "com.microsoft.teams", "Work and family calls.", true),
        App("Discord", "com.discord", "Voice and video channels with friends.", false),
        App("Telegram", "org.telegram.messenger", "Encrypted video calls and group calls.", false),
        App("Signal", "org.thoughtcrime.securesms", "End-to-end encrypted video calls.", false),
        App("Snapchat", "com.snapchat.android", "Video chat with friends.", false),
        App("Viber", "com.viber.voip", "Free video calls.", false),
        App("LINE", "jp.naver.line.android", "Video calls (popular in Asia).", false),
        App("KakaoTalk", "com.kakao.talk", "Video calls (popular in Korea).", false),
        App("imo", "com.imo.android.imoim", "Light video calls that work on slow internet.", false),
        App("Webex", "com.cisco.webex.meetings", "Meetings.", true),
    )
    fun installed(ctx: Context, pkg: String) = runCatching { ctx.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    fun open(ctx: Context, a: App) = VpnApps.open(ctx, VpnApps.App(a.name, a.pkg, a.note))

    /** A call link: opens in its app when installed, else the browser (FaceTime links work in Chrome or Edge). */
    fun join(ctx: Context, link: String): String? {
        val u = link.trim().let { if (it.startsWith("http")) it else "https://$it" }
        return try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); null
        } catch (_: Exception) {
            Browser.pending = u; "No app on this device opens that link; it's in TV Hub's browser (Apps › Browser)."
        }
    }
}

/** Friends › Video calls. */
@Composable
fun VideoCallsDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val tv = rememberIsTv()
    var link by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("📞 Video calls") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                Text(if (tv) "TVs need a USB webcam for video calls (Google TV, Shield, Fire TV Cube). Calls keep going in a small window while you watch, where the app allows it."
                    else "Calls keep going in a small window (picture-in-picture) while you use TV Hub.", style = MaterialTheme.typography.bodySmall)
                // The apps first (installed ones at the top): on a TV remote, the link box would pop the keyboard up on the way.
                CallApps.apps.map { it to CallApps.installed(ctx, it.pkg) }
                    .sortedWith(compareByDescending<Pair<CallApps.App, Boolean>> { it.second }.thenByDescending { !tv || it.first.tv })
                    .forEach { (a, has) ->
                        TextButton(onClick = { CallApps.open(ctx, a) }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) {
                            Column(Modifier.weight(1f)) { Text((if (has) "Open " else "Get ") + a.name); Text(a.note, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                Text("FaceTime is Apple-only, but iPhone friends can send you a FaceTime link: it opens in a browser.", style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp))
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    OutlinedTextField(link, { link = it }, singleLine = true, label = { Text("Join a call link (FaceTime, Meet, Zoom, Teams…)") }, modifier = Modifier.weight(1f))
                    TextButton(onClick = { msg = CallApps.join(ctx, link) }, enabled = link.isNotBlank(), modifier = Modifier.focusRing(ButtonShape)) { Text("Join") }
                }
                msg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { Button(onClick = onClose, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") } },
    )
}
