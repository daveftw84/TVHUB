package com.example.tvhub

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Auto update. Every release on GitHub carries version.json (written by the build, after tvhub.apk is uploaded).
 * TV Hub checks it when it opens, every 6 hours, and when you come back to it after an hour. With "Update automatically"
 * on (the default), a newer version downloads straight away (picking up where a dropped download stopped) and its
 * SHA-256 is checked. Then:
 *  - Android 12 and newer: it installs by itself, with no prompt, once nothing of TV Hub's has been on screen or
 *    running (music, downloads, recordings, the VPN, screen sharing) for 5 minutes. Android lets an app update itself
 *    quietly once "Install unknown apps" is allowed for it.
 *  - Otherwise, and while you're using TV Hub: "TV Hub X is ready" pops up (never over a video). Update now opens
 *    Android's installer, which asks to confirm.
 * The APK is always signed with the same key, so it installs over this one and keeps everything. When Android refuses
 * it, the reason shows in Settings > Updates. The downloaded APK lives in the cache folder, which file_paths.xml shares
 * with the installer (without that the installer can't open it).
 */
object Updater {
    const val VERSION_URL = "https://github.com/daveftw84/TVHUB/releases/latest/download/version.json"
    const val AUTO = "update_auto"
    private const val CHECKED = "update_checked"      // last successful check
    private const val LATER = "update_later"          // when Later was pressed (asks again a day later)
    private const val QUIET_OFF = "update_quiet_off"  // the version on which a quiet update needed a tap after all
    private const val SEEN = "update_seen"            // the version TV Hub last ran as (to say "updated")
    private const val NOTES = "update_notes"          // name and notes of the newest release found
    private const val ALLOWING = "update_allowing"    // when you were sent to allow installing, to carry on after
    private const val MIN = 60_000L
    private const val HOUR = 60 * MIN
    data class Release(val code: Long, val name: String, val notes: String, val apk: String, val sha: String)

    var available by mutableStateOf<Release?>(null); private set
    /** The downloaded, checked APK of [available]. */
    var ready by mutableStateOf<File?>(null); private set
    var status by mutableStateOf<String?>(null)
    var progress by mutableStateOf(-1f); private set
    var dialog by mutableStateOf(false)
    /** Why the last check, download or install didn't work (null once one works). */
    var problem by mutableStateOf<String?>(null); private set
    /** "Install unknown apps" is allowed for TV Hub (rechecked whenever TV Hub comes back on screen). */
    var allowed by mutableStateOf(true); private set
    /** This device installs updates by itself, with no prompt (Android 12+). */
    var quiet by mutableStateOf(false); private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val fetching = Mutex()
    private var job: Job? = null
    private var wantInstall = false     // you pressed Update now: install as soon as it's downloaded and allowed
    private var asked = 0L              // the version the pop-up already showed for (once per run)
    private var quietTried = 0L         // the version a quiet install was tried for (once per run)
    private val onScreen = mutableSetOf<Int>()   // TV Hub screens showing now (menus, games, players)
    private var hiddenSince = 0L
    private var watching = false

    private fun now() = System.currentTimeMillis()

    fun installedCode(ctx: Context): Long = runCatching {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }.getOrDefault(0L)
    fun installedName(ctx: Context): String = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"
    fun checkedAt(): Long = Opt.str(CHECKED, "").toLongOrNull() ?: 0L

    /** Started once from MainActivity: notices when any TV Hub screen is showing, so a quiet update never cuts in. */
    fun watch(app: Application) {
        if (watching) return
        watching = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: Activity) { onScreen.add(System.identityHashCode(a)) }
            override fun onActivityStopped(a: Activity) {
                onScreen.remove(System.identityHashCode(a))
                if (onScreen.isEmpty()) hiddenSince = now()
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    /** Asks GitHub for the newest version (blocking): it, when it's newer than this one. Throws when GitHub can't be reached. */
    fun check(ctx: Context): Release? {
        val body = Net.client(20).newCall(Request.Builder().url("$VERSION_URL?t=${System.currentTimeMillis() / 60000}").header("Cache-Control", "no-cache").build())
            .execute().use { r -> if (!r.isSuccessful) throw Exception("GitHub said ${r.code}"); r.body!!.string() }
        val o = JSONObject(body)
        val rel = Release(o.getLong("versionCode"), o.optString("versionName"), o.optString("notes"),
            o.optString("apk").ifEmpty { "https://github.com/daveftw84/TVHUB/releases/latest/download/tvhub.apk" }, o.optString("sha256"))
        Opt.set(CHECKED, System.currentTimeMillis().toString())
        return rel.takeIf { it.code > installedCode(ctx) }
    }

    private fun found(r: Release) {
        if (r.code == available?.code) return
        available = r; ready = null
        Opt.set(NOTES, r.name + "\n" + r.notes)
    }

    /** Where updates download. Android 6's installer can only open files on shared storage. */
    private fun dir(ctx: Context): File =
        File((if (Build.VERSION.SDK_INT < 24) ctx.externalCacheDir else null) ?: ctx.cacheDir, "updates").apply { mkdirs() }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** [r]'s APK, downloaded and checked. One download at a time: a second call waits for the first and gets its file. */
    suspend fun fetch(ctx: Context, r: Release): File = fetching.withLock {
        ready?.takeIf { it.exists() && it.name == "tvhub-${r.code}.apk" }
            ?: withContext(Dispatchers.IO) { download(ctx, r) }.also { if (available?.code == r.code) ready = it }
    }

    /** Downloads [r]'s APK (blocking), picking up where a dropped download stopped, and checks it matches the release. */
    private fun download(ctx: Context, r: Release): File {
        val folder = dir(ctx)
        val f = File(folder, "tvhub-${r.code}.apk")
        val part = File(folder, f.name + ".part")
        folder.listFiles()?.forEach { if (it != f && it != part) it.delete() }   // other versions
        if (f.exists()) { if (r.sha.isEmpty() || sha256(f).equals(r.sha, true)) return f; f.delete() }   // from before a restart
        progress = 0f
        try {
            for (attempt in 0 until 2) {
                val have = if (part.exists()) part.length() else 0L
                val req = Request.Builder().url(r.apk)
                if (have > 0) req.header("Range", "bytes=$have-")
                val again = Net.client(60).newCall(req.build()).execute().use { resp ->
                    if (resp.code == 416) { part.delete(); return@use true }   // the piece we had doesn't fit: start over
                    if (!resp.isSuccessful) throw Exception("Download failed (${resp.code})")
                    val append = have > 0 && resp.code == 206
                    val body = resp.body!!
                    val total = body.contentLength().let { if (it > 0) it + (if (append) have else 0L) else -1L }
                    var got = if (append) have else 0L
                    body.byteStream().use { input ->
                        FileOutputStream(part, append).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf); if (n < 0) break
                                out.write(buf, 0, n); got += n
                                if (total > 0) { val p = got.toFloat() / total; if (p - progress >= 0.005f || p >= 1f) progress = p }
                            }
                        }
                    }
                    false
                }
                if (!again) break
            }
            if (!part.exists()) throw Exception("The download didn't finish. Try again.")
            if (r.sha.isNotEmpty() && !sha256(part).equals(r.sha, true)) { part.delete(); throw Exception("The download was damaged (checksum). Try again.") }
            if (!part.renameTo(f)) throw Exception("Couldn't save the update (is the storage full?)")
            return f
        } finally { progress = -1f }
    }

    fun canInstall(ctx: Context) = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()

    /**
     * Opens the screen where TV Hub is allowed to install apps: the closest one this device has (Fire TV has no direct
     * one). False when none opened. [forUpdate]: carry on with TV Hub's update when you come back.
     */
    fun allowInstalls(ctx: Context, forUpdate: Boolean = false): Boolean {
        if (forUpdate) { wantInstall = true; Opt.set(ALLOWING, now().toString()) }
        val tries = buildList {
            if (Build.VERSION.SDK_INT >= 26) {
                add(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")))
                add(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))
            }
            if (AppLauncher.isFireTv()) add(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            add(Intent(Settings.ACTION_SECURITY_SETTINGS))
            add(Intent(Settings.ACTION_SETTINGS))
        }
        return tries.any { runCatching { ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
    }

    /** Where "Install unknown apps" is on this kind of device (TV settings can't always be opened straight to it). */
    fun allowSteps(ctx: Context): String = when {
        AppLauncher.isFireTv() -> "Fire TV: Settings > My Fire TV > Developer options > Install unknown apps > TV Hub: On. " +
            "No Developer options? Go to My Fire TV > About and press OK on the device name 7 times."
        ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) -> "Android TV and Google TV: Settings > Apps > Security & restrictions > " +
            "Unknown sources > TV Hub: On. Shield: Settings > Device Preferences > Security & restrictions > Unknown sources."
        else -> "Settings > Apps > Special app access > Install unknown apps > TV Hub > Allow."
    }

    /** Opens Android's installer for an APK: TV Hub's own update ([update]), or another app (Moonlight, game ports). */
    fun install(ctx: Context, f: File, update: Boolean = false) {
        val uri = if (Build.VERSION.SDK_INT >= 24) FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            else Uri.fromFile(shared(ctx, f))
        @Suppress("DEPRECATION")
        val i = Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
        // TV Hub's own update opens from its screen, so Android says why when it doesn't install (installResult).
        val main = if (update) ctx.mainActivity() else null
        if (main != null && runCatching { main.openInstaller(Intent(i).putExtra(Intent.EXTRA_RETURN_RESULT, true)) }.isSuccess) return
        try {
            ctx.startActivity(Intent(i).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** Android 6: a copy of [f] its installer can read (it can't open an app's private files). */
    private fun shared(ctx: Context, f: File): File {
        val ext = ctx.externalCacheDir ?: return f.also { it.setReadable(true, false) }
        if (f.absolutePath.startsWith(ext.absolutePath)) return f
        return File(ext, f.name).also { f.copyTo(it, overwrite = true) }
    }

    private fun Context.mainActivity(): MainActivity? {
        var c: Context? = this
        while (c is ContextWrapper) { if (c is MainActivity) return c; c = c.baseContext }
        return null
    }

    /** Android's installer came back without installing TV Hub's update (a successful one restarts TV Hub instead). */
    fun installResult(code: Int, data: Intent?) {
        if (code == Activity.RESULT_OK) return
        val err = data?.getIntExtra("android.intent.extra.INSTALL_RESULT", 0) ?: 0
        status = when (err) {
            0 -> "The update wasn't installed (cancelled). Press Update now to try again."
            -7, -104 -> "Android refused the update: this TV Hub was installed from a different build (another signing key). " +
                "Uninstall TV Hub once, then install the newest tvhub.apk from TV Hub's GitHub page (Releases). After that, updates install normally."
            -4 -> "Not enough free space for the update. Free some space and try again."
            else -> "Android couldn't install the update (error $err)."
        }
        problem = status
    }

    /** The Update buttons: check, download, install, with messages for the screen. Carries on if the pop-up closes. */
    fun updateNow(ctx: Context) {
        wantInstall = true
        if (job?.isActive == true) return
        job = scope.launch { update(ctx) }
    }

    private suspend fun update(ctx: Context) {
        status = "Checking for updates…"
        val res = withContext(Dispatchers.IO) { runCatching { check(ctx) } }
        res.getOrNull()?.let { found(it) }
        val r = available ?: run {
            wantInstall = false
            status = res.exceptionOrNull()?.let { "Couldn't check for updates: ${why(it)}" } ?: "TV Hub is up to date (${installedName(ctx)})."
            problem = if (res.isFailure) status else null
            return
        }
        if (!canInstall(ctx)) {
            status = "Allow TV Hub to install apps (the setting opens now). The update downloads meanwhile and installs when you come back."
            allowInstalls(ctx, forUpdate = true)
        } else if (ready == null) status = "Downloading ${r.name}…"
        val f = try { fetch(ctx, r) } catch (e: Exception) {
            if (e is CancellationException) throw e
            wantInstall = false; status = why(e); problem = status
            return
        }
        problem = null
        when {
            !wantInstall -> status = "${r.name} is ready. Press Update now to install it."   // Later was pressed meanwhile
            !canInstall(ctx) -> status = "${r.name} is downloaded. Allow TV Hub to install apps, then come back to TV Hub: it installs then."
            AppVisible.foreground -> installNow(ctx, f, r)
            else -> status = "${r.name} is ready: it installs when you're back in TV Hub."   // resumed() carries on
        }
    }

    private fun installNow(ctx: Context, f: File, r: Release) {
        wantInstall = false; asked = r.code
        Opt.set(ALLOWING, null)
        if (!f.exists()) { ready = null; updateNow(ctx); return }   // Android cleared the download to free space: get it again
        status = "Installing ${r.name}… Android asks you to confirm."
        runCatching { install(ctx, f, update = true) }.onFailure { status = "Couldn't open the installer: ${why(it)}"; problem = status }
    }

    /** MainActivity.onResume: notices "Install unknown apps" being allowed, and carries on an update you asked for. */
    fun resumed(ctx: Context) {
        allowed = canInstall(ctx)
        quiet = quietOk(ctx)
        val f = ready
        val r = available
        if (wantInstall && allowed && f != null && r != null && job?.isActive != true) installNow(ctx, f, r)
    }

    /** The pop-up's Later (or Back): asks again in a day; Android 12+ still installs it quietly meanwhile. */
    fun later() {
        dialog = false; wantInstall = false
        Opt.set(LATER, now().toString())
    }

    /** Runs while TV Hub is open, even behind other apps (MainActivity starts it). */
    suspend fun loop(ctx: Context) {
        welcome(ctx)
        // Just back from allowing "Install unknown apps" (Android may restart TV Hub for it): carry on straight away.
        val allowing = now() - (Opt.str(ALLOWING, "").toLongOrNull() ?: 0L) < 15 * MIN
        if (allowing) wantInstall = true
        delay(if (allowing) 1_000 else 8_000)
        var nextCheck = 0L
        var nextFetch = 0L
        var lastTry = 0L
        while (true) {
            val now = now()
            // Check when TV Hub starts, every 6 hours, and when you come back to it after an hour.
            if (now >= nextCheck || (AppVisible.foreground && now - checkedAt() > HOUR && now - lastTry > 15 * MIN)) {
                lastTry = now
                val res = withContext(Dispatchers.IO) { runCatching { check(ctx) } }
                res.onSuccess { r -> problem = null; r?.let { found(it) } }
                    .onFailure { problem = "Couldn't check for updates: ${why(it)}" }
                nextCheck = now + if (res.isSuccess) 6 * HOUR else 30 * MIN
            }
            val r = available
            if (r != null && (Opt.bool(AUTO, true) || wantInstall)) {
                if (ready == null && job?.isActive != true && now >= nextFetch) {
                    try { fetch(ctx, r); problem = null } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        problem = why(e); nextFetch = now + 20 * MIN
                    }
                }
                offer(ctx, r)
            }
            delay(MIN)
        }
    }

    /** An update is downloaded: install it if you asked, quietly while TV Hub isn't in use (Android 12+), or ask once. */
    private suspend fun offer(ctx: Context, r: Release) {
        val f = ready ?: return
        quiet = quietOk(ctx)
        when {
            wantInstall && AppVisible.foreground && canInstall(ctx) && job?.isActive != true -> installNow(ctx, f, r)
            quiet && quietTried != r.code && idle(ctx, 5 * MIN) && Build.VERSION.SDK_INT >= 31 -> {
                quietTried = r.code
                val res = withContext(Dispatchers.IO) { runCatching { installQuietly(ctx, f) } }
                res.exceptionOrNull()?.let { e ->
                    Opt.set(QUIET_OFF, installedCode(ctx).toString()); quiet = false
                    problem = "Couldn't update quietly: ${why(e)}"
                }
            }
            AppVisible.foreground && !dialog && asked != r.code && Opt.bool(AUTO, true) &&
                now() - (Opt.str(LATER, "").toLongOrNull() ?: 0L) > 20 * HOUR -> { asked = r.code; dialog = true }
        }
    }

    private fun quietOk(ctx: Context) = Build.VERSION.SDK_INT >= 31 && Opt.bool(AUTO, true) && canInstall(ctx) &&
        Opt.str(QUIET_OFF, "") != installedCode(ctx).toString()

    /** No TV Hub screen showing for [ms], and nothing of it running in the background (music, downloads, recordings, VPN, sharing). */
    private fun idle(ctx: Context, ms: Long): Boolean {
        if (onScreen.isNotEmpty() || AppVisible.foreground || hiddenSince == 0L || now() - hiddenSince < ms) return false
        if (Vpn.state != Vpn.State.OFF) return false
        @Suppress("DEPRECATION")   // still lists the app's own services
        val services = runCatching { (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getRunningServices(200) }.getOrNull() ?: return false
        return services.none { it.service.packageName == ctx.packageName && (it.started || it.foreground) }
    }

    /**
     * Installs the update with no prompt. Android 12+ allows that for an app updating itself, when it holds
     * UPDATE_PACKAGES_WITHOUT_USER_ACTION and "Install unknown apps" is allowed. The answer arrives in [UpdateReceiver].
     */
    @RequiresApi(31)
    private fun installQuietly(ctx: Context, f: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            setSize(f.length())
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { s ->
                s.openWrite("tvhub.apk", 0, f.length()).use { out -> f.inputStream().use { it.copyTo(out, 64 * 1024) }; s.fsync(out) }
                val back = PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                s.commit(back.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    /** [UpdateReceiver]: anything but success means this device wants a tap after all; TV Hub asks instead from now on. */
    fun quietResult(ctx: Context, st: Int, session: Int, msg: String?) {
        if (st == PackageInstaller.STATUS_SUCCESS) return
        Opt.set(QUIET_OFF, installedCode(ctx).toString())
        quiet = false
        if (st == PackageInstaller.STATUS_PENDING_USER_ACTION) runCatching { ctx.packageManager.packageInstaller.abandonSession(session) }
        else problem = "Android didn't install the update: ${msg ?: st.toString()}"
    }

    /** When TV Hub opens: after an update it says so once, and clears old downloads. */
    private fun welcome(ctx: Context) {
        val code = installedCode(ctx)
        val seen = Opt.str(SEEN, "").toLongOrNull()
        if (seen != code) Opt.set(SEEN, code.toString())
        if (seen != null && seen < code) {
            status = "Updated to TV Hub ${installedName(ctx)}."
            Opt.set(LATER, null); Opt.set(ALLOWING, null)
            Toast.makeText(ctx, Ui.tr("TV Hub was updated to ${installedName(ctx)}"), Toast.LENGTH_LONG).show()
        }
        runCatching {
            dir(ctx).listFiles()?.forEach { f ->
                val c = f.name.removePrefix("tvhub-").substringBefore(".apk").toLongOrNull()
                if (c == null || c <= code) f.delete()
            }
        }
    }

    /** The notes of the version running now (saved when it was found), for Settings. */
    fun whatsNew(ctx: Context): String? {
        val saved = Opt.str(NOTES, "")
        val notes = saved.substringAfter("\n", "")
        return notes.takeIf { saved.substringBefore("\n") == installedName(ctx) && it.isNotBlank() }
    }

    private fun why(e: Throwable): String = when (e) {
        is java.net.UnknownHostException -> "No internet (couldn't reach github.com)."
        is java.net.SocketTimeoutException -> "GitHub took too long to answer."
        else -> e.message ?: e.javaClass.simpleName
    }
}

/** Android's answer to a quiet update (Android 12+). A successful one restarts TV Hub as the new version, which says so. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        Opt.init(ctx)
        Updater.quietResult(ctx, i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE),
            i.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1), i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
    }
}

/** "TV Hub X is ready": pops up once an update has downloaded (App.kt keeps it off videos), with its progress. */
@Composable
fun UpdateDialog() {
    val ctx = LocalContext.current
    val r = Updater.available ?: return
    if (!Updater.dialog) return
    AlertDialog(onDismissRequest = { Updater.later() },
        title = { Text("TV Hub ${r.name} is ready") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("You have ${Updater.installedName(ctx)}. Updating keeps all your settings, sign-ins and downloads.", style = MaterialTheme.typography.bodySmall)
                if (r.notes.isNotBlank()) Text(r.notes.lines().take(8).joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                if (!Updater.allowed) Text(Updater.allowSteps(ctx), style = MaterialTheme.typography.bodySmall)
                else if (Updater.quiet) Text("Or press Later: it installs by itself the next time TV Hub isn't in use.", style = MaterialTheme.typography.bodySmall)
                if (Updater.progress >= 0) LinearProgressIndicator(progress = { Updater.progress }, modifier = Modifier.fillMaxWidth())
                Updater.status?.let { Text(it) }
            }
        },
        confirmButton = { Button(onClick = { Updater.updateNow(ctx) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Update now") } },
        dismissButton = { TextButton(onClick = { Updater.later() }, modifier = Modifier.focusRing(ButtonShape)) { Text("Later") } })
}

@Composable
fun UpdateSettings() {
    val ctx = LocalContext.current
    val r = Updater.available
    SettingsHeader("Updates")
    SettingsCard {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("This is TV Hub ${Updater.installedName(ctx)}.", style = MaterialTheme.typography.bodyMedium)
            if (r != null) Text(if (Updater.ready != null) "${r.name} is downloaded and ready to install." else "${r.name} is available.",
                style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { Updater.updateNow(ctx) }, modifier = Modifier.focusRing(ButtonShape)) {
                    Text(if (r != null) "Update to ${r.name}" else "Check for updates")
                }
                if (!Updater.allowed) TextButton(onClick = { Updater.allowInstalls(ctx, forUpdate = true) }, modifier = Modifier.focusRing(ButtonShape)) {
                    Text("Allow installing updates")
                }
            }
            if (!Updater.allowed) Text(Updater.allowSteps(ctx), style = MaterialTheme.typography.bodySmall, color = Color(0xFFBBBBBB))
            if (Updater.progress >= 0) LinearProgressIndicator(progress = { Updater.progress }, modifier = Modifier.fillMaxWidth())
            Updater.status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Updater.problem?.takeIf { it != Updater.status }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Color(0xFFFF8A80)) }
            val checked = Updater.checkedAt()
            if (checked > 0) Text("Last checked ${DateUtils.formatDateTime(ctx, checked, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)}.",
                style = MaterialTheme.typography.bodySmall, color = Color(0xFF999999))
            Updater.whatsNew(ctx)?.let { notes ->
                Text("What's new in ${Updater.installedName(ctx)}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
                Text(notes.lines().take(12).joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = Color(0xFFBBBBBB))
            }
        }
        SwitchRow("Update automatically", Updater.AUTO, true,
            subtitle = "Downloads new versions by itself. On Android 12 and newer they install while TV Hub isn't in use; on older Android, TV Hub asks and one press installs them.")
    }
}
