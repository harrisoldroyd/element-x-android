/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.designsystem.hx

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.compound.tokens.generated.SemanticColors
import io.element.android.libraries.designsystem.components.preferences.PreferenceCategory
import io.element.android.libraries.designsystem.components.preferences.PreferenceSlide
import io.element.android.libraries.designsystem.theme.messageFromMeBackground
import io.element.android.libraries.designsystem.theme.messageFromOtherBackground
import io.element.android.libraries.designsystem.theme.components.Text
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.pow
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu

/**
 * Fork-local runtime customisation (Element XX).
 * Values are persisted in their own SharedPreferences file and observed by the theme and the
 * message bubble composables, so a change applies on the next composition.
 */
object HxCustomisation {
    data class Values(
        val sentBubble: Color? = null,
        val receivedBubble: Color? = null,
        val accent: Color? = null,
        val bubbleRadiusDp: Float = DEFAULT_RADIUS_DP,
    ) {
        companion object {
            const val DEFAULT_RADIUS_DP = 12f
        }
    }

    private const val PREFS_NAME = "element_xx_customisation"
    private const val KEY_SENT = "sent_bubble"
    private const val KEY_RECEIVED = "received_bubble"
    private const val KEY_ACCENT = "accent"
    private const val KEY_RADIUS = "bubble_radius"

    private val _state = MutableStateFlow(Values())
    val state: StateFlow<Values> = _state
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = p
        _state.value = Values(
            sentBubble = p.readColor(KEY_SENT),
            receivedBubble = p.readColor(KEY_RECEIVED),
            accent = p.readColor(KEY_ACCENT),
            bubbleRadiusDp = p.getFloat(KEY_RADIUS, Values.DEFAULT_RADIUS_DP),
        )
    }

    fun setSentBubble(color: Color?) = update { it.copy(sentBubble = color) }.also { writeColor(KEY_SENT, color) }
    fun setReceivedBubble(color: Color?) = update { it.copy(receivedBubble = color) }.also { writeColor(KEY_RECEIVED, color) }
    fun setAccent(color: Color?) = update { it.copy(accent = color) }.also { writeColor(KEY_ACCENT, color) }

    /** Accent for non-Composable callers (notifications). Falls back to [HX_DEFAULT_ACCENT_INT]. */
    fun accentColorInt(): Int = _state.value.accent?.toArgb() ?: HX_DEFAULT_ACCENT_INT

    fun setBubbleRadius(dp: Float) {
        val clamped = dp.coerceIn(0f, 24f)
        update { it.copy(bubbleRadiusDp = clamped) }
        prefs?.edit()?.putFloat(KEY_RADIUS, clamped)?.apply()
    }

    fun resetAll() {
        _state.value = Values()
        prefs?.edit()?.clear()?.apply()
    }

    private fun update(block: (Values) -> Values) {
        _state.value = block(_state.value)
    }

    private fun writeColor(key: String, color: Color?) {
        val editor = prefs?.edit() ?: return
        if (color == null) editor.remove(key) else editor.putLong(key, color.toArgbLong())
        editor.apply()
    }

    private fun SharedPreferences.readColor(key: String): Color? =
        if (contains(key)) Color(getLong(key, 0L).toInt()) else null

    private fun Color.toArgbLong(): Long = android.graphics.Color.argb(
        (alpha * 255f).toInt(), (red * 255f).toInt(), (green * 255f).toInt(), (blue * 255f).toInt()
    ).toLong()
}

val LocalHxCustomisation = staticCompositionLocalOf { HxCustomisation.Values() }

/**
 * Alpha multiplier for message timestamps: 0 hides them, 1 shows them.
 * Element XX drives it from the left-swipe gesture, so it is read in the draw phase.
 */
val LocalHxTimestampAlpha = staticCompositionLocalOf<() -> Float> { { 0f } }

/** Blends [other] into this colour; 0 keeps this colour, 1 returns [other]. */
fun Color.mix(other: Color, fraction: Float): Color = Color(
    red = red + (other.red - red) * fraction,
    green = green + (other.green - green) * fraction,
    blue = blue + (other.blue - blue) * fraction,
    alpha = alpha + (other.alpha - alpha) * fraction,
)

/** Element's stock accent, used when the user has not picked one. */
const val HX_DEFAULT_ACCENT_INT: Int = 0xFF0DBD8B.toInt()


/**
 * Re-tints every accent-family token to [accent] (Element's green by default).
 * Returns the receiver unchanged when [accent] is null.
 *
 * Only the accent family is derived; the *success* family stays green so that a red or
 * purple accent does not turn "delivered"/"verified" states into warnings.
 */
