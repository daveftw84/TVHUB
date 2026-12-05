package com.example.tvhub

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler

/**
 * "Support TV Hub". TV Hub is free; this is where people can tip the developer. There's a button for every feature,
 * so what people choose to support shows which features they love most: each button opens PayPal with that feature's
 * name tagged on the donation (item_name), so the developer sees the breakdown by feature in their PayPal activity.
 * Donating is entirely optional and unlocks nothing.
 *
 * The PayPal destination comes from Settings (the "paypal_donate" option the developer sets), or from the bundled
 * assets/donate_url.txt. Set it to a PayPal email or a hosted Donate button/link to get the per-feature breakdown;
 * a plain paypal.me link also works but PayPal can't tag the feature on those.
 */
object SupportUi {
    var open by mutableStateOf(false)
}

object Donate {
    const val KEY = "paypal_donate"
    private var btnDefault = ""
    private var btnByFeature = emptyMap<String, String>()
    private var btnLoaded = false

    /** PayPal buttons from assets/donate_buttons.json: a "default" and a per-feature map (one hosted button per feature). */
    private fun loadButtons(ctx: Context) {
        if (btnLoaded) return
        btnLoaded = true
        runCatching {
            val o = org.json.JSONObject(ctx.assets.open("donate_buttons.json").bufferedReader().use { it.readText() })
            btnDefault = o.optString("default").trim()
            val f = o.optJSONObject("features")
            if (f != null) btnByFeature = f.keys().asSequence().associateWith { f.getString(it).trim() }
        }
    }

    /**
     * Where a donation for [feature] goes: that feature's own button if it has one, else the default button, else what
     * the developer set in Settings, else the old single-link file. Blank when nothing is set.
     */
    fun base(ctx: Context, feature: String? = null): String {
        loadButtons(ctx)
        feature?.let { btnByFeature[it]?.takeIf { b -> b.isNotEmpty() }?.let { b -> return b } }
        if (btnDefault.isNotEmpty()) return btnDefault
        Opt.str(KEY, "").trim().takeIf { it.isNotEmpty() }?.let { return it }
        return runCatching { ctx.assets.open("donate_url.txt").bufferedReader().use { it.readText() }.trim() }.getOrDefault("")
    }

    fun configured(ctx: Context): Boolean = base(ctx).isNotEmpty()

    /** The PayPal link for a donation toward [feature]. Hosted buttons carry their own label; an email gets the feature tagged on. */
    fun url(ctx: Context, feature: String?): String? {
        val base = base(ctx, feature).ifBlank { return null }
        val item = feature?.let { "TV Hub — $it" }
        return when {
            // Hosted donate button: pass the feature as PayPal button variables so one button can still show which
            // feature each tip was for (works when the button is set to accept passed variables).
            base.contains("hosted_button_id", true) ->
                if (feature == null) base
                else base + (if (base.contains("?")) "&" else "?") +
                    "item_name=" + Uri.encode(item) + "&item_number=" + Uri.encode(feature)
            // A donate URL with a business id: tag the feature on it.
            base.contains("paypal.com/donate", true) || base.contains("business=", true) ->
                if (item == null || base.contains("item_name=", true)) base
                else base + (if (base.contains("?")) "&" else "?") + "item_name=" + Uri.encode(item)
            // A bare PayPal email: build a donate link that carries the feature tag.
            base.contains("@") && !base.contains("/") ->
                "https://www.paypal.com/donate?business=" + Uri.encode(base) +
                    (item?.let { "&item_name=" + Uri.encode(it) } ?: "") + "&currency_code=USD"
            // A full link (paypal.me or other): use as-is; PayPal can't tag the feature here.
            base.startsWith("http", true) -> base
            // A paypal.me handle.
            else -> "https://paypal.me/" + base.trimStart('@', '/')
        }
    }

