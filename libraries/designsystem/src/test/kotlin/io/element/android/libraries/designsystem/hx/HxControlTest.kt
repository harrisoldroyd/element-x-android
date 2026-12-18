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
    fun `pending badge count clamps negative values to zero`() {
        HxControl.setPendingBadge(7)
        assertThat(HxControl.pendingBadgeCount.value).isEqualTo(7)

        HxControl.setPendingBadge(-3)
        assertThat(HxControl.pendingBadgeCount.value).isEqualTo(0)

        HxControl.setPendingBadge(0)
        assertThat(HxControl.pendingBadgeCount.value).isEqualTo(0)
    }
}
