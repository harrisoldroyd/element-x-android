/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.hxsettings.api

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HxSettingsContractTest {
    private val stampA = HxStamp(1, "aaaaaaaaaaaaaaaa")
    private val stampB = HxStamp(2, "bbbbbbbbbbbbbbbb")

    @Test
    fun `appearance round-trips and keeps tombstones`() {
        val document = HxAppearance(
            accentColor = HxStamped("#0DBD8B", stampB),
            sentBubbleColor = HxStamped("#E0453C", stampA),
            receivedBubbleColor = HxStamped(null, stampB),
            bubbleRadius = HxStamped(9.5f, stampA),
        )

        val encoded = encodeHxAppearance(document)
        val parsed = parseHxAppearance(encoded)

        assertThat(parsed).isEqualTo(HxParseResult.Valid(document))
        assertThat(document.effectiveAccentColor()).isEqualTo("#0DBD8B")
        assertThat(document.effectiveReceivedBubbleColor()).isNull()
        assertThat(document.effectiveBubbleRadiusDp()).isEqualTo(9.5f)
    }

    @Test
    fun `malformed and newer schema documents are rejected`() {
        assertThat(parseHxAppearance(null)).isEqualTo(HxParseResult.Absent)
        assertThat(parseHxAppearance("not json")).isInstanceOf(HxParseResult.Malformed::class.java)
        assertThat(parseHxAppearance("""{"schema":1,"accentColor":{"value":"#00FF00"}}"""))
            .isInstanceOf(HxParseResult.Malformed::class.java)
        assertThat(parseHxAppearance("""{"schema":2,"accentColor":{"value":"#00FF00","stamp":[1,"a"]}}"""))
            .isEqualTo(HxParseResult.UnsupportedSchema(2))
        assertThat(parseHxPins("""{"schema":1,"pins":{"!a":{"present":"yes","stamp":[1,"a"]}}}"""))
            .isInstanceOf(HxParseResult.Malformed::class.java)
        assertThat(parseHxAgentOverrides("""{"schema":1,"overrides":{"!a":{"value":"true","stamp":[1,"a"]}}}"""))
            .isInstanceOf(HxParseResult.Malformed::class.java)
        assertThat(parseHxPins("""{"schema":1,"pins":{"!a":{"present":true,"stamp":[1,"bad id!"]}}}"""))
            .isInstanceOf(HxParseResult.Malformed::class.java)
    }

    @Test
    fun `radius is clamped and invalid colors are ignored by UI without dropping the entry`() {
        val parsed = parseHxAppearance(
            """{"schema":1,"accentColor":{"value":"not-a-color","stamp":[1,"a"]},"bubbleRadius":{"value":99,"stamp":[2,"a"]}}"""
        )
        assertThat(parsed).isInstanceOf(HxParseResult.Valid::class.java)
        val document = (parsed as HxParseResult.Valid).document
        assertThat(document.accentColor).isNotNull()
        assertThat(document.effectiveAccentColor()).isNull()
        assertThat(document.effectiveBubbleRadiusDp()).isEqualTo(24f)
        assertThat(HxSettingsContract.normalizeColor("#abcdef")).isEqualTo("#ABCDEF")
        assertThat(HxSettingsContract.normalizeColor("#abcd")).isNull()
    }

    @Test
    fun `appearance merge is per field and LWW`() {
        val local = HxAppearance(
            accentColor = HxStamped("#111111", stampB),
            sentBubbleColor = HxStamped("#222222", stampA),
        )
        val remote = HxAppearance(
            accentColor = HxStamped("#333333", stampA),
            sentBubbleColor = HxStamped("#444444", stampB),
            receivedBubbleColor = HxStamped(null, stampB),
            bubbleRadius = HxStamped(8f, stampB),
        )

        val merged = mergeHxAppearance(local, remote)

        assertThat(merged.accentColor?.value).isEqualTo("#111111")
        assertThat(merged.sentBubbleColor?.value).isEqualTo("#444444")
        assertThat(merged.receivedBubbleColor).isEqualTo(HxStamped(null, stampB))
        assertThat(merged.bubbleRadius?.value).isEqualTo(8f)
        assertThat(mergeHxAppearance(remote, local)).isEqualTo(merged)
        assertThat(mergeHxAppearance(merged, remote)).isEqualTo(merged)
    }

    @Test
    fun `pins merge unions concurrent edits, preserves tombstones and orders by stamp`() {
        val local = HxPins(
            entries = mapOf(
                "!a" to HxPinEntry(true, HxStamp(1, "a")),
                "!b" to HxPinEntry(false, HxStamp(3, "a")),
            )
        )
        val remote = HxPins(
            entries = mapOf(
                "!a" to HxPinEntry(false, HxStamp(2, "b")),
                "!c" to HxPinEntry(true, HxStamp(2, "a")),
                "!d" to HxPinEntry(true, HxStamp(4, "b")),
            )
        )

        val merged = mergeHxPins(local, remote)

        assertThat(merged.entries["!a"]).isEqualTo(HxPinEntry(false, HxStamp(2, "b")))
        assertThat(merged.entries["!b"]).isEqualTo(HxPinEntry(false, HxStamp(3, "a")))
        assertThat(merged.entries["!c"]).isEqualTo(HxPinEntry(true, HxStamp(2, "a")))
        assertThat(merged.entries["!d"]).isEqualTo(HxPinEntry(true, HxStamp(4, "b")))
        assertThat(merged.pinnedRoomIdsOrdered()).containsExactly("!c", "!d").inOrder()
        assertThat(mergeHxPins(remote, local)).isEqualTo(merged)
    }

    @Test
    fun `agent override merge keeps clear tombstones and manual values`() {
        val local = HxAgentOverrides(
            entries = mapOf(
                "!a" to HxAgentOverride(true, HxStamp(2, "a")),
                "!b" to HxAgentOverride(false, HxStamp(1, "a")),
            )
        )
        val remote = HxAgentOverrides(
            entries = mapOf(
                "!a" to HxAgentOverride(null, HxStamp(3, "b")),
                "!c" to HxAgentOverride(true, HxStamp(1, "b")),
            )
        )

        val merged = mergeHxAgentOverrides(local, remote)

        assertThat(merged.entries["!a"]?.value).isNull()
        assertThat(merged.entries["!a"]?.stamp).isEqualTo(HxStamp(3, "b"))
        assertThat(merged.entries["!b"]?.value).isFalse()
        assertThat(merged.entries["!c"]?.value).isTrue()
        assertThat(mergeHxAgentOverrides(remote, local)).isEqualTo(merged)
    }

    @Test
    fun `legacy agent imports give manual AI precedence and fill only absent rooms`() {
        val legacy = legacyAgentOverridesToMap(
            manualAi = setOf("!both", "!ai"),
            manualNotAi = setOf("!both", "!not"),
        )
        assertThat(legacy["!both"]).isTrue()
        assertThat(legacy["!not"]).isFalse()

        val remote = HxAgentOverrides(
            entries = mapOf(
                "!both" to HxAgentOverride(false, HxStamp(5, "remote")),
                "!remote" to HxAgentOverride(null, HxStamp(6, "remote")),
            )
        )
        val issuer = HxStampIssuer("local", 6)
        val merged = migrateLegacyAgentOverrides(remote, legacy, issuer::next)

        assertThat(merged.entries["!both"]?.value).isFalse()
        assertThat(merged.entries["!both"]?.stamp).isEqualTo(HxStamp(5, "remote"))
        assertThat(merged.entries["!remote"]?.value).isNull()
        assertThat(merged.entries["!ai"]?.value).isTrue()
        assertThat(merged.entries["!not"]?.value).isFalse()
        assertThat(merged.entries["!ai"]?.stamp).isEqualTo(HxStamp(7, "local"))
        assertThat(merged.entries["!not"]?.stamp).isEqualTo(HxStamp(8, "local"))
    }

    @Test
    fun `legacy appearance remote wins including null and legacy fills missing fields`() {
        val remote = HxAppearance(
            accentColor = HxStamped(null, HxStamp(5, "remote")),
            bubbleRadius = HxStamped(4f, HxStamp(6, "remote")),
        )
        val legacy = HxLegacyAppearance(
            accentColor = "#111111",
            sentBubbleColor = "#222222",
            bubbleRadiusDp = 20f,
        )
        val issuer = HxStampIssuer("local", 6)
        val merged = migrateLegacyAppearance(remote, legacy, issuer::next)

        assertThat(merged.accentColor).isEqualTo(HxStamped(null, HxStamp(5, "remote")))
        assertThat(merged.bubbleRadius).isEqualTo(HxStamped(4f, HxStamp(6, "remote")))
        assertThat(merged.sentBubbleColor?.value).isEqualTo("#222222")
        assertThat(merged.sentBubbleColor?.stamp).isEqualTo(HxStamp(7, "local"))
    }

    @Test
    fun `legacy pins preserve order and skip remotely known rooms including tombstones`() {
        val ordered = orderLegacyPinsAfterMigration(
            displayedRoomIds = listOf("!b", "!a", "!c"),
            legacyPinned = setOf("!a", "!c", "!hidden2", "!hidden1"),
            explicitPins = listOf("!new"),
        )
        assertThat(ordered).containsExactly("!a", "!c", "!hidden1", "!hidden2", "!new").inOrder()

        val remote = HxPins(
            entries = mapOf(
                "!a" to HxPinEntry(false, HxStamp(10, "remote")),
                "!z" to HxPinEntry(true, HxStamp(11, "remote")),
            )
        )
        val issuer = HxStampIssuer("local", 11)
        val merged = migrateLegacyPins(remote, ordered, issuer::next)

        assertThat(merged.entries["!a"]).isEqualTo(HxPinEntry(false, HxStamp(10, "remote")))
        assertThat(merged.entries["!c"]?.stamp).isEqualTo(HxStamp(12, "local"))
        assertThat(merged.entries["!hidden1"]?.stamp).isEqualTo(HxStamp(13, "local"))
        assertThat(merged.entries["!hidden2"]?.stamp).isEqualTo(HxStamp(14, "local"))
        assertThat(merged.entries["!new"]?.stamp).isEqualTo(HxStamp(15, "local"))
        assertThat(merged.pinnedRoomIdsOrdered()).containsExactly("!z", "!c", "!hidden1", "!hidden2", "!new").inOrder()
    }

    @Test
    fun `legacy ARGB color conversion drops alpha and uses uppercase RGB`() {
        assertThat(hxColorFromLegacyArgb(0xFF0DBD8B.toLong())).isEqualTo("#0DBD8B")
        assertThat(hxColorFromLegacyArgb(0x80E0453C.toLong())).isEqualTo("#E0453C")
    }
}
