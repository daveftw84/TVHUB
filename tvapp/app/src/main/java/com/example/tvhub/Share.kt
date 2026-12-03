package com.example.tvhub

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Share play, like a console's "game share": one tap makes a private link; whoever opens it (QR code, text message,
 * any messenger) plays or watches in a web browser with nothing to install. The picture and the guests' buttons go
 * through TV Hub's lobby server. Games on TV Hub's own player can be played by guests; anything else on the screen
 * (an Android game, a native port, a video) can be shared to watch. Sound is optional: Android asks once per share.
 */
object ScreenShare {
    /** Is TV Hub capturing sound and/or the whole screen right now? */
    var capturing by mutableStateOf(false)
    var sound by mutableStateOf(false)
    var wholeScreen by mutableStateOf(false)
    /** The share panel (main app). */
    var panel by mutableStateOf(false)
    var problem by mutableStateOf<String?>(null)

    fun consentIntent(ctx: Context): Intent =
        (ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).createScreenCaptureIntent()

    fun hasMic(ctx: Context) = ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val soundSupported get() = Build.VERSION.SDK_INT >= 29

    /** After Android's "start sharing?" prompt was accepted: starts capturing ([screen] = the picture too). */
    fun begin(ctx: Context, resultCode: Int, data: Intent, screen: Boolean, withSound: Boolean) {
        val i = Intent(ctx, ShareService::class.java).putExtra("code", resultCode).putExtra("data", data)
            .putExtra("screen", screen).putExtra("sound", withSound && soundSupported && hasMic(ctx))
        ContextCompat.startForegroundService(ctx, i)
    }

    fun stopCapture(ctx: Context) { ctx.stopService(Intent(ctx, ShareService::class.java)) }

    /** Ends the share: the room and any capture. */
    fun stop(ctx: Context) { AppShare.stop(); stopCapture(ctx); OnlineRooms.close(); if (wholeScreen) GameShare.stop(); wholeScreen = false }

    fun inviteText(link: String, what: String) = "Come play $what with me! Open this link, no app needed: $link"

    fun text(ctx: Context, link: String, what: String) {
        val sms = Intent(Intent.ACTION_SENDTO, android.net.Uri.parse("smsto:")).putExtra("sms_body", inviteText(link, what)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { ctx.startActivity(sms) } catch (_: Exception) { shareInvite(ctx, inviteText(link, what)) }
    }
    fun copy(ctx: Context, link: String) {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("TV Hub share link", link))
        android.widget.Toast.makeText(ctx, Ui.tr("Link copied"), android.widget.Toast.LENGTH_SHORT).show()
    }
}

/**
 * Sharing all of TV Hub (the Games hub, Live TV, Plex, YouTube, music, anything playing inside it): guests see the
 * whole app and, with control on, use it like a remote from their browser: arrows move, A = OK, B = Back,
 * X = play/pause, Y = menu. When a game starts, the same guests become players 2, 3, 4 (TV Hub's player takes over
 * their buttons) and go back to being remotes when it ends. Outside TV Hub (another app) they only watch.
 */
object AppShare {
    var active by mutableStateOf(false); private set
    var guestsControl by mutableStateOf(true)
    @Volatile private var resumed: Activity? = null
    private var installed = false
    private val main = Handler(android.os.Looper.getMainLooper())

