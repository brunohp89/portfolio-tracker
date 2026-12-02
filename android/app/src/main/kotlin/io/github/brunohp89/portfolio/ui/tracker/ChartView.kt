package io.github.brunohp89.portfolio.ui.tracker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.MotionEvent
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewAssetLoader
import io.github.brunohp89.portfolio.core.Bar
import io.github.brunohp89.portfolio.ui.theme.PortfolioThemeExtras
import java.io.ByteArrayInputStream
import kotlin.math.abs

/**
 * WebView for the chart page. The page is served from the app's assets at
 * https://appassets.androidplatform.net (WebViewAssetLoader), so it has a normal https origin and its
 * Content-Security-Policy works as written; every other request is refused. No file access, no
 * JavaScript bridge. Vertical swipes go to the screen, horizontal ones (pan, pinch) to the chart.
 *
 * The view keeps the latest theme, payload and live bar and applies them when the page is ready, so a
 * view created late or re-created (scrolling, rotation) still shows the chart.
 */
@SuppressLint("ViewConstructor", "SetJavaScriptEnabled")
private class ChartWebView(context: Context, private val onError: (String) -> Unit, var onTap: (String) -> Unit) : WebView(context) {
    private var downX = 0f
    private var downY = 0f
    private var ready = false
    private var theme: String? = null
    private var payload: String? = null
    private var payloadVersion = -1
    private var appliedVersion = -2
    private var lastBar: Bar? = null
    private var tool: String? = null

    init {
        val loader = WebViewAssetLoader.Builder().addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context)).build()
        setBackgroundColor(Color.TRANSPARENT)
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.domStorageEnabled = false
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                loader.shouldInterceptRequest(request.url)
                    ?: WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

            override fun onPageFinished(view: WebView, url: String) {
                ready = true
                applyAll()
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) onError("${m.message()} (riga ${m.lineNumber()})")
                return true
            }
        }
        // Taps of the drawing tools come back through this channel, accepted only from the chart page's origin.
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.WEB_MESSAGE_LISTENER)) {
            androidx.webkit.WebViewCompat.addWebMessageListener(this, "AppBridge", setOf("https://appassets.androidplatform.net")) { _, message, _, isMainFrame, _ ->
                if (isMainFrame) message.data?.let { onTap(it) }
            }
        }
        loadUrl("https://appassets.androidplatform.net/assets/chart/index.html")
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y; parent?.requestDisallowInterceptTouchEvent(true) }
            MotionEvent.ACTION_POINTER_DOWN -> parent?.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_MOVE -> if (event.pointerCount == 1) {
                val dx = abs(event.x - downX); val dy = abs(event.y - downY)
                if (dy > dx * 1.5f && dy > 12) parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.onTouchEvent(event)
    }

    fun set(theme: String, payload: String?, version: Int, bar: Bar?, tool: String?) {
        val toolChanged = tool != this.tool
        this.tool = tool
        if (ready && toolChanged) evaluateJavascript("setTool(" + (if (tool == null) "null" else "'$tool'") + ")", null)
        val themeChanged = theme != this.theme
        this.theme = theme
        if (payload != null) { this.payload = payload; payloadVersion = version }
        val barChanged = bar != lastBar
        lastBar = bar
        if (!ready) return
        if (themeChanged) evaluateJavascript("applyTheme($theme)", null)
        if (payloadVersion != appliedVersion && this.payload != null) {
            evaluateJavascript("render(${this.payload})", null)
            appliedVersion = payloadVersion
        }
        if (barChanged) bar?.let { evaluateJavascript("updateLast({\"time\":${it.t},\"close\":${it.c}})", null) }
    }

    private fun applyAll() {
        theme?.let { evaluateJavascript("applyTheme($it)", null) }
        payload?.let { evaluateJavascript("render($it)", null); appliedVersion = payloadVersion }
        lastBar?.let { evaluateJavascript("updateLast({\"time\":${it.t},\"close\":${it.c}})", null) }
        tool?.let { evaluateJavascript("setTool('$it')", null) }
    }
}

private fun css(c: androidx.compose.ui.graphics.Color): String = "#%06X".format(c.toArgb() and 0xFFFFFF)

@Composable
fun ChartView(payload: String?, version: Int, lastBar: Bar?, tool: String?, onError: (String) -> Unit, onTap: (String) -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val market = PortfolioThemeExtras.market
    val theme = remember(scheme, market) {
        """{"bg":"${css(scheme.surfaceContainer)}","text":"${css(scheme.onSurfaceVariant)}","grid":"${css(scheme.surfaceContainerHigh)}","border":"${css(scheme.outlineVariant)}",""" +
            """"up":"${css(market.up)}","down":"${css(market.down)}","accent":"${css(scheme.primary)}","fg":"${css(scheme.onSurface)}","legendBg":"${css(scheme.surfaceContainer)}CC"}"""
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx -> ChartWebView(ctx, onError, onTap) },
        update = { v -> v.onTap = onTap; v.set(theme, payload, version, lastBar, tool) },
    )
}
