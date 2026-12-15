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
 * Pinned room IDs are persisted in their own SharedPreferences file in pin order and promote the
 * matching rooms to the top of the room list. Pinning is device-local: it is not written to the
 * homeserver.
 */
object HxPins {
    private const val PREFS_NAME = "element_xx_pins"

    // Legacy unordered StringSet written by 26.12.8/26.12.9.
    private const val LEGACY_KEY_PINNED = "pinned_room_ids"
    private const val KEY_PINNED_ORDER = "pinned_room_ids_ordered"
    private const val ORDER_SEPARATOR = "\n"

    private val lock = Any()
    private var prefs: SharedPreferences? = null

    // New pins, in the order they were pinned.
    private val pinnedOrder = mutableListOf<String>()

    // Existing installs loaded from the unordered legacy set; waits for the first room-list order
    // so migration can keep exactly the order those pins currently display in.
    private var legacyPinned: MutableSet<String>? = null

    private val _pinnedRoomIdsOrdered = MutableStateFlow<List<String>>(emptyList())
    val pinnedRoomIdsOrdered: StateFlow<List<String>> = _pinnedRoomIdsOrdered

    private val _pinnedRoomIds = MutableStateFlow<Set<String>>(emptySet())
    val pinnedRoomIds: StateFlow<Set<String>> = _pinnedRoomIds

    fun init(context: Context) {
        synchronized(lock) {
            if (prefs != null) return
            val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = p
            pinnedOrder.clear()
            legacyPinned = null
            val savedOrder = p.getString(KEY_PINNED_ORDER, null)
            if (savedOrder != null) {
                pinnedOrder.addAll(parseOrder(savedOrder))
            } else {
                val legacy = p.getStringSet(LEGACY_KEY_PINNED, emptySet())
                    .orEmpty()
                    .filter { it.isNotBlank() }
                    .toMutableSet()
                if (legacy.isNotEmpty()) {
                    legacyPinned = legacy
                }
            }
            publish()
        }
    }

    fun isPinned(roomId: String): Boolean = roomId in _pinnedRoomIds.value

    fun setPinned(roomId: String, isPinned: Boolean) {
        if (roomId.isBlank()) return
        synchronized(lock) {
            val pending = legacyPinned
            val currentlyPinned = roomId in pinnedOrder || pending?.contains(roomId) == true
            if (isPinned) {
                if (currentlyPinned) return
                pinnedOrder.add(roomId)
                if (pending == null) persistOrder()
            } else {
                if (!currentlyPinned) return
                pinnedOrder.remove(roomId)
                if (pending != null) {
                    pending.remove(roomId)
                    if (pending.isEmpty()) {
                        legacyPinned = null
                        prefs?.edit()
                            ?.remove(LEGACY_KEY_PINNED)
                            ?.putString(KEY_PINNED_ORDER, serializeOrder(pinnedOrder))
                            ?.apply()
                    } else {
                        prefs?.edit()?.putStringSet(LEGACY_KEY_PINNED, pending.toSet())?.apply()
                    }
                } else {
                    persistOrder()
                }
            }
            publish()
        }
    }

    fun toggle(roomId: String) = setPinned(roomId, !isPinned(roomId))

    /**
     * Called when the room list is available. On upgrade this turns the legacy unordered set into
     * an explicit order matching the order those pins currently display in, then persists it.
     */
    fun ensureOrder(displayedRoomIds: List<String>) {
        synchronized(lock) {
            val pending = legacyPinned ?: return
            val migrated = orderAfterMigration(displayedRoomIds, pending, pinnedOrder)
            pinnedOrder.clear()
            pinnedOrder.addAll(migrated)
            legacyPinned = null
            prefs?.edit()
                ?.putString(KEY_PINNED_ORDER, serializeOrder(pinnedOrder))
                ?.remove(LEGACY_KEY_PINNED)
                ?.commit()
            publish()
        }
    }

    private fun publish() {
        val order = buildList {
            legacyPinned?.let { addAll(it) }
            addAll(pinnedOrder)
        }.distinct()
        _pinnedRoomIdsOrdered.value = order
        _pinnedRoomIds.value = order.toSet()
    }

    private fun persistOrder() {
        prefs?.edit()?.putString(KEY_PINNED_ORDER, serializeOrder(pinnedOrder))?.apply()
    }

    internal fun orderAfterMigration(
        displayedRoomIds: List<String>,
        legacyPinned: Set<String>,
        explicitPins: List<String>,
    ): List<String> {
        val result = LinkedHashSet<String>()
        displayedRoomIds.forEach { roomId ->
            if (roomId in legacyPinned) result.add(roomId)
        }
        // A pin that is currently hidden/filtered is not lost; keep the rest in a stable order.
        legacyPinned.filterNot { it in result }.sorted().forEach { result.add(it) }
        explicitPins.forEach { result.add(it) }
        return result.toList()
    }

    internal fun serializeOrder(order: List<String>): String = order.joinToString(ORDER_SEPARATOR)

    internal fun parseOrder(raw: String): List<String> = raw
        .split(ORDER_SEPARATOR)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
}
