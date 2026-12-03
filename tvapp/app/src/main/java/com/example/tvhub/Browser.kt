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
                override fun onPageStarted(v: WebView, u: String, f: Bitmap?) { url = u; typed = u }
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
        if (url.isEmpty()) {
            Text("Bookmarks", modifier = Modifier.padding(16.dp))
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(marks, key = { it.url }) { m ->
                    TextButton(onClick = { url = m.url; typed = m.url; web.loadUrl(m.url) }, modifier = Modifier.focusRing(ButtonShape)) {
                        Text("🔖 " + m.title)
                    }
                }
            }
            Text("Tip: on a TV remote, ▲▼◀▶ move between links; OK opens. Long pages scroll with ▲▼.", color = Color(0xFF999999),
                modifier = Modifier.padding(16.dp))
        } else {
            AndroidView({ (web.parent as? ViewGroup)?.removeView(web); web }, Modifier.fillMaxSize())
        }
    }
}