fun SemanticColors.withAccent(accent: Color?): SemanticColors {
    if (accent == null) return this
    val towards = if (isLight) Color.Black else Color.White
    val subtleGradientStops = if (isLight) {
        listOf(
            accent.copy(alpha = gradientSubtleStop1.alpha),
            accent.copy(alpha = gradientSubtleStop2.alpha),
            accent.copy(alpha = gradientSubtleStop3.alpha),
            accent.copy(alpha = gradientSubtleStop4.alpha),
            accent.copy(alpha = gradientSubtleStop5.alpha),
        )
    } else {
        // Dark theme tokens are opaque dark shades, so copy their luminance rather than their alpha.
        listOf(
            accent.withLuminance(gradientSubtleStop1.relativeLuminance()),
            accent.withLuminance(gradientSubtleStop2.relativeLuminance()),
            accent.withLuminance(gradientSubtleStop3.relativeLuminance()),
            accent.withLuminance(gradientSubtleStop4.relativeLuminance()),
            accent.withLuminance(gradientSubtleStop5.relativeLuminance()),
        )
    }
    return copy(
        bgAccentRest = accent,
        bgAccentPressed = accent.mix(towards, 0.16f),
        bgAccentHovered = accent.mix(towards, 0.08f),
        bgAccentSelected = accent.mix(bgCanvasDefault, 0.70f),
        bgAccentSubtle = accent.mix(bgCanvasDefault, 0.88f),
        // Unread counters and chips: muted accent fill with a high-contrast accent label.
        bgBadgeAccent = accent.mix(bgCanvasDefault, if (isLight) 0.82f else 0.88f),
        textBadgeAccent = accent.mix(towards, if (isLight) 0.55f else 0.35f),
        // Unread timestamps, read markers, highlighted threads, text buttons, field cursors.
        textActionAccent = accent.mix(towards, 0.10f),
        borderAccentPrimary = accent,
        borderAccentSubtle = accent.mix(towards, 0.10f),
        iconAccentPrimary = accent,
        iconAccentTertiary = accent.mix(towards, 0.10f),
        gradientSubtleStop1 = subtleGradientStops[0],
        gradientSubtleStop2 = subtleGradientStops[1],
        gradientSubtleStop3 = subtleGradientStops[2],
        gradientSubtleStop4 = subtleGradientStops[3],
        gradientSubtleStop5 = subtleGradientStops[4],
        gradientSubtleStop6 = Color.Transparent,
    )
}

private fun channelToLinear(channel: Float): Double {
    val value = channel.toDouble()
    return if (value <= 0.04045) value / 12.92 else ((value + 0.055) / 1.055).pow(2.4)
}

internal fun Color.relativeLuminance(): Double =
    0.2126 * channelToLinear(red) + 0.7152 * channelToLinear(green) + 0.0722 * channelToLinear(blue)

/** Scales the RGB channels down to match [target] luminance while preserving hue. Returns an opaque colour. */
private fun Color.withLuminance(target: Double): Color {
    if (relativeLuminance() <= target) return copy(alpha = 1f)
    var low = 0.0
    var high = 1.0
    repeat(24) {
        val scale = (low + high) / 2
        val candidate = Color(
            red = (red * scale).toFloat(),
            green = (green * scale).toFloat(),
            blue = (blue * scale).toFloat(),
            alpha = 1f,
        )
        if (candidate.relativeLuminance() < target) {
            low = scale
        } else {
            high = scale
        }
    }
    val scale = ((low + high) / 2).toFloat()
    return Color(
        red = red * scale,
        green = green * scale,
        blue = blue * scale,
        alpha = 1f,
    )
}

fun parseHexColor(input: String): Color? {
    val cleaned = input.trim().removePrefix("#")
    if (cleaned.length != 6 && cleaned.length != 8) return null
    val value = cleaned.toLongOrNull(16) ?: return null
    return if (cleaned.length == 6) {
        Color(0xFF000000L or value)
    } else {
        // #AARRGGBB
        Color((value and 0xFFFFFFFFL).toInt())
    }
}

fun Color.toHexString(): String = String.format("#%06X", 0xFFFFFF and android.graphics.Color.argb(
    (alpha * 255f).toInt(), (red * 255f).toInt(), (green * 255f).toInt(), (blue * 255f).toInt()
))

