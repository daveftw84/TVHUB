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
        val at = startMs - Opt.int(Opt.REC_START, 1) * 60_000L
        val end = endMs + Opt.int(Opt.REC_END, 2) * 60_000L
        if (at <= System.currentTimeMillis()) {
            Recorder.start(ctx, url, name, end)
            TraktCollect.addRecording(ctx, name, season, episode)
            return "Recording $name now, until it ends."
        }
        val i = Intent(ctx, RecordAlarm::class.java).putExtra("url", url).putExtra("name", name).putExtra("end", end)
            .putExtra("season", season).putExtra("episode", episode)
        val pi = PendingIntent.getBroadcast(ctx, (url + startMs).hashCode(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        val p = ctx.getSharedPreferences("tvhub", Context.MODE_PRIVATE)
        val list = (p.getStringSet("rec_scheduled", emptySet()) ?: emptySet()) + "$startMs|$name"
        p.edit().putStringSet("rec_scheduled", list.filter { it.substringBefore('|').toLongOrNull()?.let { s -> s > System.currentTimeMillis() - 86_400_000L } == true }.toSet()).apply()
        val whenText = java.text.SimpleDateFormat("EEE h:mm a", java.util.Locale.getDefault()).format(java.util.Date(startMs))
        return "Recording $name at $whenText" + if (!exact) " (Android may start it a few minutes late: allow TV Hub \"Alarms & reminders\" in the device settings for exact timing)." else "."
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
