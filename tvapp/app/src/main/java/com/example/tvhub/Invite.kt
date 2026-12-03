package com.example.tvhub

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.net.URLEncoder

/**
 * Invites for watch parties, game rooms and your RomM library, sent with the messaging apps on this device
 * (WhatsApp, Telegram, Discord, Messenger, Signal, SMS…) or, on a TV, as a QR code to scan with a phone.
 * The link opens TV Hub on the friend's device (or a page saying how to get it).
 */
object Invite {
    data class App(val name: String, val pkg: String)
    val apps = listOf(
        App("WhatsApp", "com.whatsapp"), App("WhatsApp Business", "com.whatsapp.w4b"), App("Telegram", "org.telegram.messenger"),
        App("Discord", "com.discord"), App("Messenger", "com.facebook.orca"), App("Signal", "org.thoughtcrime.securesms"),
        App("Messages", "com.google.android.apps.messaging"), App("Samsung Messages", "com.samsung.android.messaging"),
        App("Instagram", "com.instagram.android"), App("Snapchat", "com.snapchat.android"), App("X", "com.twitter.android"),
        App("Viber", "com.viber.voip"), App("LINE", "jp.naver.line.android"), App("WeChat", "com.tencent.mm"),
        App("KakaoTalk", "com.kakao.talk"), App("Slack", "com.Slack"), App("Teams", "com.microsoft.teams"), App("Element", "im.vector.app"),
    )

    fun installed(ctx: Context) = apps.filter { a -> runCatching { ctx.packageManager.getPackageInfo(a.pkg, 0) }.isSuccess }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** The invite page on your lobby server (falls back to TV Hub's app link if there's no server). */
    fun link(ctx: Context, kind: String, params: Map<String, String>): String {
        val q = (params + ("k" to kind) + ("from" to CastHub.deviceName)).entries.joinToString("&") { enc(it.key) + "=" + enc(it.value) }
        val base = OnlineRooms.server(ctx)
        return if (base.isNotEmpty()) "$base/i?$q" else "tvhub://$kind?$q"
    }

    fun send(ctx: Context, text: String, pkg: String?) {
        val i = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        try {
            if (pkg != null) ctx.startActivity(i.setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            else ctx.startActivity(Intent.createChooser(i, Ui.tr("Invite with…")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {
            android.widget.Toast.makeText(ctx, Ui.tr("No app here can send it: scan the QR code with your phone."), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** The invite to show: what it's for, the message and the link. */
    data class Pending(val title: String, val text: String, val link: String, val code: String? = null)
    var showing by mutableStateOf<Pending?>(null)
}

@Composable
fun InviteDialog() {
    val p = Invite.showing ?: return
    val ctx = LocalContext.current
    val apps = remember { Invite.installed(ctx) }
    val full = p.text + "\n" + p.link
    AlertDialog(
        onDismissRequest = { Invite.showing = null },
        title = { Text(p.title) },
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                    Image(remember(p.link) { SetupServer.qr(p.link, 360) }, null, Modifier.size(180.dp))
                    Text("Scan with a phone", style = MaterialTheme.typography.bodySmall)
                    p.code?.let { Text("Code: $it", style = MaterialTheme.typography.titleMedium, color = Color(0xFFE5A00D)) }
                }
                Column(Modifier.weight(1f).heightIn(max = 320.dp).verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                    Text(p.text, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    apps.forEach { a ->
                        TextButton(onClick = { Invite.send(ctx, full, a.pkg) }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) { Text("Send with ${a.name}") }
                    }
                    TextButton(onClick = { Invite.send(ctx, full, null) }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) { Text("More apps…") }
                    TextButton(onClick = {
                        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("TV Hub invite", full))
                        android.widget.Toast.makeText(ctx, Ui.tr("Copied"), android.widget.Toast.LENGTH_SHORT).show()
                    }, modifier = Modifier.fillMaxWidth().focusRing(ButtonShape)) { Text("Copy link") }
                }
            }
        },
        confirmButton = { Button(onClick = { Invite.showing = null }, modifier = Modifier.focusRing(ButtonShape)) { Text("Done") } },
    )
}

/** The same invite for screens without Compose (the game player): QR code plus a button per messaging app. */
fun Invite.dialog(a: android.app.Activity, p: Invite.Pending) {
    val full = p.text + "\n" + p.link
    val box = android.widget.LinearLayout(a).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(40, 20, 40, 10) }
    box.addView(android.widget.ImageView(a).apply {
        val m = com.google.zxing.qrcode.QRCodeWriter().encode(p.link, com.google.zxing.BarcodeFormat.QR_CODE, 420, 420)
        val bmp = android.graphics.Bitmap.createBitmap(420, 420, android.graphics.Bitmap.Config.ARGB_8888)
        for (y in 0 until 420) for (x in 0 until 420) bmp.setPixel(x, y, if (m.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
        setImageBitmap(bmp)
    })
    box.addView(android.widget.TextView(a).apply { text = p.text + (p.code?.let { "\nCode: $it" } ?: ""); textSize = 14f })
    (installed(a).map { it.name to it.pkg } + listOf("More apps…" to null)).forEach { (n, pkg) ->
        box.addView(android.widget.Button(a).apply { text = if (pkg == null) n else "Send with $n"; isAllCaps = false; setOnClickListener { send(a, full, pkg) } })
    }
    android.app.AlertDialog.Builder(a).setTitle(p.title).setView(android.widget.ScrollView(a).apply { addView(box) }).setPositiveButton("Done", null).show()
}
