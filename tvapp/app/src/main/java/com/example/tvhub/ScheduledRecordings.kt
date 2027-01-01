package com.example.tvhub

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Recordings set ahead of time ("record the game tonight"): an alarm wakes TV Hub at the start (minus your
 * "start early" minutes) and the recorder runs until the programme ends (plus "end late").
 */
object ScheduledRecordings {
    fun isScheduled(startMs: Long, name: String): Boolean =
        Opt.prefs()?.getStringSet("rec_scheduled", emptySet())?.contains("$startMs|$name") == true

    fun schedule(ctx: Context, url: String, name: String, startMs: Long, endMs: Long, season: Int = 0, episode: Int = 0): String {
        val at = startMs - Opt.int(Opt.REC_START, 0) * 60_000L
        val end = endMs + Opt.int(Opt.REC_END, 2) * 60_000L
        if (at <= System.currentTimeMillis()) {
            Recorder.start(ctx, url, name, end)
            TraktCollect.addRecording(ctx, name, season, episode)
            return "Recording $name now, until it ends."
        }
        val exact = arm(ctx, url, name, startMs, at, end, season, episode)
        saveJob(ctx, org.json.JSONObject().put("url", url).put("name", name).put("start", startMs).put("at", at).put("end", end)
            .put("season", season).put("episode", episode))
        val p = ctx.getSharedPreferences("tvhub", Context.MODE_PRIVATE)
        val list = (p.getStringSet("rec_scheduled", emptySet()) ?: emptySet()) + "$startMs|$name"
        p.edit().putStringSet("rec_scheduled", list.filter { it.substringBefore('|').toLongOrNull()?.let { s -> s > System.currentTimeMillis() - 86_400_000L } == true }.toSet()).apply()
        val whenText = java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault()).format(java.util.Date(startMs))
        return "Recording $name at $whenText" + if (!exact) " (Android may start it a few minutes late: allow TV Hub \"Alarms & reminders\" in the device settings for exact timing)." else "."
    }

    private fun arm(ctx: Context, url: String, name: String, startMs: Long, at: Long, end: Long, season: Int, episode: Int): Boolean {
        val i = Intent(ctx, RecordAlarm::class.java).putExtra("url", url).putExtra("name", name).putExtra("end", end)
            .putExtra("season", season).putExtra("episode", episode)
        val pi = PendingIntent.getBroadcast(ctx, (url + startMs).hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        return exact
    }

    /** Every pending recording in full, so they can be set again after a restart (Android forgets alarms then). */
    private const val JOBS = "rec_jobs"
    private fun jobs(ctx: Context): org.json.JSONArray =
        runCatching { org.json.JSONArray(ctx.getSharedPreferences("tvhub", Context.MODE_PRIVATE).getString(JOBS, "[]")) }.getOrDefault(org.json.JSONArray())
    @Synchronized private fun saveJob(ctx: Context, job: org.json.JSONObject) {
        val now = System.currentTimeMillis()
        val out = org.json.JSONArray()
        val old = jobs(ctx)
        for (k in 0 until old.length()) old.optJSONObject(k)?.let { o ->
            if (o.optLong("end") > now && !(o.optString("url") == job.optString("url") && o.optLong("start") == job.optLong("start"))) out.put(o)
        }
        out.put(job)
        ctx.getSharedPreferences("tvhub", Context.MODE_PRIVATE).edit().putString(JOBS, out.toString()).apply()
    }

    /** Takes back a recording set with [schedule]. */
    @Synchronized fun cancel(ctx: Context, url: String, name: String, startMs: Long) {
        PendingIntent.getBroadcast(ctx, (url + startMs).hashCode(), Intent(ctx, RecordAlarm::class.java), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let {
            (ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(it); it.cancel()
        }
        val old = jobs(ctx); val out = org.json.JSONArray()
        for (k in 0 until old.length()) old.optJSONObject(k)?.let { o -> if (!(o.optString("url") == url && o.optLong("start") == startMs)) out.put(o) }
        val p = ctx.getSharedPreferences("tvhub", Context.MODE_PRIVATE)
        p.edit().putString(JOBS, out.toString()).putStringSet("rec_scheduled", (p.getStringSet("rec_scheduled", emptySet()) ?: emptySet()) - "$startMs|$name").apply()
    }

    /** After the device starts: sets the alarms again, and starts any recording whose time came while it was off. */
    fun rearm(ctx: Context) {
        val now = System.currentTimeMillis()
        val all = jobs(ctx)
        for (k in 0 until all.length()) {
            val o = all.optJSONObject(k) ?: continue
            val url = o.optString("url"); val name = o.optString("name", "Recording"); val end = o.optLong("end")
            if (url.isEmpty() || end <= now) continue
            val at = o.optLong("at")
            // Already due: through an alarm in a few seconds too (newer Android won't start the recorder straight from boot).
            runCatching { arm(ctx, url, name, o.optLong("start"), maxOf(at, now + 15_000L), end, o.optInt("season"), o.optInt("episode")) }
        }
    }

    fun upcoming(ctx: Context): List<String> = (ctx.getSharedPreferences("tvhub", Context.MODE_PRIVATE).getStringSet("rec_scheduled", emptySet()) ?: emptySet())
        .mapNotNull { e -> e.substringBefore('|').toLongOrNull()?.takeIf { it > System.currentTimeMillis() }?.let { it to e.substringAfter('|') } }
        .sortedBy { it.first }.map { (t, n) -> java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault()).format(java.util.Date(t)) + " · " + n }
}

/** Starts a scheduled recording when its alarm goes off. */
class RecordAlarm : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        val url = i.getStringExtra("url") ?: return
        val name = i.getStringExtra("name") ?: "Recording"
        runCatching { Recorder.start(ctx, url, name, i.getLongExtra("end", System.currentTimeMillis() + 3_600_000L)) }
        // Into your Trakt collection, like downloads.
        runCatching { TraktCollect.addRecording(ctx, name, i.getIntExtra("season", 0), i.getIntExtra("episode", 0)) }
    }
}

/** Android drops every alarm when the device restarts: this sets the scheduled recordings again. */
class RecordBoot : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED && i.action != "android.intent.action.QUICKBOOT_POWERON") return
        runCatching { ScheduledRecordings.rearm(ctx) }
    }
}
