/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.designsystem.hx

import androidx.compose.ui.graphics.Color
import com.google.common.truth.Truth.assertThat
import io.element.android.compound.tokens.generated.compoundColorsDark
import io.element.android.compound.tokens.generated.compoundColorsLight
import org.junit.Test

class HxAccentGradientTest {
    private val palette = listOf(
        Color(0xFF0DBD8B),
        Color(0xFF2DC26B),
        Color(0xFF7BC043),
        Color(0xFFC0CA33),
        Color(0xFFF6BF26),
        Color(0xFFF09300),
        Color(0xFFE8710A),
        Color(0xFFE0453C),
        Color(0xFFD01884),
        Color(0xFFC33DA0),
        Color(0xFFA142F4),
        Color(0xFF7B1FA2),
        Color(0xFF4A6CF7),
        Color(0xFF3E8EDE),
        Color(0xFF2196F3),
        Color(0xFF00ACC1),
        Color(0xFF009688),
        Color(0xFF607D8B),
        Color(0xFF1E293B),
        Color(0xFF37474F),
        Color(0xFF546E7A),
        Color(0xFF78909C),
        Color(0xFF9E9E9E),
        Color(0xFFBDBDBD),
        Color(0xFF5D4037),
        Color(0xFF8D6E63),
        Color(0xFFBCAAA4),
        Color(0xFFFF7043),
        Color(0xFFFF8A80),
        Color(0xFFE05A92),
    )

    @Test
    fun `dark gradient stops are opaque, dark, and keep text contrast`() {
        val base = compoundColorsDark
        palette.forEach { accent ->
            val themed = base.withAccent(accent)
            val stop1 = themed.gradientSubtleStop1
            assertThat(stop1.alpha).isEqualTo(1f)
            assertThat(stop1.relativeLuminance()).isAtMost(0.06)
            assertThat(contrastRatio(themed.textPrimary, stop1)).isAtLeast(4.5)
            assertThat(themed.gradientSubtleStop2.alpha).isEqualTo(1f)
            assertThat(themed.gradientSubtleStop3.alpha).isEqualTo(1f)
            assertThat(themed.gradientSubtleStop4.alpha).isEqualTo(1f)
            assertThat(themed.gradientSubtleStop5.alpha).isEqualTo(1f)
            assertThat(themed.gradientSubtleStop6).isEqualTo(Color.Transparent)
        }
    }

    @Test
    fun `light gradient stop1 keeps text contrast`() {
        val base = compoundColorsLight
        listOf(Color(0xFF0DBD8B), Color(0xFF00ACC1)).forEach { accent ->
            val themed = base.withAccent(accent)
            val stop1 = compositeOver(themed.gradientSubtleStop1, themed.bgCanvasDefault)
            assertThat(contrastRatio(themed.textPrimary, stop1)).isAtLeast(7.0)
        }
    }

    private fun compositeOver(foreground: Color, background: Color): Color {
        val alpha = foreground.alpha
        return Color(
            red = foreground.red * alpha + background.red * (1f - alpha),
            green = foreground.green * alpha + background.green * (1f - alpha),
            blue = foreground.blue * alpha + background.blue * (1f - alpha),
            alpha = 1f,
        )
    }

    private fun contrastRatio(a: Color, b: Color): Double {
        val la = a.relativeLuminance()
        val lb = b.relativeLuminance()
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }
}
