package com.example.tvhub

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.NotificationCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Ring doorbell: your Windows PC hub signs in to Ring and tells every paired TV Hub when someone rings. This TV or phone
 * then pauses everything playing (TV Hub's players, and other apps through audio focus), shows the camera live on top
 * of whatever app is open, and resumes when it's closed.
 */
object RingDoor {
    const val KEY = "ring_on"
    const val MOTION = "ring_motion"
    const val AUTO_CLOSE = "ring_auto_close"
    const val RESUME = "ring_resume"
    const val STYLE = "ring_style"
    private const val CHANNEL = "doorbell"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    var hubStatus by mutableStateOf<String?>(null)   // "on", "off", "error"... from the PC hub

    // Every player TV Hub makes registers here, so a ring can pause exactly what was playing and resume it after.
    private val players = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Player, Boolean>())
    private val paused = ArrayList<Player>()
    fun track(p: Player) { synchronized(players) { players += p } }
    /** Whether any TV Hub player is playing or about to (main thread). */
    fun anyPlaying(): Boolean = synchronized(players) { players.toList() }.any { runCatching { it.isPlaying || (it.playWhenReady && it.playbackState == Player.STATE_BUFFERING) }.getOrDefault(false) }
    /** Pauses every TV Hub player, with nothing resumed later (Kid Mode bedtime). Main thread. */
    fun pauseTracked() { synchronized(players) { players.toList() }.forEach { runCatching { if (it.playWhenReady) it.pause() } } }

    // Leaving the app (Home, another app, screen off) pauses the videos; coming back carries on.
    // Music and casting keep going, and so does picture-in-picture (the screen isn't stopped then).
    private val keepGoing = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Player, Boolean>())
    private val bgPaused = ArrayList<Player>()
    private var started = 0
    /** A player that should keep playing while TV Hub is in the background. */
    fun backgroundOk(p: Player) { synchronized(players) { keepGoing += p } }
    /** Call from each video screen's onStart (main thread). */
    fun screenStarted() {
        if (started++ > 0) return
        val again = bgPaused.toList(); bgPaused.clear()
        again.forEach { runCatching { it.play() } }
    }
    /** Call from each video screen's onStop (main thread). */
    fun screenStopped(a: android.app.Activity) {
        started = (started - 1).coerceAtLeast(0)
        if (started > 0 || a.isChangingConfigurations) return
        val all = synchronized(players) { players.filter { it !in keepGoing } }
        for (p in all) runCatching { if (p.playWhenReady) { p.pause(); bgPaused += p } }
    }
    private var focus: AudioFocusRequest? = null

    fun start(ctx: Context) {
        if (job?.isActive == true) return
        val app = ctx.applicationContext
        job = scope.launch {
            var after = 0L
            var primed = false   // separate from the cursor: with no rings yet the cursor is 0, and the first real ring was skipped
            while (isActive) {
                val base = PcHub.base
                if (!PcHub.paired || base == null || !Opt.bool(KEY, true)) { delay(30_000); after = 0; primed = false; continue }
                try {
                    val req = Request.Builder().url("$base/ring/events?after=$after&wait=25").header("X-TVHub-Token", PcHub.token).build()
                    val o = Net.client(40).newCall(req).execute().use { r -> if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}"); JSONObject(r.body!!.string()) }
                    hubStatus = o.optString("status")
                    val latest = o.optLong("latest", after)
                    if (!primed) { primed = true; after = latest; continue }   // only rings from now on
                    after = latest
                    val evs = o.optJSONArray("events")
                    val ev = evs?.optJSONObject(evs.length() - 1) ?: continue
                    if (ev.optString("kind") == "motion" && !Opt.bool(MOTION, false)) continue
                    withContext(Dispatchers.Main) { ring(app, ev.optString("cameraId"), ev.optString("camera"), ev.optString("kind")) }
                } catch (e: CancellationException) { throw e
                } catch (_: Exception) { delay(8_000) }
            }
        }
    }

    /** Someone rang: pause everything, then show the camera over whatever is on screen. */
    fun ring(ctx: Context, cameraId: String, camera: String, kind: String) {
        // "Corner pop-up": a small live picture over what you're watching, nothing pauses (only while TV Hub is open).
        if (AppVisible.foreground && Opt.str(STYLE, "full") == "corner") {
            Alerts.post(if (kind == "motion") "👀" else "🔔", if (kind == "motion") "Motion at $camera" else "Someone's at $camera",
                camera, seconds = Opt.int(AUTO_CLOSE, 90).coerceAtMost(60)) { snapUrl(cameraId) }
            return
        }
        pauseAll(ctx)
        val i = Intent(ctx, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("cam", cameraId).putExtra("name", camera).putExtra("kind", kind)
        // Works when TV Hub is open, is the home screen, or may draw over other apps; otherwise a full-screen alert.
        val canStart = AppVisible.foreground || Build.VERSION.SDK_INT < 29 || android.provider.Settings.canDrawOverlays(ctx)
        if (canStart) runCatching { ctx.startActivity(i); return }
        notify(ctx, i, camera, kind)
    }

    private fun notify(ctx: Context, i: Intent, camera: String, kind: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Doorbell", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(ctx, 7, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (kind == "motion") "Motion at $camera" else "Someone's at $camera")
            .setContentText("Tap to see the camera").setPriority(NotificationCompat.PRIORITY_MAX).setCategory(NotificationCompat.CATEGORY_CALL)
            .setFullScreenIntent(pi, true).setContentIntent(pi).setAutoCancel(true).setTimeoutAfter(120_000).build()
        runCatching { nm.notify(7, n) }
    }

    private fun pauseAll(ctx: Context) {
        synchronized(players) {
            for (p in players.toList()) if (p.isPlaying || (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING)) { p.pause(); if (p !in paused) paused += p }
        }
        // Other apps (Netflix, YouTube, Spotify...) pause when we take the sound for a moment.
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26 && focus == null) {
            focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setOnAudioFocusChangeListener { }.build()
            am.requestAudioFocus(focus!!)
        }
    }

    /** The camera was closed: give the sound back (other apps resume) and restart what TV Hub was playing. */
    fun closed(ctx: Context) {
        val am = ctx.getSystemService(AudioManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) focus?.let { am?.abandonAudioFocusRequest(it) }
        focus = null
        val again = synchronized(players) { paused.toList().also { paused.clear() } }
        if (Opt.bool(RESUME, true)) again.forEach { runCatching { it.play() } }
    }

    /** Settings > Doorbell > Test: asks the PC to pretend someone rang. */
    suspend fun test(): String = withContext(Dispatchers.IO) {
        val base = PcHub.base ?: return@withContext "Pair with TV Hub for Windows first (Settings › PC hub)."
        runCatching {
            val req = Request.Builder().url("$base/ring/test").header("X-TVHub-Token", PcHub.token)
                .post(ByteArray(0).toRequestBody(null)).build()
            Net.client(15).newCall(req).execute().use { r -> val o = JSONObject(r.body?.string().orEmpty()); if (r.isSuccessful) "Ringing ${o.optString("camera")}…" else o.optString("error", "HTTP ${r.code}") }
        }.getOrElse { "Couldn't reach the PC: ${it.message}" }
    }

    fun liveUrl(cam: String) = "${PcHub.base}/ring/s/${PcHub.token}/$cam/stream.m3u8"
    fun snapUrl(cam: String) = "${PcHub.base}/ring/s/${PcHub.token}/$cam/snapshot.jpg"
}

