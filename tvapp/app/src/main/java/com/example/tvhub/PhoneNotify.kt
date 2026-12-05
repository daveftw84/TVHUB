package com.example.tvhub

import android.app.Notification
import android.content.Context
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Your phone's notifications on the TV: messages and calls from the apps you pick pop up in the TV's corner (Alerts),
 * sent over your Wi-Fi to the TV running TV Hub (the one you cast to last, else the first one found). The phone needs
 * TV Hub's notification access (the same one Music uses). Only the app and who it's from show, unless you turn on the
 * message text: other people may be watching the TV.
 */
object PhoneNotify {
    const val ON = "notify_tv"          // phone: send my notifications to the TV
    const val TEXT = "notify_tv_text"   // phone: include the message text
    const val APPS = "notify_tv_apps"   // phone: which apps (package names); empty = the usual messaging apps
    const val SHOW = "notify_show"      // TV: show notifications from phones

    /** Apps offered, in order. Messaging and calls first. */
    val apps = listOf(
        "com.whatsapp" to "WhatsApp", "com.google.android.apps.messaging" to "Messages", "com.samsung.android.messaging" to "Samsung Messages",
        "com.google.android.dialer" to "Phone calls", "com.samsung.android.dialer" to "Phone calls (Samsung)", "com.android.server.telecom" to "Phone calls (other)",
        "com.facebook.orca" to "Messenger", "org.telegram.messenger" to "Telegram", "org.thoughtcrime.securesms" to "Signal",
        "com.instagram.android" to "Instagram", "com.snapchat.android" to "Snapchat", "com.discord" to "Discord",
        "com.google.android.apps.tachyon" to "Google Meet", "us.zoom.videomeetings" to "Zoom", "com.microsoft.teams" to "Microsoft Teams",
        "com.viber.voip" to "Viber", "jp.naver.line.android" to "LINE", "com.google.android.gm" to "Gmail",
    )
    private val usual = setOf("com.whatsapp", "com.google.android.apps.messaging", "com.samsung.android.messaging", "com.google.android.dialer",
        "com.samsung.android.dialer", "com.android.server.telecom", "com.facebook.orca", "org.telegram.messenger", "org.thoughtcrime.securesms")

    fun chosen(): Set<String> = Opt.set(APPS).ifEmpty { usual }
    fun toggle(pkg: String) { val c = chosen(); Opt.set(APPS, if (pkg in c) c - pkg else c + pkg) }

    private val worker = Executors.newSingleThreadExecutor()
    private val recent = HashMap<String, Long>()
    @Volatile private var tvBase: String? = null
    @Volatile private var lastSearch = 0L

    /** Phone side: the notification listener (MediaListener) calls this for every notification posted. */
    fun posted(ctx: Context, sbn: StatusBarNotification) {
        Opt.init(ctx)
        if (!Opt.bool(ON, false) || sbn.packageName == ctx.packageName || sbn.packageName !in chosen()) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val call = n.category == Notification.CATEGORY_CALL
        if (sbn.isOngoing && !call) return
        val extras = n.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        if (title.isEmpty()) return
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        // Apps re-post the same notification as it updates: once every 20 seconds per conversation is plenty.
        val key = sbn.packageName + "|" + title
        val now = System.currentTimeMillis()
        synchronized(recent) {
            if (now - (recent[key] ?: 0L) < 20_000L) return
            recent[key] = now
            if (recent.size > 200) recent.entries.removeAll { now - it.value > 60_000L }
        }
        val app = apps.firstOrNull { it.first == sbn.packageName }?.second
            ?: runCatching { ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault("Phone")
        val body = JSONObject().put("app", app).put("title", title).put("call", call)
            .put("text", if (Opt.bool(TEXT, false) && !call) text.take(300) else "")
        worker.execute { send(ctx.applicationContext, body) }
    }

    private fun send(ctx: Context, body: JSONObject) {
        val base = tvBase ?: CastSend.savedAddress(ctx)
        if (base != null && runCatching { CastSend.post("$base/notify", body, 2500) }.isSuccess) { tvBase = base; return }
        tvBase = null
        // Look for the TV at most every 2 minutes (it takes a few seconds).
        val now = System.currentTimeMillis()
        if (now - lastSearch < 120_000L) return
        lastSearch = now
        val tv = runCatching { CastSend.discover(ctx).firstOrNull { it.kind == "tvhub" } }.getOrNull() ?: return
        if (runCatching { CastSend.post("${tv.base}/notify", body, 2500) }.isSuccess) tvBase = tv.base
    }

    /** TV side: CastHub got one from a phone on this Wi-Fi. Runs on the main thread. Kids' profiles only get calls. */
    fun show(o: JSONObject) {
        if (!Opt.bool(SHOW, true)) return
        val app = o.optString("app", "Phone")
        val title = o.optString("title").take(80)
        val text = o.optString("text")
        if (o.optBoolean("call")) Alerts.post("📞", "$title is calling", app, 20)
        else if (!Profiles.kids) Alerts.post("💬", "$app · $title", text.ifEmpty { Ui.tr("New message on your phone") }, if (text.isEmpty()) 6 else 10)
    }
}
