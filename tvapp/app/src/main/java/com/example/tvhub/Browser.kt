package com.example.tvhub

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONObject

/** A simple web browser: address bar, bookmarks, back/forward, full-screen video. */
object Browser {
    private const val KEY = "browser_bookmarks"
    data class Mark(val title: String, val url: String)
    private val defaults = listOf(
        Mark("Famelack TV", "https://famelack.com/tv"),
        Mark("Pluto TV", "https://pluto.tv"),
        Mark("Tubi", "https://tubitv.com"),
        Mark("Plex free", "https://watch.plex.tv"),
        Mark("Twitch", "https://www.twitch.tv"),
        Mark("Google", "https://www.google.com"),
    )
    /** Set by the assistant or other screens: the page the browser opens next. */
    var pending by mutableStateOf<String?>(null)

    fun marks(): List<Mark> {
        val raw = Opt.str(KEY, "")
        if (raw.isEmpty()) return defaults
        return runCatching { JSONArray(raw).let { a -> (0 until a.length()).map { a.getJSONObject(it).let { o -> Mark(o.getString("t"), o.getString("u")) } } } }.getOrDefault(defaults)
    }
    private fun save(l: List<Mark>) = Opt.set(KEY, JSONArray(l.map { JSONObject().put("t", it.title).put("u", it.url) }).toString())
    fun add(title: String, url: String) = save(marks().filter { it.url != url } + Mark(title.ifBlank { url }, url))
    fun remove(url: String) = save(marks().filter { it.url != url })

    // ---- Stream finder: the videos the open page itself plays (HLS, DASH, MP4), to play full screen in TV Hub's player.
    private const val STREAMS = "browser_streams"
    private val VIDEO = Regex("(?i)^https?://[^\\s]+?\\.(m3u8|mpd|mp4|webm|ts)(\\?.*)?$")
    private val NOISE = Regex("(?i)(doubleclick|googlesyndication|adservice|/ads?/|vast|preroll|imasdk|tracking|analytics)")
    /** True for a request that looks like the page's video (not an ad, a segment or a tracker). */
    private val SEGMENT = Regex("(?i)\\.ts(\\?|$)")
    fun isStream(u: String): Boolean = VIDEO.matches(u) && !NOISE.containsMatchIn(u) && !SEGMENT.containsMatchIn(u)
    /** A saved video: its link and the page it was on (many sites only play their video for their own page). */
    data class SavedVideo(val title: String, val url: String, val page: String?)
    fun saved(): List<SavedVideo> = runCatching { JSONArray(Opt.str(STREAMS, "[]")).let { a -> (0 until a.length()).map { a.getJSONObject(it).let { o ->
        SavedVideo(o.getString("t"), o.getString("u"), o.optString("r").ifEmpty { null }) } } } }.getOrDefault(emptyList())
    private fun store(list: List<SavedVideo>) = Opt.set(STREAMS, JSONArray(list.takeLast(50).map { JSONObject().put("t", it.title).put("u", it.url).put("r", it.page ?: "") }).toString())
    fun saveStream(title: String, url: String, page: String?) = store(saved().filter { it.url != url } + SavedVideo(title.ifBlank { url }, url, page))
    fun forgetStream(url: String) = store(saved().filter { it.url != url })

