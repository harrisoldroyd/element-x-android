/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.features.home.impl.roomlist

import com.google.common.truth.Truth.assertThat
import io.element.android.features.home.impl.model.RoomListRoomSummary
import io.element.android.features.home.impl.model.createRoomListRoomSummary
import io.element.android.libraries.matrix.api.core.RoomId
import org.junit.Test

class HxPinOrderTest {
    private fun room(id: String): RoomListRoomSummary =
        createRoomListRoomSummary().copy(id = id, roomId = RoomId(id))

    @Test
    fun `pinned rooms sort first in pin order and unpinned rooms keep activity order`() {
        val summaries = listOf(room("!a"), room("!b"), room("!c"), room("!d"))

        val ordered = summaries.sortedByHxPinOrder(listOf("!c", "!a"))
        assertThat(ordered.map { it.roomId.value })
            .containsExactly("!c", "!a", "!b", "!d")
            .inOrder()

        val activityChanged = listOf(room("!d"), room("!b"), room("!a"), room("!c"))
        assertThat(activityChanged.sortedByHxPinOrder(listOf("!c", "!a")).map { it.roomId.value })
            .containsExactly("!c", "!a", "!d", "!b")
            .inOrder()
    }

    @Test
    fun `new pin appends to the end of the pinned block`() {
        val summaries = listOf(room("!a"), room("!b"), room("!c"), room("!d"))
        assertThat(summaries.sortedByHxPinOrder(listOf("!c", "!a", "!d")).map { it.roomId.value })
            .containsExactly("!c", "!a", "!d", "!b")
            .inOrder()
    }

    @Test
    fun `unpinned room returns to its activity position below the pinned block`() {
        val summaries = listOf(room("!a"), room("!b"), room("!c"), room("!d"))
        assertThat(summaries.sortedByHxPinOrder(listOf("!a")).map { it.roomId.value })
            .containsExactly("!a", "!b", "!c", "!d")
            .inOrder()
        assertThat(summaries.sortedByHxPinOrder(listOf("!d")).map { it.roomId.value })
            .containsExactly("!d", "!a", "!b", "!c")
            .inOrder()
    }
}
