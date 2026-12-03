package com.example.tvhub

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Auto update: every release on GitHub carries version.json (written by the build, after tvhub.apk is uploaded).
 * TV Hub checks it when it opens and every 6 hours; when there's a newer versionCode it downloads tvhub.apk,
 * checks its SHA-256, and opens Android's installer. The APK is always signed with the same key, so it installs
 * over this one and keeps everything. Android needs "Install unknown apps" allowed for TV Hub once.
 */
object Updater {
    const val VERSION_URL = "https://github.com/daveftw84/TVHUB/releases/latest/download/version.json"
    const val AUTO = "update_auto"
    data class Release(val code: Long, val name: String, val notes: String, val apk: String, val sha: String)

    var available by mutableStateOf<Release?>(null); private set
    var status by mutableStateOf<String?>(null)
    var progress by mutableStateOf(-1f); private set
    var dialog by mutableStateOf(false)
    private var downloaded: File? = null

    fun installedCode(ctx: Context): Long = runCatching {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }.getOrDefault(0L)
    fun installedName(ctx: Context): String = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "?"

    /** Asks GitHub for the newest version (blocking). */
    fun check(ctx: Context): Release? {
        val body = Net.client(20).newCall(Request.Builder().url("$VERSION_URL?t=${System.currentTimeMillis() / 60000}").header("Cache-Control", "no-cache").build())
            .execute().use { r -> if (!r.isSuccessful) throw Exception("GitHub said ${r.code}"); r.body!!.string() }
        val o = JSONObject(body)
        val rel = Release(o.getLong("versionCode"), o.optString("versionName"), o.optString("notes"),
            o.optString("apk").ifEmpty { "https://github.com/daveftw84/TVHUB/releases/latest/download/tvhub.apk" }, o.optString("sha256"))
        Opt.set("update_checked", System.currentTimeMillis().toString())
        return rel.takeIf { it.code > installedCode(ctx) }
    }

    /** Downloads the new APK (blocking), checking it matches what the release says. */
    fun download(ctx: Context, r: Release): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, "tvhub-${r.code}.apk")
        Net.client(0).newCall(Request.Builder().url(r.apk).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw Exception("Download failed (${resp.code})")
            val body = resp.body!!; val total = body.contentLength()
            val md = MessageDigest.getInstance("SHA-256")
            body.byteStream().use { input -> f.outputStream().use { out ->
                val buf = ByteArray(64 * 1024); var got = 0L
                while (true) { val n = input.read(buf); if (n < 0) break; out.write(buf, 0, n); md.update(buf, 0, n); got += n; if (total > 0) progress = got.toFloat() / total }
            } }
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            if (r.sha.isNotEmpty() && !sha.equals(r.sha, true)) { f.delete(); throw Exception("The download was damaged (checksum). Try again.") }
        }
        return f
    }

    fun canInstall(ctx: Context) = Build.VERSION.SDK_INT < 26 || ctx.packageManager.canRequestPackageInstalls()
    fun allowInstalls(ctx: Context) = runCatching {
        ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    /** Opens Android's installer for the downloaded APK. */
    fun install(ctx: Context, f: File) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        @Suppress("DEPRECATION")
        val i = Intent(Intent.ACTION_INSTALL_PACKAGE).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
        ctx.startActivity(i)
    }

    /** Check → download → install, with messages for the screen. */
    suspend fun update(ctx: Context) {
        val r = available ?: withContext(Dispatchers.IO) { runCatching { check(ctx) }.getOrNull() } ?: run { status = "TV Hub is up to date (${installedName(ctx)})."; return }
        available = r
        if (!canInstall(ctx)) { status = "Allow \"Install unknown apps\" for TV Hub (opening it now), then press Update again."; allowInstalls(ctx); return }
        status = "Downloading ${r.name}…"; progress = 0f
        val f = downloaded?.takeIf { it.exists() && it.name.contains("${r.code}") } ?: withContext(Dispatchers.IO) {
            runCatching { download(ctx, r) }.getOrElse { status = it.message; progress = -1f; return@withContext null }
        } ?: return
        downloaded = f; progress = -1f; status = "Installing ${r.name}…"
        runCatching { install(ctx, f) }.onFailure { status = "Couldn't open the installer: ${it.message}" }
    }

    /** Runs while the app is open: checks now and every 6 hours; with auto update on, downloads straight away. */
    suspend fun loop(ctx: Context) {
        delay(8_000)
        while (true) {
            runCatching { withContext(Dispatchers.IO) { check(ctx) } }.getOrNull()?.let { r ->
                if (available?.code != r.code) {
                    available = r
                    if (Opt.bool(AUTO, true)) { dialog = true; if (canInstall(ctx)) withContext(Dispatchers.IO) { runCatching { downloaded = download(ctx, r) }; progress = -1f } }
                }
            }
            delay(6 * 3600_000L)
        }
    }
}

/** "Update available" pop-up, and the Updates section in Settings. */
@Composable
fun UpdateDialog() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val r = Updater.available ?: return
    if (!Updater.dialog) return
    AlertDialog(onDismissRequest = { Updater.dialog = false },
        title = { Text("TV Hub ${r.name} is ready") },
        text = {
            Column {
                Text("You have ${Updater.installedName(ctx)}. Updating keeps all your settings, sign-ins and downloads.", style = MaterialTheme.typography.bodySmall)
                if (r.notes.isNotBlank()) Text(r.notes.lines().take(8).joinToString("\n"), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                if (Updater.progress >= 0) LinearProgressIndicator(progress = { Updater.progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                Updater.status?.let { Text(Ui.tr(it), modifier = Modifier.padding(top = 8.dp)) }
            }
        },
        confirmButton = { Button(onClick = { scope.launch { Updater.update(ctx) } }, modifier = Modifier.focusRing(ButtonShape)) { Text("Update now") } },
        dismissButton = { TextButton(onClick = { Updater.dialog = false }, modifier = Modifier.focusRing(ButtonShape)) { Text("Later") } })
}

@Composable
fun UpdateSettings() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    SettingsHeader("Updates")
    SettingsCard {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 10.dp)) {
            Text("This is TV Hub ${Updater.installedName(ctx)}." + (Updater.available?.let { " ${it.name} is available." } ?: ""), style = MaterialTheme.typography.bodyMedium)
            Row {
                Button(onClick = { scope.launch { Updater.status = "Checking…"; Updater.update(ctx) } }, modifier = Modifier.focusRing(ButtonShape)) {
                    Text(if (Updater.available != null) "Update to ${Updater.available!!.name}" else "Check for updates")
                }
                if (!Updater.canInstall(ctx)) TextButton(onClick = { Updater.allowInstalls(ctx) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Allow installing updates") }
            }
            if (Updater.progress >= 0) LinearProgressIndicator(progress = { Updater.progress }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
            Updater.status?.let { Text(Ui.tr(it), style = MaterialTheme.typography.bodySmall) }
        }
        SwitchRow("Update automatically", Updater.AUTO, true, subtitle = "Downloads new versions in the background and asks once to install (Android always asks).")
    }
}