@Composable
fun HxCustomisationSection(modifier: Modifier = Modifier) {
    val values by HxCustomisation.state.collectAsState()
    PreferenceCategory(modifier = modifier, title = "Element XX") {
        HxBubblePreview(values = values)
        PreferenceSlide(
            title = "Bubble corner radius",
            summary = "${values.bubbleRadiusDp.toInt()} dp",
            value = values.bubbleRadiusDp / 24f,
            onValueChange = { HxCustomisation.setBubbleRadius(it * 24f) },
            steps = 23,
        )
        HxColorRow(
            title = "My bubble colour",
            current = values.sentBubble,
            fallback = ElementTheme.colors.messageFromMeBackground,
            onPick = HxCustomisation::setSentBubble,
        )
        HxColorRow(
            title = "Other bubble colour",
            current = values.receivedBubble,
            fallback = ElementTheme.colors.messageFromOtherBackground,
            onPick = HxCustomisation::setReceivedBubble,
        )
        HxColorRow(
            title = "Accent colour",
            current = values.accent,
            fallback = ElementTheme.colors.bgAccentRest,
            onPick = HxCustomisation::setAccent,
        )
    }
}

/** Swatches offered in the colour picker. */
private val HX_PALETTE: List<Color> = listOf(
    Color(0xFF0DBD8B), Color(0xFF2DC26B), Color(0xFF7BC043), Color(0xFFC0CA33), Color(0xFFF6BF26), Color(0xFFF09300),
    Color(0xFFE8710A), Color(0xFFE0453C), Color(0xFFD01884), Color(0xFFC33DA0), Color(0xFFA142F4), Color(0xFF7B1FA2),
    Color(0xFF4A6CF7), Color(0xFF3E8EDE), Color(0xFF2196F3), Color(0xFF00ACC1), Color(0xFF009688), Color(0xFF607D8B),
    Color(0xFF1E293B), Color(0xFF37474F), Color(0xFF546E7A), Color(0xFF78909C), Color(0xFF9E9E9E), Color(0xFFBDBDBD),
    Color(0xFF5D4037), Color(0xFF8D6E63), Color(0xFFBCAAA4), Color(0xFFFF7043), Color(0xFFFF8A80), Color(0xFFE05A92),
)

@Composable
private fun HxBubblePreview(values: HxCustomisation.Values) {
    val sent = values.sentBubble ?: ElementTheme.colors.messageFromMeBackground
    val received = values.receivedBubble ?: ElementTheme.colors.messageFromOtherBackground
    val radius = values.bubbleRadiusDp.dp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        HxBubble(
            text = "Incoming",
            color = received,
            shape = RoundedCornerShape(topStart = radius, topEnd = radius, bottomStart = 0.dp, bottomEnd = radius),
        )
        Box(modifier = Modifier.weight(1f))
        HxBubble(
            text = "Outgoing",
            color = sent,
            shape = RoundedCornerShape(topStart = radius, topEnd = radius, bottomStart = radius, bottomEnd = 0.dp),
        )
    }
}

@Composable
private fun HxBubble(text: String, color: Color, shape: Shape) {
    Box(
        modifier = Modifier
            .clip(shape)
            .background(color)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            text = text,
            style = ElementTheme.typography.fontBodyMdRegular,
            color = ElementTheme.colors.textPrimary,
        )
    }
}

/** Dot opens the picker; choosing a swatch sets the colour and closes it. */
@Composable
private fun HxColorRow(
    title: String,
    current: Color?,
    fallback: Color,
    onPick: (Color?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(current ?: fallback)
                    .clickable(onClickLabel = "Choose $title") { expanded = true },
            )
            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    HX_PALETTE.chunked(6).forEach { line ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            line.forEach { colour ->
                                HxSwatch(
                                    color = colour,
                                    selected = current?.toHexString() == colour.toHexString(),
                                    onClick = {
                                        onPick(colour)
                                        expanded = false
                                    },
                                )
                            }
                        }
                    }
                    Text(
                        text = "Default",
                        style = ElementTheme.typography.fontBodyMdMedium,
                        color = ElementTheme.colors.textActionAccent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                onPick(null)
                                expanded = false
                            }
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                    )
                    HxHexField(current = current, onPick = onPick)
                }
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = ElementTheme.typography.fontBodyLgRegular)
            Text(
                text = current?.toHexString() ?: "Default",
                style = ElementTheme.typography.fontBodySmRegular,
                color = ElementTheme.colors.textSecondary,
            )
        }
    }
}

/** Kept for values the palette does not carry; applies as soon as the hex is valid. */
@Composable
private fun HxHexField(current: Color?, onPick: (Color?) -> Unit) {
    var text by remember(current) { mutableStateOf(current?.toHexString() ?: "") }
    TextField(
        value = text,
        onValueChange = { input ->
            text = input
            parseHexColor(input)?.let(onPick)
        },
        singleLine = true,
        placeholder = { Text("custom #RRGGBB") },
        modifier = Modifier.width(190.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
        ),
    )
}

@Composable
private fun HxSwatch(color: Color, selected: Boolean, onClick: () -> Unit) {
    val ring = if (selected) Modifier.border(2.dp, ElementTheme.colors.borderAccentPrimary, CircleShape) else Modifier
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(color)
            .then(ring)
            .clickable(onClick = onClick),
    )
}