/** Whether a TV Hub screen is showing (set by MainActivity), so a ring can open the camera straight away. */
object AppVisible {
    @Volatile var foreground = false
    /** Waits while TV Hub is in the background: screen loops (scores, now playing) don't keep fetching behind other apps. */
    suspend fun await() { while (!foreground) kotlinx.coroutines.delay(5_000) }
}

/** The camera on top of everything: live video (a snapshot until it starts), who's there, and Close. */
class RingActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Opt.init(this)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        show(intent)
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); show(intent) }
    private fun show(i: Intent) {
        val cam = i.getStringExtra("cam").orEmpty(); val name = i.getStringExtra("name") ?: "the door"; val kind = i.getStringExtra("kind").orEmpty()
        setContent { RingScreen(cam, name, kind) { finish() } }
    }
    // Left with Home or another app: close the camera, so the sound comes back and what was playing resumes.
    // (Not in its first seconds: opening over the lock screen can stop and restart it once.)
    private var shownAt = 0L
    override fun onResume() { super.onResume(); if (shownAt == 0L) shownAt = System.currentTimeMillis() }
    override fun onStop() { super.onStop(); if (!isChangingConfigurations && !isFinishing && shownAt > 0 && System.currentTimeMillis() - shownAt > 3_000) finish() }
    override fun onDestroy() { super.onDestroy(); if (isFinishing) RingDoor.closed(this) }
}