    fun install(app: android.app.Application) {
        if (installed) return
        installed = true
        app.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { resumed = a; tellMode() }
            override fun onActivityPaused(a: Activity) { if (resumed === a) { resumed = null; main.postDelayed({ tellMode() }, 800) } }
            override fun onActivityCreated(a: Activity, b: android.os.Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    /** Tells guests what their buttons do now. */
    fun tellMode() {
        if (!active) return
        val a = resumed
        val mode = when { a == null -> "watch"; a is PlayerActivity -> "game"; !guestsControl -> "watch"; else -> "menu" }
        val what = when (a) { null -> "Another app"; is PlayerActivity -> a.gameTitle; else -> "TV Hub" }
        OnlineRooms.sendText(org.json.JSONObject().put("type", "mode").put("mode", mode).put("what", what).toString())
    }

    /** Guests' buttons on TV Hub's menus and videos. */
    val menuSink: (Int, String, Boolean) -> Unit = { _, key, down ->
        val a = resumed
        if (a != null && guestsControl && a !is PlayerActivity) {
            val code = when (key) {
                "up" -> android.view.KeyEvent.KEYCODE_DPAD_UP; "down" -> android.view.KeyEvent.KEYCODE_DPAD_DOWN
                "left" -> android.view.KeyEvent.KEYCODE_DPAD_LEFT; "right" -> android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                "a", "start" -> android.view.KeyEvent.KEYCODE_DPAD_CENTER; "b", "select" -> android.view.KeyEvent.KEYCODE_BACK
                "x" -> android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE; "y" -> android.view.KeyEvent.KEYCODE_MENU
                "l" -> android.view.KeyEvent.KEYCODE_MEDIA_REWIND; "r" -> android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                else -> 0
            }
            if (code != 0) a.runOnUiThread {
                runCatching { a.dispatchKeyEvent(android.view.KeyEvent(if (down) android.view.KeyEvent.ACTION_DOWN else android.view.KeyEvent.ACTION_UP, code)) }
            }
        }
    }

    /** Starts sharing TV Hub (after Android's "start sharing?" was accepted). */
    fun start(ctx: Context, resultCode: Int, data: Intent, control: Boolean, withSound: Boolean) {
        guestsControl = control
        OnlineRooms.open(ctx, CastHub.deviceName + "'s TV Hub", "Share play", "", 1, private = true)
        active = true
        if (GameRoom.sink == null) GameRoom.sink = menuSink
        ScreenShare.begin(ctx, resultCode, data, screen = true, withSound = withSound)
        main.postDelayed({ tellMode() }, 1500)
    }

    fun stop() {
        active = false
        if (GameRoom.sink === menuSink) GameRoom.sink = null
    }
}

/** Captures the screen and/or sound while sharing (Android requires a foreground service with a notification). */
class ShareService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    @Volatile private var recording = false
    private var audioThread: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("share", "Sharing", NotificationManager.IMPORTANCE_LOW))
        val open = android.app.PendingIntent.getActivity(this, 7, packageManager.getLaunchIntentForPackage(packageName), android.app.PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "share") else @Suppress("DEPRECATION") Notification.Builder(this))
            .setSmallIcon(android.R.drawable.ic_menu_share).setContentTitle("TV Hub is sharing").setContentText("Guests see your screen" + if (intent.getBooleanExtra("sound", false)) " and hear the sound" else "")
            .setContentIntent(open).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(41, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(41, n)
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            @Suppress("DEPRECATION")
            val data: Intent = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra("data", Intent::class.java) else intent.getParcelableExtra("data")) ?: throw Exception("No permission")
            val p = mpm.getMediaProjection(intent.getIntExtra("code", 0), data) ?: throw Exception("Android didn't allow sharing")
            projection = p
            p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, Handler(mainLooper))
            if (intent.getBooleanExtra("screen", false)) startScreen(p)
            if (intent.getBooleanExtra("sound", false)) startSound(p)
            ScreenShare.capturing = true; ScreenShare.problem = null
        } catch (e: Exception) {
            ScreenShare.problem = "Couldn't start sharing: ${e.message}"
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** The whole screen, about 640 pixels wide, ~15 pictures a second. */
    private fun startScreen(p: MediaProjection) {
        val dm = resources.displayMetrics
        val w = 640; val h = (w * dm.heightPixels / dm.widthPixels.toFloat()).toInt() / 2 * 2
        val t = HandlerThread("share-screen").also { it.start() }; thread = t
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2); reader = r
        var last = 0L
        r.setOnImageAvailableListener({ ir ->
            val img = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - last >= 66 && GameShare.online) {
                    last = now
                    val plane = img.planes[0]
                    val rowPx = plane.rowStride / plane.pixelStride
                    val full = Bitmap.createBitmap(rowPx, h, Bitmap.Config.ARGB_8888)
                    full.copyPixelsFromBuffer(plane.buffer)
                    GameShare.offer(if (rowPx == w) full else Bitmap.createBitmap(full, 0, 0, w, h))
                }
            } finally { img.close() }
        }, Handler(t.looper))
        display = p.createVirtualDisplay("tvhub-share", w, h, dm.densityDpi / 2, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null)
        ScreenShare.wholeScreen = true
    }

    /**
     * The sound everything on the device is playing (games, videos; not calls or the mic), as 24 kHz stereo 16-bit
     * PCM in 40 ms packets: 'A', sample rate (4 bytes LE), channels (1 byte), samples.
     */
    private fun startSound(p: MediaProjection) {
        if (Build.VERSION.SDK_INT < 29) return
        val rate = 24000; val ch = 2
        val cfg = AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = try {
            @Suppress("MissingPermission")
            AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(minBuf, rate * ch * 2 / 5)).setAudioPlaybackCaptureConfig(cfg).build()
        } catch (e: Exception) { ScreenShare.problem = "Sound can't be shared on this device (${e.message})."; return }
        recording = true; ScreenShare.sound = true
        audioThread = Thread {
            val frames = rate / 25   // 40 ms
            val pcm = ByteArray(frames * ch * 2)
            try {
                rec.startRecording()
                while (recording) {
                    var got = 0
                    while (got < pcm.size && recording) { val n = rec.read(pcm, got, pcm.size - got); if (n <= 0) break; got += n }
                    if (got <= 0) continue
                    val pkt = ByteBuffer.allocate(6 + got).order(ByteOrder.LITTLE_ENDIAN)
                    pkt.put(0x41.toByte()).putInt(rate).put(ch.toByte()).put(pcm, 0, got)
                    OnlineRooms.sendAudio(pkt.array())
                }
            } catch (_: Exception) {
            } finally { runCatching { rec.stop() }; rec.release() }
        }.also { it.isDaemon = true; it.start() }
    }

    override fun onDestroy() {
        recording = false
        runCatching { display?.release() }; runCatching { reader?.close() }; thread?.quitSafely()
        runCatching { projection?.stop() }
        ScreenShare.capturing = false; ScreenShare.sound = false
        if (ScreenShare.wholeScreen) { ScreenShare.wholeScreen = false; GameShare.stop() }
        super.onDestroy()
    }
}

