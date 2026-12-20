package com.example.tvhub

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Backup and restore: every login (Plex, Trakt, YouTube, RomM...), setting, profile, playlist, favorite and
 * Home row in one file, locked with a password you choose (AES-256). Restore it on any device running TV Hub.
 */
object Backup {
    private const val MAGIC = "TVHB1"

    private fun prefFiles(ctx: Context): List<String> =
        (File(ctx.applicationInfo.dataDir, "shared_prefs").listFiles().orEmpty().map { it.name.removeSuffix(".xml") })
            .filter { it.startsWith("tvhub") }

    /** All TV Hub settings files as JSON (for the PC hub). */
    fun dumpPrefs(ctx: Context): JSONObject = dump(ctx).getJSONObject("prefs")

    private fun dump(ctx: Context): JSONObject {
        val all = JSONObject()
        for (name in prefFiles(ctx)) {
            val o = JSONObject()
            ctx.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (k, v) ->
                val e = when (v) {
                    is Boolean -> JSONObject().put("t", "b").put("v", v)
                    is Int -> JSONObject().put("t", "i").put("v", v)
                    is Long -> JSONObject().put("t", "l").put("v", v)
                    is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                    is String -> JSONObject().put("t", "s").put("v", v)
                    is Set<*> -> JSONObject().put("t", "set").put("v", JSONArray(v.map { it.toString() }))
                    else -> null
                }
                if (e != null) o.put(k, e)
            }
            all.put(name, o)
        }
        return JSONObject().put("app", "TV Hub").put("made", System.currentTimeMillis()).put("prefs", all)
    }

    private fun key(password: String, salt: ByteArray): SecretKeySpec {
        // Android 8+ has PBKDF2-HMAC-SHA256 built in; Android 7 (Fire TV Stick) doesn't, so it's worked out by hand there.
        // Same result either way, so a backup made on one opens on the other.
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            return SecretKeySpec(f.generateSecret(PBEKeySpec(password.toCharArray(), salt, 120_000, 256)).encoded, "AES")
        }
        val mac = javax.crypto.Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(password.toByteArray(Charsets.UTF_8), "HmacSHA256")) }
        var u = mac.doFinal(salt + byteArrayOf(0, 0, 0, 1))
        val out = u.copyOf()
        repeat(120_000 - 1) { u = mac.doFinal(u); for (i in out.indices) out[i] = (out[i].toInt() xor u[i].toInt()).toByte() }
        return SecretKeySpec(out, "AES")
    }

    /** An encrypted backup file's bytes. */
    fun bytes(ctx: Context, password: String): ByteArray {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv)) }
        return MAGIC.toByteArray() + salt + iv + c.doFinal(dump(ctx).toString().toByteArray())
    }

    fun write(ctx: Context, uri: Uri, password: String) {
        val data = bytes(ctx, password)
        ctx.contentResolver.openOutputStream(uri)?.use { it.write(data) } ?: throw IllegalStateException("Couldn't write the file.")
    }

    /** Restores a backup; returns how many settings came back. Wrong password throws. */
    fun read(ctx: Context, uri: Uri, password: String): Int =
        readBytes(ctx, ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalStateException("Couldn't read the file."), password)

    fun readBytes(ctx: Context, bytes: ByteArray, password: String): Int {
        if (bytes.size < 34 || String(bytes, 0, MAGIC.length) != MAGIC) throw IllegalStateException("That isn't a TV Hub backup.")
        val salt = bytes.copyOfRange(5, 21); val iv = bytes.copyOfRange(21, 33)
        val json = try {
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(password, salt), GCMParameterSpec(128, iv)) }
            String(c.doFinal(bytes.copyOfRange(33, bytes.size)))
        } catch (_: Exception) { throw IllegalStateException("Wrong password.") }
        return applyPrefs(ctx, JSONObject(json).getJSONObject("prefs"), clear = true)
    }

    /** Writes settings (backup layout: file -> key -> {t, v}); with [clear] each file is replaced, else merged (null removes). */
    fun applyPrefs(ctx: Context, prefs: JSONObject, clear: Boolean): Int {
        var n = 0
        for (name in prefs.keys()) {
            if (!name.startsWith("tvhub")) continue
            val o = prefs.getJSONObject(name)
            val e = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit()
            if (clear) e.clear()
            for (k in o.keys()) {
                val item = o.optJSONObject(k)
                if (item == null) { e.remove(k); n++; continue }
                when (item.getString("t")) {
                    "b" -> e.putBoolean(k, item.getBoolean("v"))
                    "i" -> e.putInt(k, item.getInt("v"))
                    "l" -> e.putLong(k, item.getLong("v"))
                    "f" -> e.putFloat(k, item.getDouble("v").toFloat())
                    "s" -> e.putString(k, item.getString("v"))
                    "set" -> e.putStringSet(k, item.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() })
                }
                n++
            }
            e.commit()
        }
        if (n > 0) Opt.bump()
        return n
    }

    fun restart(activity: Activity) {
        activity.startActivity(Intent(activity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        activity.finishAffinity()
        Runtime.getRuntime().exit(0)
    }
}

/**
 * "Support TV Hub" in Settings: the developer sets where donations go (a PayPal email or hosted Donate link gives the
 * per-feature breakdown; a plain paypal.me link also works but can't be tagged), used by the
 * tip buttons on the Setup page. A bundled assets/donate_url.txt is used when nothing is set here. Optional; unlocks nothing.
 */
@Composable
fun SupportCard() {
    val ctx = LocalContext.current
    var pay by remember { mutableStateOf(Opt.str(Donate.KEY, "")) }
    SettingsHeader("Support TV Hub")
    SettingsCard {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("TV Hub is free. The Setup page has two optional PayPal tip buttons (Movies and TV Shows), and you see " +
                "which one each tip came from in your PayPal activity.", style = MaterialTheme.typography.bodySmall)
            Text(if (Donate.configured(ctx)) "Donations are set up and the buttons are live." else "No donation button is set yet.",
                style = MaterialTheme.typography.bodySmall, color = if (Donate.configured(ctx)) Color(0xFF8BC34A) else Color(0xFFFFC107))
            OutlinedTextField(pay, { pay = it; Opt.set(Donate.KEY, it.trim()) }, singleLine = true,
                label = { Text("PayPal email or paypal.me (fallback)") }, modifier = Modifier.fillMaxWidth())
            Text("Features get their own PayPal buttons from the app bundle (one hosted button per feature gives you a clean " +
                "per-feature breakdown). This field is a fallback for features without their own button: a PayPal email lets " +
                "PayPal tag the feature name on each tip; a paypal.me handle works but can't be tagged.",
                style = MaterialTheme.typography.bodySmall, color = Color(0xFFAAAAAA))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (Donate.configured(ctx)) TextButton(onClick = { Donate.open(ctx, null) }, modifier = Modifier.focusRing()) { Text("❤ Test donate") }
            }
        }
    }
}