@Composable
private fun RingScreen(cam: String, name: String, kind: String, onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    BackHandler(onBack = onClose)
    var live by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    var left by remember { mutableIntStateOf(Opt.int(RingDoor.AUTO_CLOSE, 90)) }
    var keep by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(true) }
    // One player per camera: a second ring from another camera gets a fresh one (the old one is released with its effect).
    val player = remember(cam) {
        ExoPlayer.Builder(ctx).setMediaSourceFactory(Net.mediaSources(ctx)).build().apply { volume = if (muted) 0f else 1f; playWhenReady = true }
    }
    DisposableEffect(player) {
        live = false
        var gone = false
        val retry = android.os.Handler(android.os.Looper.getMainLooper())
        fun load() { if (gone) return; player.setMediaItem(MediaItem.fromUri(RingDoor.liveUrl(cam))); player.prepare() }
        // The first seconds of the stream are still being made on the PC: keep trying until it plays.
        val l = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { player.stop(); retry.postDelayed({ load() }, 1500) }
            override fun onIsPlayingChanged(isPlaying: Boolean) { if (isPlaying) live = true }
        }
        player.addListener(l); load()
        onDispose { gone = true; retry.removeCallbacksAndMessages(null); player.removeListener(l); player.release() }
    }
    LaunchedEffect(live) { while (!live) { delay(4000); tick++ } }
    LaunchedEffect(keep) { while (!keep && left > 0) { delay(1000); left-- }; if (!keep && left <= 0) onClose() }
    val close = remember { FocusRequester() }
    LaunchedEffect(Unit) { delay(300); runCatching { close.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (!live) AsyncImage(model = RingDoor.snapUrl(cam) + "?$tick", contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        AndroidView({ PlayerView(it).apply { useController = false; this.player = player } }, Modifier.fillMaxSize().graphicsLayer { alpha = if (live) 1f else 0f })
        Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xCC000000), Color.Transparent))).padding(20.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val swing = rememberInfiniteTransition(label = "bell")
            val a by swing.animateFloat(-18f, 18f, infiniteRepeatable(tween(250), RepeatMode.Reverse), label = "a")
            Text(if (kind == "motion") "📷" else "🔔", fontSize = 40.sp, modifier = Modifier.graphicsLayer { rotationZ = if (live) 0f else a })
            Column(Modifier.padding(start = 14.dp)) {
                Text(if (kind == "motion") "Motion at $name" else "Someone's at $name", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text(if (live) "● Live" else "Connecting to the camera…", color = if (live) Color(0xFFFF5252) else Color(0xCCFFFFFF))
            }
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC000000)))).padding(20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End)) {
            OutlinedButton(onClick = { muted = !muted; player.volume = if (muted) 0f else 1f }, modifier = Modifier.focusRing(ButtonShape)) { Text(if (muted) "🔊 Sound" else "🔇 Mute", color = Color.White) }
            OutlinedButton(onClick = { keep = true }, enabled = !keep, modifier = Modifier.focusRing(ButtonShape)) {
                Text(if (keep) "Kept open" else if (left <= 15) "Keep open ($left)" else "Keep open", color = Color.White) }
            Button(onClick = onClose, modifier = Modifier.focusRequester(close).focusRing(ButtonShape)) { Text("Close") }
        }
    }
}
