/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.designsystem.hx

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.URI
import java.net.URISyntaxException
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicReference

/**
 * Fork-local Hermes HQ control plane integration (Element XX).
 *
 * The embedded HQ WebView is allowed to drive only two host actions through `window.HxBridge`:
 * opening a Matrix room and updating the pending-decisions badge on the HQ tab. Every bridge call
 * is restricted to the single trusted HQ origin.
 */
object HxControl {
    const val HQ_URL = "https://op3060.tail0a84e3.ts.net:8780"
    const val ALLOWED_SCHEME = "https"
    const val ALLOWED_HOST = "op3060.tail0a84e3.ts.net"
    const val ALLOWED_PORT = 8780
    const val ALLOWED_ORIGIN = "$ALLOWED_SCHEME://$ALLOWED_HOST:$ALLOWED_PORT"

    private val _pendingBadgeCount = MutableStateFlow(0)
    val pendingBadgeCount: StateFlow<Int> = _pendingBadgeCount

    fun setPendingBadge(count: Int) {
        _pendingBadgeCount.value = count.coerceAtLeast(0)
    }

    private fun accentHex(accentColorInt: Int): String =
        String.format("#%06X", 0xFFFFFF and accentColorInt)

    /** Build the HQ URL with the current Element XX theme, accent, and embedded layout flag. */
    fun buildHqUrl(isDark: Boolean, accentColorInt: Int, embed: Boolean = true): String {
        val theme = if (isDark) "dark" else "light"
        val accent = URLEncoder.encode(accentHex(accentColorInt), Charsets.UTF_8.name())
        val embedded = if (embed) "1" else "0"
        return "$HQ_URL/?hq_theme=$theme&hq_accent=$accent&hq_embed=$embedded"
    }

    /** JS call sent on page load and when the app theme or accent changes. */
    fun themeApplyJavascript(isDark: Boolean, accentColorInt: Int, embed: Boolean = true): String {
        val theme = if (isDark) "dark" else "light"
        val accent = accentHex(accentColorInt)
        val embedded = if (embed) "true" else "false"
        return "window.__hqApplyTheme && window.__hqApplyTheme({\"theme\":\"$theme\",\"accent\":\"$accent\",\"embed\":$embedded})"
    }
}

/** True only for the exact HTTPS origin of Hermes HQ, with no credentials in the URL. */
fun isAllowedOrigin(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val uri = try {
        URI(url)
    } catch (_: URISyntaxException) {
        return false
    }
    return uri.scheme?.equals(HxControl.ALLOWED_SCHEME, ignoreCase = true) == true &&
        uri.host?.equals(HxControl.ALLOWED_HOST, ignoreCase = true) == true &&
        uri.port == HxControl.ALLOWED_PORT &&
        uri.userInfo == null
}

/**
 * JavaScript bridge exposed as `window.HxBridge` inside the HQ WebView.
 *
 * The [currentUrl] is updated by the WebViewClient on the main thread. Calls arriving on the
 * WebView bridge thread are rejected unless both the last navigated origin and the WebView's
 * current URL are the trusted HQ origin. The final check and dispatch run on the main thread.
 */
class HxControlBridge(
    private val webViewUrlProvider: () -> String?,
    private val onOpenRoom: (String) -> Unit,
) {
    private val currentUrl = AtomicReference<String?>(null)
    private val mainHandler = Handler(Looper.getMainLooper())

    fun onUrlChanged(url: String?) {
        currentUrl.set(url)
    }

    @JavascriptInterface
    fun openRoom(roomId: String) {
        if (!isAllowedOrigin(currentUrl.get())) return
        mainHandler.post {
            if (!isAllowedOrigin(currentUrl.get())) return@post
            if (!isAllowedOrigin(webViewUrlProvider())) return@post
            if (roomId.length <= 1 || !roomId.startsWith("!")) return@post
            onOpenRoom(roomId)
        }
    }

    @JavascriptInterface
    fun setPendingBadge(count: Int) {
        if (!isAllowedOrigin(currentUrl.get())) return
        mainHandler.post {
            if (!isAllowedOrigin(currentUrl.get())) return@post
            if (!isAllowedOrigin(webViewUrlProvider())) return@post
            HxControl.setPendingBadge(count)
        }
    }
}
