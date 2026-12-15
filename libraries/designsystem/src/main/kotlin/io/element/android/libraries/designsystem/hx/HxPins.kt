/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.designsystem.hx

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Fork-local chat pinning (Element XX).
 *
 * Pinned room IDs are persisted in their own SharedPreferences file and promote the matching rooms
 * to the top of the room list. Pinning is device-local: it is not written to the homeserver.
 */
object HxPins {
    private const val PREFS_NAME = "element_xx_pins"
    private const val KEY_PINNED = "pinned_room_ids"

    private val lock = Any()
    private var prefs: SharedPreferences? = null
    private val pinned = mutableSetOf<String>()
    private val _pinnedRoomIds = MutableStateFlow<Set<String>>(emptySet())
    val pinnedRoomIds: StateFlow<Set<String>> = _pinnedRoomIds

    fun init(context: Context) {
        synchronized(lock) {
            if (prefs != null) return
            val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = p
            pinned.clear()
            pinned.addAll(p.getStringSet(KEY_PINNED, emptySet()).orEmpty())
            _pinnedRoomIds.value = pinned.toSet()
        }
    }

    fun isPinned(roomId: String): Boolean = roomId in _pinnedRoomIds.value

    fun setPinned(roomId: String, isPinned: Boolean) {
        synchronized(lock) {
            val changed = if (isPinned) pinned.add(roomId) else pinned.remove(roomId)
            if (!changed) return
            prefs?.edit()?.putStringSet(KEY_PINNED, pinned.toSet())?.apply()
            _pinnedRoomIds.value = pinned.toSet()
        }
    }

    fun toggle(roomId: String) = setPinned(roomId, !isPinned(roomId))
}