    /** Opens the donation for [feature] (phones and anything with a browser). */
    fun open(ctx: Context, feature: String?) {
        tap(feature)
        val u = url(ctx, feature) ?: return
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** Counts taps on this device, so the owner can glance at interest even without a completed donation. */
    fun tap(feature: String?) {
        val id = feature?.lowercase()?.replace(Regex("[^a-z0-9]+"), "_")?.trim('_') ?: "general"
        Opt.set("donate_taps_$id", Opt.int("donate_taps_$id", 0) + 1)
    }
    fun taps(feature: String?): Int {
        val id = feature?.lowercase()?.replace(Regex("[^a-z0-9]+"), "_")?.trim('_') ?: "general"
        return Opt.int("donate_taps_$id", 0)
    }

    /** Every headline feature gets its own button. Names stay short; they're what shows in the developer's PayPal activity. */
    val features = listOf(
        "📺" to "Live TV", "🗓" to "TV Guide", "🎬" to "Plex Library", "✔" to "Trakt", "📡" to "Custom Channels",
        "▶" to "YouTube", "🎵" to "Music", "⚽" to "Sports", "🕹" to "Games", "💾" to "Native Ports",
        "🎉" to "Watch Party", "🤝" to "Share Play", "🧒" to "Kids Mode", "📖" to "Story Time", "▦" to "MultiView",
        "📋" to "Playlist Manager", "⏺" to "Recordings", "📲" to "Cast & DLNA", "🖥" to "PC Hub", "🔒" to "VPN",
        "🤖" to "AI Assistant", "🌐" to "Language Modes", "✨" to "AI Picks", "🔆" to "Upscaling", "🔔" to "Ring Doorbell",
        "📱" to "Second Screen", "🔎" to "Stream Finder", "⬆" to "Auto Update",
    )
}

/** The full-screen Support page: a general tip at the top, then a button for every feature. */
@Composable
fun SupportScreen(onDone: () -> Unit) {
    val ctx = LocalContext.current
    val tv = rememberIsTv()
    var qr by remember { mutableStateOf<Pair<String, String>?>(null) }   // feature label, url
    BackHandler { onDone() }
    Box(Modifier.fillMaxSize().background(Color(0xFF121214))) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(if (tv) 240.dp else 150.dp),
            modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp),
            contentPadding = PaddingValues(top = 26.dp, bottom = 110.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
                    Text("❤ Support TV Hub", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = Color.White)
                    Spacer(Modifier.height(8.dp))
                    Text("TV Hub is free and always will be. If something here saves you money or makes the TV better, " +
                        "you can tip whatever you like toward the part you love. It helps me see what to keep improving.",
                        style = MaterialTheme.typography.bodyMedium, color = Color(0xFFCCCCCC), textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(if (tv) 0.7f else 1f))
                    Spacer(Modifier.height(14.dp))
                    if (Donate.configured(ctx)) Button(onClick = {
                        if (tv) qr = "TV Hub" to (Donate.url(ctx, null) ?: "").also { Donate.tap(null) } else Donate.open(ctx, null)
                    }, modifier = Modifier.focusRing(ButtonShape)) { Text("❤  Donate to TV Hub") }
                    else Text("Set your PayPal in Settings › About › Support TV Hub to turn the buttons on.",
                        style = MaterialTheme.typography.bodySmall, color = Color(0xFFFFC107), textAlign = TextAlign.Center)
                    Spacer(Modifier.height(4.dp))
                    Text(if (tv) "Scan a button with your phone to tip for that feature." else "Tap a feature to tip for it.",
                        style = MaterialTheme.typography.bodySmall, color = Color(0xFF888888))
                }
            }
            if (Donate.configured(ctx)) items(Donate.features) { (emoji, name) ->
                SupportTile(emoji, name) {
                    if (tv) qr = name to (Donate.url(ctx, name) ?: "").also { Donate.tap(name) } else Donate.open(ctx, name)
                }
            }
        }
        // Always a clear way into the app: never a trap.
        Button(onClick = onDone, modifier = Modifier.align(Alignment.BottomCenter).padding(24.dp).focusRing(ButtonShape)) {
            Text("Continue to TV Hub  ▸")
        }
    }
    qr?.let { (label, url) ->
        AlertDialog(onDismissRequest = { qr = null },
            confirmButton = { TextButton(onClick = { qr = null }, modifier = Modifier.focusRing(ButtonShape)) { Text("Close") } },
            title = { Text("Tip for $label") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    val img = remember(url) { runCatching { SetupServer.qr(url, 420) }.getOrNull() }
                    if (img != null) Image(img, contentDescription = "Scan to donate", modifier = Modifier.size(220.dp).clip(RoundedCornerShape(8.dp)))
                    Spacer(Modifier.height(8.dp))
                    Text("Scan with your phone's camera to tip for $label. Thank you!", style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                }
            })
    }
}

@Composable
private fun SupportTile(emoji: String, name: String, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xFF26272B)).focusRing(RoundedCornerShape(16.dp))
        .clickable(onClick = onClick).padding(vertical = 16.dp, horizontal = 10.dp).fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(emoji, style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(6.dp))
        Text(name, style = MaterialTheme.typography.titleSmall, color = Color.White, textAlign = TextAlign.Center, maxLines = 2)
        Spacer(Modifier.height(8.dp))
        Text("❤ Tip", style = MaterialTheme.typography.labelLarge, color = Color(0xFFE53950))
    }
}