    /** Typed text to a web address: a link as is, anything else a search. */
    fun address(s: String): String {
        val t = s.trim()
        return when {
            t.startsWith("http://") || t.startsWith("https://") -> t
            Regex("^[\\w-]+(\\.[\\w-]+)+(/.*)?$").matches(t) -> "https://$t"
            else -> "https://www.google.com/search?q=" + java.net.URLEncoder.encode(t, "UTF-8")
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun BrowserScreen() {
    val ctx = LocalContext.current
    var url by remember { mutableStateOf(Browser.pending ?: "") }
    var typed by remember { mutableStateOf(url) }
    var title by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf(100) }
    var marks by remember { mutableStateOf(Browser.marks()) }
    var full by remember { mutableStateOf<View?>(null) }
    // Videos the page loads (found as it plays them), newest last.
    val found = remember { androidx.compose.runtime.mutableStateListOf<String>() }
    var saved by remember { mutableStateOf(Browser.saved()) }
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    var fullDone by remember { mutableStateOf<WebChromeClient.CustomViewCallback?>(null) }
    val web = remember {
        WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.useWideViewPort = true
            settings.loadWithOverviewMode = true
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    val s = r.url.scheme ?: return false
                    if (s == "http" || s == "https") return false
                    // intent:, market:, etc. go to the app that handles them.
                    runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, r.url).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    return true
                }
                override fun onPageStarted(v: WebView, u: String, f: Bitmap?) { url = u; typed = u; found.clear() }
                override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): android.webkit.WebResourceResponse? {
                    val u = r.url.toString()
                    if (Browser.isStream(u)) main.post { if (u !in found) { found += u; while (found.size > 6) found.removeAt(0) } }
                    return null   // never changes what the page loads
                }
                override fun onPageFinished(v: WebView, u: String) { title = v.title ?: "" }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(v: WebView, p: Int) { progress = p }
                override fun onShowCustomView(view: View, cb: CustomViewCallback) { full = view; fullDone = cb }
                override fun onHideCustomView() { full = null; fullDone?.onCustomViewHidden(); fullDone = null }
            }
        }
    }
    DisposableEffect(Unit) { onDispose { web.stopLoading(); web.destroy() } }
    LaunchedEffect(Browser.pending) { Browser.pending?.let { web.loadUrl(it); url = it; Browser.pending = null } }

    full?.let { v ->
        BackHandler { full = null; fullDone?.onCustomViewHidden(); fullDone = null }
        AndroidView({ FrameLayout(it).apply { setBackgroundColor(android.graphics.Color.BLACK) } }, Modifier.fillMaxSize().background(Color.Black)) { f ->
            if (v.parent !== f) { (v.parent as? ViewGroup)?.removeView(v); f.removeAllViews(); f.addView(v, FrameLayout.LayoutParams(-1, -1)) }
        }
        return
    }
    BackHandler(enabled = url.isNotEmpty()) { if (web.canGoBack()) web.goBack() else { url = ""; typed = "" } }

    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { if (web.canGoBack()) web.goBack() }, modifier = Modifier.focusRing(ButtonShape)) { Text("←") }
            TextButton(onClick = { if (web.canGoForward()) web.goForward() }, modifier = Modifier.focusRing(ButtonShape)) { Text("→") }
            TextButton(onClick = { web.reload() }, modifier = Modifier.focusRing(ButtonShape)) { Text("⟳") }
            OutlinedTextField(typed, { typed = it }, singleLine = true, modifier = Modifier.weight(1f),
                placeholder = { Text("Search or type a web address") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { url = Browser.address(typed); web.loadUrl(url) }))
            TextButton(onClick = { url = Browser.address(typed); web.loadUrl(url) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Go") }
            if (url.isNotEmpty()) TextButton(onClick = {
                if (marks.any { it.url == url }) Browser.remove(url) else Browser.add(title, url); marks = Browser.marks()
            }, modifier = Modifier.focusRing(ButtonShape)) { Text(if (marks.any { it.url == url }) "★" else "☆") }
            TextButton(onClick = { url = ""; typed = "" }, modifier = Modifier.focusRing(ButtonShape)) { Text("⌂") }
        }
        if (progress < 100) LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
        // Stream finder: play the page's video full screen in TV Hub's player (remote-friendly), or keep it.
        if (url.isNotEmpty() && found.isNotEmpty()) Row(Modifier.fillMaxWidth().background(Color(0xFF1F2A44)).padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("🎬 " + (if (found.size == 1) "Video found on this page" else "${found.size} videos found"), color = Color.White, modifier = Modifier.weight(1f))
            val last = found.last()
            TextButton(onClick = { VideoActivity.play(ctx, last, title.ifBlank { url }, page = url, ua = web.settings.userAgentString) }, modifier = Modifier.focusRing(ButtonShape)) { Text("▶ Play full screen") }
            TextButton(onClick = { Browser.saveStream(title, last, url); saved = Browser.saved() }, modifier = Modifier.focusRing(ButtonShape)) { Text("+ Save") }
            if (found.size > 1) TextButton(onClick = { found.add(0, found.removeAt(found.size - 1)) }, modifier = Modifier.focusRing(ButtonShape)) { Text("Next ›") }
        }
        if (url.isEmpty()) {
            Text("Bookmarks", modifier = Modifier.padding(16.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(marks.distinctBy { it.url }, key = { it.url }) { m ->
                    TextButton(onClick = { url = m.url; typed = m.url; web.loadUrl(m.url) }, modifier = Modifier.focusRing(ButtonShape)) {
                        Text("🔖 " + m.title)
                    }
                }
            }
            if (saved.isNotEmpty()) {
                Text("Saved videos", modifier = Modifier.padding(16.dp))
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(saved.distinctBy { it.url }, key = { it.url }) { m ->
                        TextButton(onClick = { VideoActivity.play(ctx, m.url, m.title, page = m.page, ua = web.settings.userAgentString) }, modifier = Modifier.focusRing(ButtonShape)) { Text("▶ " + m.title.take(40)) }
                    }
                }
            }
            Text("Tip: on a TV remote, ▲▼◀▶ move between links; OK opens. Long pages scroll with ▲▼. When a page plays a video, " +
                "\"Play full screen\" opens it in TV Hub's player.", color = Color(0xFF999999),
                modifier = Modifier.padding(16.dp))
        } else {
            AndroidView({ (web.parent as? ViewGroup)?.removeView(web); web }, Modifier.fillMaxSize())
        }
    }
}
