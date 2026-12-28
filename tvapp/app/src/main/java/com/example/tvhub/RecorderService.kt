package com.example.tvhub

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** UI-facing recording state and helpers. `active` maps stream URL to channel name. */
object Recorder {
    var active by mutableStateOf<Map<String, String>>(emptyMap())
    /** What a running recording is doing when it isn't simply receiving ("Connection lost, trying again…"), by stream URL. */
    var status by mutableStateOf<Map<String, String>>(emptyMap())
    /** Goes up when a recording ends, so lists read [infos] again. */
    var version by mutableStateOf(0)

    fun start(ctx: Context, url: String, name: String, endMs: Long) {
        val i = Intent(ctx, RecorderService::class.java)
            .setAction(RecorderService.ACTION_START)
            .putExtra(RecorderService.EXTRA_URL, url)
            .putExtra(RecorderService.EXTRA_NAME, name)
            .putExtra(RecorderService.EXTRA_END, endMs)
        ContextCompat.startForegroundService(ctx, i)
    }

    fun stop(ctx: Context, url: String) {
        ctx.startService(
            Intent(ctx, RecorderService::class.java)
                .setAction(RecorderService.ACTION_STOP)
                .putExtra(RecorderService.EXTRA_URL, url)
        )
    }

    fun dir(ctx: Context): File = ctx.getExternalFilesDir("recordings") ?: ctx.filesDir

    /** App start: goes on with recordings that were cut short because Android closed the app. */
    fun resume(ctx: Context) {
        val now = System.currentTimeMillis()
        if (jobs(ctx).none { it.optLong("end") > now + 5_000 && it.optString("url") !in active }) return
        runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, RecorderService::class.java).setAction(RecorderService.ACTION_RESUME)) }
    }

    /** How a recording went, when something was wrong with it. [file] may not exist (nothing was received at all). */
    class Info(val file: String, val name: String, val note: String, val at: Long)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("tvhub_recordings", Context.MODE_PRIVATE)
    fun infos(ctx: Context): Map<String, Info> {
        val o = runCatching { JSONObject(prefs(ctx).getString("info", "{}")!!) }.getOrDefault(JSONObject())
        return o.keys().asSequence().mapNotNull { k -> o.optJSONObject(k)?.let { k to Info(k, it.optString("name"), it.optString("note"), it.optLong("at")) } }.toMap()
    }
    @Synchronized fun setInfo(ctx: Context, file: String, name: String, note: String?) {
        val o = runCatching { JSONObject(prefs(ctx).getString("info", "{}")!!) }.getOrDefault(JSONObject())
        if (note == null) o.remove(file) else o.put(file, JSONObject().put("name", name).put("note", note).put("at", System.currentTimeMillis()))
        prefs(ctx).edit().putString("info", o.toString()).apply()
    }

    /** Recordings that are running, kept on the device so they survive the app being closed. */
    internal fun jobs(ctx: Context): List<JSONObject> {
        val a = runCatching { JSONArray(prefs(ctx).getString("running", "[]")) }.getOrDefault(JSONArray())
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }
    @Synchronized internal fun saveJob(ctx: Context, url: String, job: JSONObject?) {
        val a = JSONArray(jobs(ctx).filter { it.optString("url") != url })
        if (job != null) a.put(job)
        prefs(ctx).edit().putString("running", a.toString()).commit()
    }

    fun length(ms: Long): String {
        val s = (ms + 500) / 1000
        return if (s < 90) Ui.tr("{0} seconds", s) else Ui.tr("{0} minutes", (s + 30) / 60)
    }
}

/**
 * Saves a channel to disk until the end time: raw streams and HLS playlists. A dropped connection is picked up again where
 * it was (LiveCopy), and when something is missing in the end, the notification and the Recordings page say so.
 */