/**
 * The "Share my screen" panel in the app: one tap makes the link and asks Android for the screen (and sound).
 * Guests watch in a browser; for games they can play, start the game in TV Hub and use its menu's 📲 Share instead.
 */
@Composable
fun ShareScreenPanel() {
    if (!ScreenShare.panel) return
    val ctx = LocalContext.current
    var withSound by remember { mutableStateOf(ScreenShare.soundSupported) }
    var control by remember { mutableStateOf(true) }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) AppShare.start(ctx, r.resultCode, data, control, withSound)
        else ScreenShare.problem = "Sharing needs Android's permission to capture the screen."
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) withSound = false
        runCatching { consent.launch(ScreenShare.consentIntent(ctx)) }.onFailure { ScreenShare.problem = "This device can't share its screen (${it.message})." }
    }
    val sharing = OnlineRooms.hostedId != null && AppShare.active
    AlertDialog(onDismissRequest = { ScreenShare.panel = false },
        title = { Text("📲 Share TV Hub") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!sharing) {
                    Text("Anyone you send the link to sees TV Hub live in their web browser, with the sound: no app, no account. Games, Live TV, Plex, " +
                        "YouTube, everything playing inside. Start a game and they become players 2, 3, 4 on the same link. Other apps can be watched, not controlled.",
                        style = MaterialTheme.typography.bodySmall)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(control, { control = it }, modifier = Modifier.focusRing(ButtonShape)); Spacer(Modifier.width(8.dp))
                        Text("Guests can use it too (their arrows, OK and Back work TV Hub's menus and videos)", style = MaterialTheme.typography.bodySmall)
                    }
                    if (ScreenShare.soundSupported) Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(withSound, { withSound = it }, modifier = Modifier.focusRing(ButtonShape)); Spacer(Modifier.width(8.dp))
                        Text("Share the sound too (Android will ask to allow recording audio; the microphone isn't used)", style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    ShareLinkBox(OnlineRooms.hostedUrl, "on my TV Hub")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Switch(AppShare.guestsControl, { AppShare.guestsControl = it; AppShare.tellMode() }, modifier = Modifier.focusRing(ButtonShape)); Spacer(Modifier.width(8.dp))
                        Text(if (AppShare.guestsControl) "Guests can use the menus" else "Guests watch (they still play in games)", style = MaterialTheme.typography.bodySmall)
                    }
                }
                OnlineRooms.status?.let { Text(Ui.tr(it), color = Color(0xFF80CBC4), style = MaterialTheme.typography.bodySmall) }
                ScreenShare.problem?.let { Text(Ui.tr(it), color = Color(0xFFFFB74D), style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            if (!sharing) Button(onClick = {
                ScreenShare.problem = null
                if (withSound && !ScreenShare.hasMic(ctx)) mic.launch(Manifest.permission.RECORD_AUDIO)
                else runCatching { consent.launch(ScreenShare.consentIntent(ctx)) }.onFailure { ScreenShare.problem = "This device can't share its screen (${it.message})." }
            }, modifier = Modifier.focusRing(ButtonShape)) { Text("Start sharing") }
            else Button(onClick = { ScreenShare.stop(ctx) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Stop sharing") }
        },
        dismissButton = { TextButton(onClick = { ScreenShare.panel = false }, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") } })
}

/** QR code + text / share / copy for a share link, and who's there. */
@Composable
fun ShareLinkBox(link: String?, what: String) {
    val ctx = LocalContext.current
    if (link == null) { Text("Making your link…"); return }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val qr = remember(link) { SetupServer.qr(link, 360) }
        Image(qr, "QR code", Modifier.size(170.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Scan, or send the link:", style = MaterialTheme.typography.bodySmall)
            Button(onClick = { ScreenShare.text(ctx, link, what) }, modifier = Modifier.focusRing(ButtonShape)) { Text("💬 Text message") }
            OutlinedButton(onClick = { shareInvite(ctx, ScreenShare.inviteText(link, what)) }, modifier = Modifier.focusRing(ButtonShape)) { Text("📨 WhatsApp, Discord…") }
            TextButton(onClick = { ScreenShare.copy(ctx, link) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Copy link") }
        }
    }
    val g = OnlineRooms.guests.values
    Text(if (g.isEmpty()) "Waiting for someone to open the link…" else g.joinToString(" · ") { (n, p) -> if (p < 0) "👀 $n" else "🎮 $n (P${p + 1})" },
        style = MaterialTheme.typography.bodySmall)
}
