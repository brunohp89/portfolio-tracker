package io.github.brunohp89.portfolio.ui.tracker

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.MotionEvent
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import io.github.brunohp89.portfolio.core.Bar
import io.github.brunohp89.portfolio.ui.theme.PortfolioThemeExtras
import kotlin.math.abs

/**
 * WebView that passes vertical swipes to the screen and keeps horizontal ones (pan, pinch) for the
 * chart. It only loads the bundled chart page: no network, no file access, no JavaScript bridge.
 */
@SuppressLint("ViewConstructor")
private class ChartWebView(context: Context) : WebView(context) {
    private var downX = 0f
    private var downY = 0f
    var ready = false
    var pending = mutableListOf<String>()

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

    fun exec(js: String) {
        if (ready) evaluateJavascript(js, null) else pending += js
    }
}

private fun css(c: androidx.compose.ui.graphics.Color): String = "#%06X".format(c.toArgb() and 0xFFFFFF)

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ChartView(payload: String?, version: Int, lastBar: Bar?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val market = PortfolioThemeExtras.market
    val theme = remember(scheme, market) {
        """{"bg":"${css(scheme.surfaceContainer)}","text":"${css(scheme.onSurfaceVariant)}","grid":"${css(scheme.surfaceContainerHigh)}","border":"${css(scheme.outline)}",""" +
            """"up":"${css(market.up)}","down":"${css(market.down)}","accent":"${css(scheme.primary)}","fg":"${css(scheme.onSurface)}","legendBg":"${css(scheme.surfaceContainer)}CC"}"""
    }
    val holder = remember { arrayOfNulls<ChartWebView>(1) }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            ChartWebView(ctx).apply {
                holder[0] = this
                setBackgroundColor(Color.TRANSPARENT)
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.blockNetworkLoads = true
                settings.domStorageEnabled = false
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                    override fun onPageFinished(view: WebView, url: String) {
                        ready = true
                        pending.forEach { evaluateJavascript(it, null) }
                        pending.clear()
                    }
                }
                loadUrl("file:///android_asset/chart/index.html")
            }
        },
    )
    LaunchedEffect(theme) { holder[0]?.exec("applyTheme($theme)") }
    LaunchedEffect(version) { if (payload != null) holder[0]?.exec("render($payload)") }
    LaunchedEffect(lastBar) { lastBar?.let { holder[0]?.exec("updateLast({\"time\":${it.t},\"close\":${it.c}})") } }
}
