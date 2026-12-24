/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.features.home.impl.components

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.element.android.compound.theme.ElementTheme
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.designsystem.hx.HxControl
import io.element.android.libraries.designsystem.hx.HxControlBridge
import io.element.android.libraries.designsystem.hx.LocalHxCustomisation
import io.element.android.libraries.designsystem.hx.accentColorInt
import io.element.android.libraries.designsystem.hx.isAllowedOrigin
import io.element.android.libraries.designsystem.theme.components.Button
import io.element.android.libraries.designsystem.theme.components.Text

private class HxWebViewRef {
    var value: WebView? = null
}

/**
 * Hosts the single retained Hermes HQ WebView.
 *
 * The view stays composed while [isVisible] is false so its SSE stream and Selkies WebSocket keep
 * running across tab switches; it is made invisible so it never intercepts touches on other tabs.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HxControlWebView(
    isVisible: Boolean,
    onOpenRoom: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (LocalInspectionMode.current) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Text(
                text = "HQ - can't be previewed",
                style = ElementTheme.typography.fontBodyMdRegular,
                color = ElementTheme.colors.textSecondary,
            )
        }
        return
    }

    var loadError by remember { mutableStateOf<String?>(null) }
    val webViewRef = remember { HxWebViewRef() }
    val currentOnOpenRoom by rememberUpdatedState(onOpenRoom)
    val customisation = LocalHxCustomisation.current
    val accentColorInt = remember(customisation.accent) { customisation.accentColorInt() }
    val isDark = !ElementTheme.isLightTheme
    val themeUrl = remember(isDark, accentColorInt) { HxControl.buildHqUrl(isDark, accentColorInt) }
    val themeScript = remember(isDark, accentColorInt) { HxControl.themeApplyJavascript(isDark, accentColorInt) }
    val currentThemeUrl = rememberUpdatedState(themeUrl)
    val currentThemeScript = rememberUpdatedState(themeScript)
    val canvasColor = ElementTheme.colors.bgCanvasDefault

    Box(modifier = modifier.background(canvasColor)) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .alpha(if (isVisible) 1f else 0f),
            factory = { viewContext ->
                WebView(viewContext).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    setBackgroundColor(canvasColor.toArgb())
                    visibility = if (isVisible) View.VISIBLE else View.INVISIBLE
                    with(settings) {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        @Suppress("DEPRECATION")
                        databaseEnabled = true
                        mediaPlaybackRequiresUserGesture = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    }
                    val cookieManager = CookieManager.getInstance()
                    cookieManager.setAcceptCookie(true)
                    cookieManager.setAcceptThirdPartyCookies(this, true)
                    val bridge = HxControlBridge(
                        webViewUrlProvider = { webViewRef.value?.url },
                        onOpenRoom = { roomId -> currentOnOpenRoom(roomId) },
                    )
                    addJavascriptInterface(bridge, "HxBridge")
                    webChromeClient = WebChromeClient()
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean {
                            val uri = request?.url ?: return true
                            val url = uri.toString()
                            if (isAllowedOrigin(url)) {
                                bridge.onUrlChanged(url)
                                return false
                            }
                            val scheme = uri.scheme?.lowercase()
                            if (scheme == "http" || scheme == "https") {
                                openExternally(viewContext, uri)
                            }
                            return true
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            if (isAllowedOrigin(url)) {
                                bridge.onUrlChanged(url)
                                loadError = null
                            } else {
                                bridge.onUrlChanged(null)
                            }
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (isAllowedOrigin(url)) {
                                bridge.onUrlChanged(url)
                                view?.evaluateJavascript(currentThemeScript.value, null)
                            } else {
                                bridge.onUrlChanged(null)
                            }
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?,
                        ) {
                            if (request?.isForMainFrame == true) {
                                val description = error?.description?.toString().orEmpty()
                                loadError = description.ifBlank { "Hermes HQ is unreachable" }
                            }
                        }
                    }
                    webViewRef.value = this
                    loadUrl(currentThemeUrl.value)
                }
            },
            update = { webView ->
                webView.visibility = if (isVisible) View.VISIBLE else View.INVISIBLE
                webView.setBackgroundColor(canvasColor.toArgb())
            },
            onRelease = { webView ->
                if (webViewRef.value === webView) {
                    webViewRef.value = null
                }
                webView.destroy()
            },
        )

        LaunchedEffect(isDark, accentColorInt) {
            val webView = webViewRef.value ?: return@LaunchedEffect
            if (isAllowedOrigin(webView.url)) {
                webView.evaluateJavascript(themeScript, null)
            }
        }

        val error = loadError
        if (isVisible && error != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(ElementTheme.colors.bgCanvasDefault),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Hermes HQ is unreachable",
                        style = ElementTheme.typography.fontHeadingSmMedium,
                        color = ElementTheme.colors.textPrimary,
                    )
                    Text(
                        text = error,
                        style = ElementTheme.typography.fontBodyMdRegular,
                        color = ElementTheme.colors.textSecondary,
                    )
                    Button(
                        text = "Retry",
                        onClick = {
                            loadError = null
                            webViewRef.value?.let { webView ->
                                if (isAllowedOrigin(webView.url)) {
                                    webView.reload()
                                } else {
                                    webView.loadUrl(currentThemeUrl.value)
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

private fun openExternally(context: Context, uri: Uri) {
    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
        addCategory(Intent.CATEGORY_BROWSABLE)
        if (context !is Activity) {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
    runCatchingExceptions { context.startActivity(intent) }
}
