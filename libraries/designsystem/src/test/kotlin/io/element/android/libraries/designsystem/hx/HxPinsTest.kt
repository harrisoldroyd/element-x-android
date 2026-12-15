/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.designsystem.hx

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HxPinsTest {
    @Test
    fun `migration keeps legacy pins in current room-list display order`() {
        val migrated = HxPins.orderAfterMigration(
            displayedRoomIds = listOf("!b", "!a", "!c", "!d"),
            legacyPinned = setOf("!a", "!c", "!b"),
            explicitPins = emptyList(),
        )
        assertThat(migrated).containsExactly("!b", "!a", "!c").inOrder()
    }

    @Test
    fun `migration keeps hidden legacy pins and explicit new pins after ordered pins`() {
        val migrated = HxPins.orderAfterMigration(
            displayedRoomIds = listOf("!a", "!b"),
            legacyPinned = setOf("!b", "!hidden2", "!hidden1"),
            explicitPins = listOf("!new"),
        )
        assertThat(migrated).containsExactly("!b", "!hidden1", "!hidden2", "!new").inOrder()
    }

    @Test
    fun `order serialization round-trips and drops duplicates`() {
        val order = listOf("!a", "!b", "!c")
        assertThat(HxPins.parseOrder(HxPins.serializeOrder(order))).containsExactly("!a", "!b", "!c").inOrder()
        assertThat(HxPins.parseOrder("")).isEmpty()
        assertThat(HxPins.parseOrder("!a\n!b\n!a\n")).containsExactly("!a", "!b").inOrder()
    }
}
