/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.designsystem.hx

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HxControlTest {
    @Test
    fun `allowed origin accepts hq urls and their paths`() {
        assertThat(isAllowedOrigin(HxControl.HQ_URL)).isTrue()
        assertThat(isAllowedOrigin("${HxControl.HQ_URL}/")).isTrue()
        assertThat(isAllowedOrigin("${HxControl.HQ_URL}/api/events?x=1#frag")).isTrue()
        assertThat(isAllowedOrigin("HTTPS://OP3060.TAIL0A84E3.TS.NET:8780/notes")).isTrue()
    }

    @Test
    fun `allowed origin rejects untrusted and spoofed urls`() {
        listOf(
            null,
            "",
            "   ",
            "not a url",
            "http://op3060.tail0a84e3.ts.net:8780",
            "https://op3060.tail0a84e3.ts.net",
            "https://op3060.tail0a84e3.ts.net:443",
            "https://op3060.tail0a84e3.ts.net:8781",
            "https://op3060.tail0a84e3.ts.net.evil.com:8780",
            "https://evil-op3060.tail0a84e3.ts.net:8780",
            "https://op3060.tail0a84e3.ts.net@evil.com:8780",
            "https://evil.com@op3060.tail0a84e3.ts.net:8780",
            "https://100.116.78.27:8780",
            "javascript:alert(1)",
            "file:///etc/passwd",
        ).forEach { url ->
            assertThat(isAllowedOrigin(url)).isFalse()
        }
    }

    @Test
    fun `hq url carries theme accent and embed flag for allowed origin`() {
        val url = HxControl.buildHqUrl(isDark = false, accentColorInt = 0xFF0DBD8B.toInt())
        assertThat(url).startsWith("${HxControl.HQ_URL}/?")
        assertThat(url).contains("hq_theme=light")
        assertThat(url).contains("hq_accent=%230DBD8B")
        assertThat(url).contains("hq_embed=1")
        assertThat(isAllowedOrigin(url)).isTrue()

        val darkUrl = HxControl.buildHqUrl(isDark = true, accentColorInt = 0xFF1E88E5.toInt(), embed = false)
        assertThat(darkUrl).contains("hq_theme=dark")
        assertThat(darkUrl).contains("hq_accent=%231E88E5")
        assertThat(darkUrl).contains("hq_embed=0")
        assertThat(isAllowedOrigin(darkUrl)).isTrue()
    }

    @Test
    fun `theme apply javascript passes theme accent and embed`() {
        val script = HxControl.themeApplyJavascript(isDark = false, accentColorInt = 0xFF0DBD8B.toInt())
        assertThat(script).contains("\"theme\":\"light\"")
        assertThat(script).contains("\"accent\":\"#0DBD8B\"")
        assertThat(script).contains("\"embed\":true")
        assertThat(script).startsWith("window.__hqApplyTheme")
    }

    @Test
    fun `pending badge count clamps negative values to zero`() {
        HxControl.setPendingBadge(7)
        assertThat(HxControl.pendingBadgeCount.value).isEqualTo(7)

        HxControl.setPendingBadge(-3)
        assertThat(HxControl.pendingBadgeCount.value).isEqualTo(0)

        HxControl.setPendingBadge(0)
        assertThat(HxControl.pendingBadgeCount.value).isEqualTo(0)
    }
}