class RecorderService : Service() {
    private class Job(val stop: AtomicBoolean) { @Volatile var copy: LiveCopy? = null }
    private val running = ConcurrentHashMap<String, Job>()
    private val main = Handler(Looper.getMainLooper())
    private var wake: android.os.PowerManager.WakeLock? = null
    private var wifi: android.net.wifi.WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Opt.init(this); Ui.ensure(this)
        when (intent?.action) {
            ACTION_START -> {
                goForeground()
                val url = intent.getStringExtra(EXTRA_URL)
                if (url != null) start(url, intent.getStringExtra(EXTRA_NAME) ?: "Channel",
                    intent.getLongExtra(EXTRA_END, System.currentTimeMillis() + 3_600_000L), null, 0)
            }
            ACTION_STOP -> intent.getStringExtra(EXTRA_URL)?.let { u -> Recorder.saveJob(this, u, null); running[u]?.let { it.stop.set(true); it.copy?.cancel() } }
            // Android closed the app in the middle of a recording and started it again (no intent), or the app was opened again.
            else -> {
                if (runCatching { goForeground() }.isFailure) { stopSelf(); return START_NOT_STICKY }
                val now = System.currentTimeMillis()
                Recorder.jobs(this).forEach { j ->
                    val url = j.optString("url")
                    if (j.optLong("end") > now + 5_000) start(url, j.optString("name", "Channel"), j.optLong("end"), j.optString("file").ifEmpty { null }, j.optLong("lost"))
                    else if (!running.containsKey(url)) Recorder.saveJob(this, url, null)
                }
            }
        }
        if (running.isEmpty()) stopSelf()
        return START_STICKY
    }

    override fun onDestroy() {
        running.values.forEach { it.stop.set(true); it.copy?.cancel() }
        awake(false)
        super.onDestroy()
    }

    private fun start(url: String, name: String, endMs: Long, file: String?, lostBefore: Long) {
        if (running.containsKey(url)) return
        val job = Job(AtomicBoolean(false))
        running[url] = job
        awake(true)
        Recorder.active = Recorder.active + (url to name)
        Thread({
            runCatching { record(url, name, endMs, job, file, lostBefore) }
            running.remove(url)
            main.post {
                Recorder.active = Recorder.active - url; Recorder.status = Recorder.status - url; Recorder.version++
                if (running.isEmpty()) { awake(false); stopSelf() }
            }
        }, "recorder").start()
    }

    /** The device (and its Wi-Fi) stays awake while recording: a box going to sleep used to end it. */
    @Suppress("DEPRECATION")
    private fun awake(on: Boolean) = runCatching {
        if (on && wake == null) {
            wake = (getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "tvhub:recording").apply { setReferenceCounted(false); acquire(12 * 3_600_000L) }
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager)
                .createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "tvhub:recording").apply { setReferenceCounted(false); acquire() }
        } else if (!on) { wake?.release(); wake = null; wifi?.release(); wifi = null }
    }

    /** The file is made when the first bytes come (only then it's known what kind it is). */
    private inner class FileSink(val base: String, existing: File?) : LiveCopy.Sink {
        var file: File? = existing
        private var out: java.io.FileOutputStream? = null
        private var since = Long.MAX_VALUE / 2
        private var noRoom = false
        var onFile: (File) -> Unit = {}
        override fun kind(ext: String) {
            if (file != null) return
            val dir = Recorder.dir(this@RecorderService).apply { mkdirs() }
            var f = File(dir, "$base.$ext"); var n = 2
            while (f.exists()) f = File(dir, "${base}_${n++}.$ext")
            file = f; onFile(f)
        }
        override fun write(b: ByteArray, off: Int, len: Int) {
            val o = out ?: java.io.FileOutputStream(file!!, true).also { out = it }
            o.write(b, off, len); since += len
        }
        /** Stops before the device is completely full (Android and other apps need some). Looked at every 8 MB. */
        override fun full(): Boolean {
            if (since > 8_000_000) { since = 0; noRoom = Recorder.dir(this@RecorderService).usableSpace in 1 until ROOM }
            return noRoom
        }
        fun close() { runCatching { out?.close() } }
    }

    private fun record(url: String, name: String, endMs: Long, job: Job, existing: String?, lostBefore: Long) {
        val safe = name.replace(Regex("[^A-Za-z0-9 _-]"), "_").trim().ifEmpty { "recording" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
        val old = existing?.let { File(Recorder.dir(this), it) }?.takeIf { it.exists() && it.length() > 0 && it.extension == "ts" }
        var lost = lostBefore + if (old != null) (System.currentTimeMillis() - old.lastModified()).coerceAtLeast(0) else 0
        val sink = FileSink("${safe}_$stamp", old)
        fun save(file: File?) = Recorder.saveJob(this, url, JSONObject().put("url", url).put("name", name).put("end", endMs).put("file", file?.name ?: "").put("lost", lost))
        if (job.stop.get()) return
        save(old)
        sink.onFile = { save(it) }
        val copy = LiveCopy(url, Net.client(20), Opt.str("user_agent", "").ifBlank { USER_AGENT }, sink,
            keepGoing = { !job.stop.get() && System.currentTimeMillis() < endMs },
            backups = PlaylistMix.backups[url].orEmpty(),
            startedAt = old?.lastModified() ?: 0L,
            onState = { st ->
                val t = when (st) {
                    LiveCopy.State.RECEIVING -> null
                    LiveCopy.State.CONNECTING -> Ui.tr("Connecting…")
                    LiveCopy.State.RECONNECTING -> Ui.tr("Connection lost, trying again…")
                }
                main.post { Recorder.status = if (t == null) Recorder.status - url else Recorder.status + (url to t) }
            })
        job.copy = copy
        val r = try { copy.run() } finally { sink.close() }
        val stopped = job.stop.get()
        // Closed by Android, not by you: the job stays saved and goes on when the app is back.
        if (stopped && Recorder.jobs(this).any { it.optString("url") == url }) return
        Recorder.saveJob(this, url, null)
        lost += r.lostMs
        val f = sink.file
        if (f != null && f.exists() && f.length() == 0L) f.delete()
        val note = when {
            r.end == LiveCopy.End.PROTECTED -> Ui.tr("This channel is protected and can't be recorded.")
            r.end == LiveCopy.End.SPLIT_SOUND -> Ui.tr("This channel sends its sound separately and can't be recorded.")
            f == null || !f.exists() -> if (stopped) null else if (r.end == LiveCopy.End.FULL) Ui.tr("Nothing was recorded: the device is full.")
                else Ui.tr("Nothing was recorded: the channel didn't answer.") + (r.error?.takeIf { it.startsWith("HTTP") }?.let { " ($it)" } ?: "")
            r.end == LiveCopy.End.FULL -> Ui.tr("Stopped early: the device is full.")
            r.end == LiveCopy.End.DROPPED -> Ui.tr("Stopped early: the connection was lost.")
            lost > 3_000 -> Ui.tr("About {0} missing: the connection was lost.", Recorder.length(lost))
            else -> null
        } ?: return
        Recorder.setInfo(this, f?.takeIf { it.exists() }?.name ?: "${safe}_$stamp", name, note)
        tell(name, note)
    }

    private fun tell(name: String, note: String) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(PROBLEMS, "Recording problems", NotificationManager.IMPORTANCE_DEFAULT))
            nm.notify((name + System.currentTimeMillis()).hashCode(), NotificationCompat.Builder(this, PROBLEMS)
                .setContentTitle(Ui.tr("Recording: {0}", name)).setContentText(note).setStyle(NotificationCompat.BigTextStyle().bigText(note))
                .setSmallIcon(android.R.drawable.stat_notify_error).setAutoCancel(true).build())
        }
        // TVs don't show notifications: say it on the screen when TV Hub is open.
        if (AppVisible.foreground) main.post { runCatching { android.widget.Toast.makeText(applicationContext, "$name: $note", android.widget.Toast.LENGTH_LONG).show() } }
    }

    private fun goForeground() {
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(Ui.run { ensure(this@RecorderService); tr("TV Hub is recording") })
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(this, 1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        const val ACTION_START = "com.example.tvhub.START"
        const val ACTION_STOP = "com.example.tvhub.STOP"
        const val ACTION_RESUME = "com.example.tvhub.RESUME"
        const val EXTRA_URL = "url"
        const val EXTRA_NAME = "name"
        const val EXTRA_END = "end"
        private const val CHANNEL = "recording"
        private const val PROBLEMS = "recording_problems"
        private const val ROOM = 300_000_000L
    }
}