/** Settings > App Behavior > Backup and restore. */
@Composable
fun BackupSettings() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch {
            msg = withContext(Dispatchers.IO) { runCatching { Backup.write(ctx, uri, password); "Backup saved. Keep the password: you need it to restore." }.getOrElse { "Couldn't save: ${it.message}" } }
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { Backup.read(ctx, uri, password) } }
            r.onSuccess { msg = "Restored $it settings. Restarting…"; kotlinx.coroutines.delay(1200); (ctx as? Activity)?.let { a -> Backup.restart(a) } }
                .onFailure { msg = it.message }
        }
    }
    SettingsHeader("Backup and restore")
    SettingsCard {
        Column(Modifier.padding(horizontal = 22.dp, vertical = 12.dp)) {
            Text("One file with all your sign-ins (Plex, Trakt, YouTube, RomM…), settings, profiles, playlists, favorites and Home rows, " +
                "locked with a password. Restore it here or on another TV or phone.", style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(password, { password = it }, singleLine = true, label = { Text("Backup password (6+ characters)") },
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(enabled = password.length >= 6, onClick = {
                    try { save.launch("tvhub-backup-${java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())}.tvhb") }
                    catch (_: Exception) { msg = "This device has no file picker. Back up from a phone instead." }
                }, modifier = Modifier.focusRing()) { Text("💾 Back up") }
                TextButton(enabled = password.isNotEmpty(), onClick = {
                    try { open.launch(arrayOf("*/*")) } catch (_: Exception) { msg = "This device has no file picker." }
                }, modifier = Modifier.focusRing()) { Text("⤓ Restore") }
            }
            msg?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
