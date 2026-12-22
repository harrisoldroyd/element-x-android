/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.hxsettings.api

import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.SessionId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Transport for the three global account-data events. */
interface HxAccountDataSource {
    suspend fun getAccountData(eventType: String): Result<String?>
    suspend fun setAccountData(eventType: String, content: String): Result<Unit>
}

/**
 * Session-scoped Element XX settings. Local edits update the flows immediately and are persisted
 * before returning, including while offline.
 */
interface HxSettingsRepository {
    val appearance: StateFlow<HxAppearance>
    val pins: StateFlow<HxPins>
    val pinnedRoomIdsOrdered: StateFlow<List<String>>
    val pinnedRoomIds: StateFlow<Set<String>>
    val agentOverrides: StateFlow<Map<String, Boolean?>>
    val pendingWrites: StateFlow<Boolean>

    /** Emits when persisted local changes become pending and should be synced promptly. */
    val syncRequests: Flow<Unit>

    suspend fun setAccentColor(color: String?)
    suspend fun setSentBubbleColor(color: String?)
    suspend fun setReceivedBubbleColor(color: String?)
    suspend fun setBubbleRadius(radiusDp: Float)

    suspend fun setPinned(roomId: String, isPinned: Boolean)
    suspend fun ensurePinOrder(displayedRoomIds: List<String>)
    suspend fun setAgentOverride(roomId: String, enabled: Boolean?)

    /** One-time import of pre-multi-account SharedPreferences, guarded by a global claim marker. */
    suspend fun importLegacyIfOwner(allowClaim: Boolean)

    /** Merges remote account data, persists the result and uploads when local state is ahead. */
    suspend fun syncWithRemote(source: HxAccountDataSource)
}

interface HxSettingsSyncManager {
    fun attach(matrixClient: MatrixClient)
    fun detach(sessionId: SessionId)
}

interface HxSettingsRepositoryFactory {
    fun get(sessionId: SessionId): HxSettingsRepository
}

/** Active-account view for UI outside SessionScope (root theme, activities, notification channels). */
interface HxActiveSettings {
    val appearance: StateFlow<HxAppearance>
    fun appearanceFor(sessionId: SessionId): HxAppearance
    fun appearanceFlowFor(sessionId: SessionId): StateFlow<HxAppearance>
}

class InMemoryHxActiveSettings(
    initialAppearance: HxAppearance = HxAppearance(),
) : HxActiveSettings {
    private val _appearance = MutableStateFlow(initialAppearance)
    override val appearance: StateFlow<HxAppearance> = _appearance.asStateFlow()

    override fun appearanceFor(sessionId: SessionId): HxAppearance = _appearance.value

    override fun appearanceFlowFor(sessionId: SessionId): StateFlow<HxAppearance> = appearance
}

/** Lightweight repository used as the CompositionLocal default and in previews/tests. */
class InMemoryHxSettingsRepository(
    initialAppearance: HxAppearance = HxAppearance(),
    initialPins: HxPins = HxPins(),
    initialAgentOverrides: HxAgentOverrides = HxAgentOverrides(),
) : HxSettingsRepository {
    private val _appearance = MutableStateFlow(initialAppearance)
    override val appearance: StateFlow<HxAppearance> = _appearance.asStateFlow()

    private val _pins = MutableStateFlow(initialPins)
    override val pins: StateFlow<HxPins> = _pins.asStateFlow()

    private val _pinnedRoomIdsOrdered = MutableStateFlow(initialPins.pinnedRoomIdsOrdered())
    override val pinnedRoomIdsOrdered: StateFlow<List<String>> = _pinnedRoomIdsOrdered.asStateFlow()

    private val _pinnedRoomIds = MutableStateFlow(_pinnedRoomIdsOrdered.value.toSet())
    override val pinnedRoomIds: StateFlow<Set<String>> = _pinnedRoomIds.asStateFlow()

    private val _agentOverrides = MutableStateFlow(initialAgentOverrides.effectiveOverrides())
    override val agentOverrides: StateFlow<Map<String, Boolean?>> = _agentOverrides.asStateFlow()

    private val _pendingWrites = MutableStateFlow(false)
    override val pendingWrites: StateFlow<Boolean> = _pendingWrites.asStateFlow()

    private val _syncRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val syncRequests: Flow<Unit> = _syncRequests

    private var writerCounter = 0L

    private fun nextStamp(): HxStamp {
        writerCounter += 1
        return HxStamp(writerCounter, "inmemory")
    }

    override suspend fun setAccentColor(color: String?) {
        val normalized = HxSettingsContract.normalizeColor(color)
        if (color != null && normalized == null) return
        _appearance.value = _appearance.value.copy(accentColor = HxStamped(normalized, nextStamp()))
        _pendingWrites.value = true
        _syncRequests.tryEmit(Unit)
    }

    override suspend fun setSentBubbleColor(color: String?) {
        val normalized = HxSettingsContract.normalizeColor(color)
        if (color != null && normalized == null) return
        _appearance.value = _appearance.value.copy(sentBubbleColor = HxStamped(normalized, nextStamp()))
        _pendingWrites.value = true
        _syncRequests.tryEmit(Unit)
    }

    override suspend fun setReceivedBubbleColor(color: String?) {
        val normalized = HxSettingsContract.normalizeColor(color)
        if (color != null && normalized == null) return
        _appearance.value = _appearance.value.copy(receivedBubbleColor = HxStamped(normalized, nextStamp()))
        _pendingWrites.value = true
        _syncRequests.tryEmit(Unit)
    }

    override suspend fun setBubbleRadius(radiusDp: Float) {
        val clamped = HxSettingsContract.clampRadius(radiusDp) ?: return
        _appearance.value = _appearance.value.copy(bubbleRadius = HxStamped(clamped, nextStamp()))
        _pendingWrites.value = true
        _syncRequests.tryEmit(Unit)
    }

    override suspend fun setPinned(roomId: String, isPinned: Boolean) {
        if (roomId.isBlank()) return
        val currentlyPinned = roomId in _pinnedRoomIds.value
        if (currentlyPinned == isPinned) return
        val entries = mutableMapOf<String, HxPinEntry>().also { it.putAll(_pins.value.entries) }
        entries[roomId] = HxPinEntry(present = isPinned, stamp = nextStamp())
        setPins(HxPins(entries))
        _pendingWrites.value = true
        _syncRequests.tryEmit(Unit)
    }

    override suspend fun ensurePinOrder(displayedRoomIds: List<String>) = Unit

    override suspend fun setAgentOverride(roomId: String, enabled: Boolean?) {
        if (roomId.isBlank()) return
        val entries = _agentOverrides.value.toMutableMap()
        if (enabled == null) entries.remove(roomId) else entries[roomId] = enabled
        _agentOverrides.value = entries
        _pendingWrites.value = true
        _syncRequests.tryEmit(Unit)
    }

    override suspend fun importLegacyIfOwner(allowClaim: Boolean) = Unit

    override suspend fun syncWithRemote(source: HxAccountDataSource) = Unit

    private fun setPins(pins: HxPins) {
        _pins.value = pins
        val ordered = pins.pinnedRoomIdsOrdered()
        _pinnedRoomIdsOrdered.value = ordered
        _pinnedRoomIds.value = ordered.toSet()
    }
}
