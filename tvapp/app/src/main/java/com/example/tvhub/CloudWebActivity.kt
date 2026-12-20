package com.example.tvhub

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * Cloud gaming inside TV Hub, full screen with your controller:
 * - Xbox Cloud Gaming (Game Pass) at xbox.com/play, with Better xCloud (github.com/redphx/better-xcloud, MIT)
 *   loaded: higher bitrate, 1080p, stats, clarity boost, remapping and more. Its settings are in the page.
 * - GeForce NOW at play.geforcenow.com when the GeForce NOW app isn't installed.
 * Sign-ins (Microsoft, NVIDIA) are remembered by the built-in browser.
 */
class CloudWebActivity : Activity() {
    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_XCLOUD = "xcloud"
        const val BETTER_XCLOUD = "https://github.com/redphx/better-xcloud/releases/latest/download/better-xcloud.user.js"
        // Desktop Edge: the services give their full controller experience to it.
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0"

        fun open(ctx: Context, url: String, xcloud: Boolean) {
            ctx.startActivity(Intent(ctx, CloudWebActivity::class.java).putExtra(EXTRA_URL, url).putExtra(EXTRA_XCLOUD, xcloud)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        /** The cached Better xCloud script, downloaded again once a day (newest release). */
        fun betterXcloud(ctx: Context): String? {
            val f = File(ctx.filesDir, "better-xcloud.user.js")
            if (!f.exists() || System.currentTimeMillis() - f.lastModified() > 86_400_000L) {
                try {
                    val c = URL(BETTER_XCLOUD).openConnection() as HttpURLConnection
                    c.connectTimeout = 10_000; c.readTimeout = 20_000; c.instanceFollowRedirects = true
                    if (c.responseCode in 200..299) f.writeText(c.inputStream.bufferedReader().use { it.readText() })
                } catch (_: Exception) {}
            }
            return if (f.exists()) f.readText() else null
        }
    }

    private lateinit var web: WebView

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Opt.init(this)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val url = intent.getStringExtra(EXTRA_URL) ?: "https://www.xbox.com/play"
        val xcloud = intent.getBooleanExtra(EXTRA_XCLOUD, false)

        web = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.userAgentString = DESKTOP_UA
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            isFocusable = true
            isFocusableInTouchMode = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = false
            }
            webChromeClient = object : WebChromeClient() {
                // Voice chat asks for the microphone: allowed for the cloud gaming sites and your own game server only,
                // never for any other page a link or redirect lands on.
                override fun onPermissionRequest(request: PermissionRequest) {
                    val host = request.origin?.host.orEmpty().lowercase()
                    val lobby = runCatching { android.net.Uri.parse(OnlineRooms.server(this@CloudWebActivity)).host.orEmpty().lowercase() }.getOrDefault("")
                    val ok = listOf("xbox.com", "geforcenow.com", "nvidia.com").any { host == it || host.endsWith(".$it") } || (lobby.isNotEmpty() && host == lobby)
                    if (ok) request.grant(request.resources) else request.deny()
                }
                private var custom: View? = null
                override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                    custom = view; (window.decorView as ViewGroup).addView(view, FrameLayout.LayoutParams(-1, -1))
                }
                override fun onHideCustomView() { custom?.let { (window.decorView as ViewGroup).removeView(it) }; custom = null }
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        setContentView(web, FrameLayout.LayoutParams(-1, -1))

        if (xcloud && Opt.bool("better_xcloud", true)) {
            Toast.makeText(this, Ui.tr("Loading Xbox Cloud Gaming with Better xCloud…"), Toast.LENGTH_SHORT).show()
            thread {
                val script = betterXcloud(this)
                runOnUiThread {
                    if (script != null) {
                        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                            WebViewCompat.addDocumentStartJavaScript(web, script, setOf("https://www.xbox.com"))
                        } else {
                            web.webViewClient = object : WebViewClient() {
                                override fun onPageStarted(view: WebView, u: String?, favicon: android.graphics.Bitmap?) {
                                    if (u?.contains("xbox.com") == true) view.evaluateJavascript(script, null)
                                }
                            }
                        }
                    } else Toast.makeText(this, Ui.tr("Couldn't get Better xCloud; playing without it."), Toast.LENGTH_LONG).show()
                    web.loadUrl(url)
                }
            }
        } else web.loadUrl(url)
        web.requestFocus()
    }

    private var backAt = 0L
    /** Back (or B on some controllers) twice to leave, so a stray press doesn't end your game. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val now = System.currentTimeMillis()
        if (now - backAt < 2_000) { @Suppress("DEPRECATION") super.onBackPressed(); return }
        backAt = now
        Toast.makeText(this, Ui.tr("Press Back again to leave"), Toast.LENGTH_SHORT).show()
    }

    override fun onPause() { super.onPause(); web.onPause() }
    override fun onResume() { super.onResume(); web.onResume() }
    override fun onDestroy() { web.destroy(); super.onDestroy() }
}
