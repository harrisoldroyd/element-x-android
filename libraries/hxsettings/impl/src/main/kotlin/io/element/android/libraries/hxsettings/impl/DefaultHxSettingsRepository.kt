/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.hxsettings.impl

import io.element.android.libraries.hxsettings.api.HxAccountDataSource
import io.element.android.libraries.hxsettings.api.HxAgentOverride
import io.element.android.libraries.hxsettings.api.HxAgentOverrides
import io.element.android.libraries.hxsettings.api.HxAppearance
import io.element.android.libraries.hxsettings.api.HxLegacyAppearance
import io.element.android.libraries.hxsettings.api.HxLegacyPins
import io.element.android.libraries.hxsettings.api.HxParseResult
import io.element.android.libraries.hxsettings.api.HxPinEntry
import io.element.android.libraries.hxsettings.api.HxPins
import io.element.android.libraries.hxsettings.api.HxSettingsContract
import io.element.android.libraries.hxsettings.api.HxSettingsRepository
import io.element.android.libraries.hxsettings.api.HxStamp
import io.element.android.libraries.hxsettings.api.HxStamped
import io.element.android.libraries.hxsettings.api.encodeHxAgentOverrides
import io.element.android.libraries.hxsettings.api.encodeHxAppearance
import io.element.android.libraries.hxsettings.api.encodeHxPins
import io.element.android.libraries.hxsettings.api.legacyOrderedRoomIds
import io.element.android.libraries.hxsettings.api.migrateLegacyAgentOverrides
import io.element.android.libraries.hxsettings.api.migrateLegacyAppearance
import io.element.android.libraries.hxsettings.api.migrateLegacyPins
import io.element.android.libraries.hxsettings.api.orderLegacyPinsAfterMigration
import io.element.android.libraries.hxsettings.api.parseHxAgentOverrides
import io.element.android.libraries.hxsettings.api.parseHxAppearance
import io.element.android.libraries.hxsettings.api.parseHxPins
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.UUID

internal class DefaultHxSettingsRepository(
    private val sessionUserId: String,
    private val store: HxLocalStore,
    private val claimStore: HxLegacyClaimStore,
    private val legacySource: HxLegacySource,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HxSettingsRepository {
    private val stateMutex = Mutex()
    private val syncMutex = Mutex()
    private var lastDisplayedRoomOrder: List<String>? = null

    private val _appearance = MutableStateFlow(HxAppearance())
    override val appearance: StateFlow<HxAppearance> = _appearance.asStateFlow()

    private val _pins = MutableStateFlow(HxPins())
    override val pins: StateFlow<HxPins> = _pins.asStateFlow()

    private val _pinnedRoomIdsOrdered = MutableStateFlow<List<String>>(emptyList())
    override val pinnedRoomIdsOrdered: StateFlow<List<String>> = _pinnedRoomIdsOrdered.asStateFlow()

    private val _pinnedRoomIds = MutableStateFlow<Set<String>>(emptySet())
    override val pinnedRoomIds: StateFlow<Set<String>> = _pinnedRoomIds.asStateFlow()

    private val _agentOverrides = MutableStateFlow<Map<String, Boolean?>>(emptyMap())
    override val agentOverrides: StateFlow<Map<String, Boolean?>> = _agentOverrides.asStateFlow()

    private val _pendingWrites = MutableStateFlow(false)
    override val pendingWrites: StateFlow<Boolean> = _pendingWrites.asStateFlow()

    private val _syncRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val syncRequests: Flow<Unit> = _syncRequests

    private val initialSnapshot: HxLocalSnapshot = run {
        val read = store.read()
        if (read.writerId.isNotBlank()) {
            read
        } else {
            read.copy(writerId = newWriterId()).also { snapshot ->
                if (!store.write(snapshot)) {
                    Timber.e("Failed to persist initial HX writer ID")
                }
            }
        }
    }

    init {
        publish(initialSnapshot)
    }

    override suspend fun setAccentColor(color: String?) {
        val normalized = if (color == null) null else HxSettingsContract.normalizeColor(color) ?: return
        updateLocal { snapshot ->
            val stamp = issueStamp(snapshot, HxDocument.APPEARANCE, snapshot.appearance.maxCounter())
            snapshot.copy(
                appearance = snapshot.appearance.copy(accentColor = HxStamped(normalized, stamp)),
                clocks = snapshot.clocks + (HxDocument.APPEARANCE to stamp.counter),
                dirty = snapshot.dirty + (HxDocument.APPEARANCE to true),
                pendingEcho = snapshot.pendingEcho - HxDocument.APPEARANCE,
            )
        }
    }

    override suspend fun setSentBubbleColor(color: String?) {
        val normalized = if (color == null) null else HxSettingsContract.normalizeColor(color) ?: return
        updateLocal { snapshot ->
            val stamp = issueStamp(snapshot, HxDocument.APPEARANCE, snapshot.appearance.maxCounter())
            snapshot.copy(
                appearance = snapshot.appearance.copy(sentBubbleColor = HxStamped(normalized, stamp)),
                clocks = snapshot.clocks + (HxDocument.APPEARANCE to stamp.counter),
                dirty = snapshot.dirty + (HxDocument.APPEARANCE to true),
                pendingEcho = snapshot.pendingEcho - HxDocument.APPEARANCE,
            )
        }
    }

    override suspend fun setReceivedBubbleColor(color: String?) {
        val normalized = if (color == null) null else HxSettingsContract.normalizeColor(color) ?: return
        updateLocal { snapshot ->
            val stamp = issueStamp(snapshot, HxDocument.APPEARANCE, snapshot.appearance.maxCounter())
            snapshot.copy(
                appearance = snapshot.appearance.copy(receivedBubbleColor = HxStamped(normalized, stamp)),
                clocks = snapshot.clocks + (HxDocument.APPEARANCE to stamp.counter),
                dirty = snapshot.dirty + (HxDocument.APPEARANCE to true),
                pendingEcho = snapshot.pendingEcho - HxDocument.APPEARANCE,
            )
        }
    }

    override suspend fun setBubbleRadius(radiusDp: Float) {
        val clamped = HxSettingsContract.clampRadius(radiusDp) ?: return
        updateLocal { snapshot ->
            val stamp = issueStamp(snapshot, HxDocument.APPEARANCE, snapshot.appearance.maxCounter())
            snapshot.copy(
                appearance = snapshot.appearance.copy(bubbleRadius = HxStamped(clamped, stamp)),
                clocks = snapshot.clocks + (HxDocument.APPEARANCE to stamp.counter),
                dirty = snapshot.dirty + (HxDocument.APPEARANCE to true),
                pendingEcho = snapshot.pendingEcho - HxDocument.APPEARANCE,
            )
        }
    }

    override suspend fun setPinned(roomId: String, isPinned: Boolean) {
        if (roomId.isBlank()) return
        updateLocal { snapshot ->
            val currentlyPinned = roomId in displayPinnedOrder(snapshot)
            if (currentlyPinned == isPinned) return@updateLocal snapshot
            val stamp = issueStamp(snapshot, HxDocument.PINS, snapshot.pins.maxCounter())
            snapshot.copy(
                pins = snapshot.pins.copy(
                    entries = snapshot.pins.entries + (roomId to HxPinEntry(present = isPinned, stamp = stamp)),
                ),
                clocks = snapshot.clocks + (HxDocument.PINS to stamp.counter),
                dirty = snapshot.dirty + (HxDocument.PINS to true),
                pendingEcho = snapshot.pendingEcho - HxDocument.PINS,
            )
        }
    }

    override suspend fun ensurePinOrder(displayedRoomIds: List<String>) {
        updateLocal { snapshot ->
            if (displayedRoomIds.isNotEmpty()) {
                lastDisplayedRoomOrder = displayedRoomIds
            }
            resolveLegacyPinsIfReady(snapshot)
        }
    }

    private fun resolveLegacyPinsIfReady(snapshot: HxLocalSnapshot): HxLocalSnapshot {
        val legacy = snapshot.legacyPins ?: return snapshot
        val unordered = legacy.unordered ?: return snapshot
        val displayedRoomIds = lastDisplayedRoomOrder?.takeIf { it.isNotEmpty() } ?: return snapshot
        val resolved = orderLegacyPinsAfterMigration(displayedRoomIds, unordered, emptyList())
        val legacyPins = HxLegacyPins(ordered = resolved, unordered = null)
        return snapshot.copy(legacyPins = legacyPins.takeUnless { it.isEmpty })
    }

    override suspend fun setAgentOverride(roomId: String, enabled: Boolean?) {
        if (roomId.isBlank()) return
        updateLocal { snapshot ->
            val stamp = issueStamp(snapshot, HxDocument.AGENTS, snapshot.agentOverrides.maxCounter())
            snapshot.copy(
                agentOverrides = snapshot.agentOverrides.copy(
                    entries = snapshot.agentOverrides.entries + (
                        roomId to HxAgentOverride(value = enabled, stamp = stamp)
                    ),
                ),
                clocks = snapshot.clocks + (HxDocument.AGENTS to stamp.counter),
                dirty = snapshot.dirty + (HxDocument.AGENTS to true),
                pendingEcho = snapshot.pendingEcho - HxDocument.AGENTS,
            )
        }
    }

    override suspend fun importLegacyIfOwner(allowClaim: Boolean) {
        withContext(ioDispatcher) {
            legacyImportMutex.withLock {
                stateMutex.withLock {
                    importLegacyLocked(allowClaim)
                }
            }
        }
    }

    private fun importLegacyLocked(allowClaim: Boolean) {
        var snapshot = store.read()
        if (snapshot.writerId.isBlank()) {
            snapshot = snapshot.copy(writerId = newWriterId())
        }
        var claim = claimStore.read()
        if (snapshot.legacyImported) {
            if (claim.ownerUserId == sessionUserId && !claim.copied) {
                val copiedClaim = claim.copy(copied = true)
                if (!claimStore.write(copiedClaim)) return
                claim = copiedClaim
            }
            if (claim.ownerUserId == sessionUserId || claim.copied) {
                // A durable account copy (and durable claim when owned here) exists; lingering legacy keys are safe to remove.
                legacySource.clear()
            }
            return
        }
        var owner = claim.ownerUserId
        if (owner == null) {
            if (!allowClaim) return
            owner = sessionUserId
            val newClaim = HxLegacyClaim(ownerUserId = owner, copied = false)
            if (!claimStore.write(newClaim)) return
            claim = newClaim
        }
        if (owner != sessionUserId) {
            if (claim.copied) legacySource.clear()
            return
        }
        val legacy = legacySource.read()
        val newSnapshot = if (!legacy.isEmpty) {
            snapshot.copy(
                legacyAppearance = mergeLegacyAppearance(snapshot.legacyAppearance, legacy.appearance),
                legacyPins = mergeLegacyPins(snapshot.legacyPins, legacy.pins),
                legacyAgentOverrides = mergeLegacyAgents(snapshot.legacyAgentOverrides, legacy.agentOverrides),
                legacyImported = true,
            )
        } else {
            snapshot.copy(legacyImported = true)
        }.let(::resolveLegacyPinsIfReady)
        // The account copy must be durable before the global claim is marked copied or legacy keys are deleted.
        if (!store.write(newSnapshot)) {
            Timber.e("Failed to persist legacy HX import for %s; retaining legacy preferences", sessionUserId)
            return
        }
        publish(newSnapshot)
        requestSync()
        if (!claim.copied) {
            if (!claimStore.write(claim.copy(copied = true))) {
                Timber.e("Failed to mark legacy HX claim copied; retaining legacy preferences")
                return
            }
        }
        legacySource.clear()
    }

    private fun mergeLegacyAppearance(
        existing: HxLegacyAppearance?,
        incoming: HxLegacyAppearance?,
    ): HxLegacyAppearance? {
        if (existing == null) return incoming ?: return null
        if (incoming == null) return existing
        return HxLegacyAppearance(
            accentColor = existing.accentColor ?: incoming.accentColor,
            sentBubbleColor = existing.sentBubbleColor ?: incoming.sentBubbleColor,
            receivedBubbleColor = existing.receivedBubbleColor ?: incoming.receivedBubbleColor,
            bubbleRadiusDp = existing.bubbleRadiusDp ?: incoming.bubbleRadiusDp,
        )
    }

    private fun mergeLegacyPins(
        existing: HxLegacyPins?,
        incoming: HxLegacyPins?,
    ): HxLegacyPins? {
        if (existing == null) return incoming ?: return null
        if (incoming == null) return existing
        val ordered = existing.ordered ?: incoming.ordered
        val unordered = (existing.unordered.orEmpty() + incoming.unordered.orEmpty()).takeUnless { it.isEmpty() }
        return if (ordered != null) HxLegacyPins(ordered = ordered) else HxLegacyPins(unordered = unordered)
    }

    private fun mergeLegacyAgents(
        existing: Map<String, Boolean>?,
        incoming: Map<String, Boolean>?,
    ): Map<String, Boolean>? {
        if (existing == null) return incoming ?: return null
        if (incoming == null) return existing
        return existing + incoming
    }

    override suspend fun syncWithRemote(source: HxAccountDataSource) {
        withContext(ioDispatcher) {
            syncMutex.withLock {
                syncDocument(appearanceAdapter, source)
                syncDocument(pinsAdapter, source)
                syncDocument(agentsAdapter, source)
            }
        }
    }

    private suspend fun <D> syncDocument(
        adapter: DocumentAdapter<D>,
        source: HxAccountDataSource,
    ) {
        val doc = adapter.document
        val remoteResult = source.getAccountData(doc.eventType())
        val remoteRaw = remoteResult.getOrNull()
        if (remoteResult.isFailure) {
            Timber.w(remoteResult.exceptionOrNull(), "Failed to read HX account data %s", doc.keyName)
            return
        }
        val parsed = adapter.parse(remoteRaw)
        val remoteDocument: D
        when (parsed) {
            is HxParseResult.Malformed -> {
                Timber.w("Refusing to overwrite malformed HX account data %s: %s", doc.keyName, parsed.reason)
                return
            }
            is HxParseResult.UnsupportedSchema -> {
                Timber.w("Refusing to overwrite newer HX account data %s schema=%s", doc.keyName, parsed.schema)
                return
            }
            HxParseResult.Absent -> remoteDocument = adapter.empty()
            is HxParseResult.Valid -> remoteDocument = parsed.document
        }

        val uploadContent: String? = stateMutex.withLock {
            val stored = store.read()
            val working = if (stored.writerId.isBlank()) stored.copy(writerId = newWriterId()) else stored
            val pending = working.pendingEcho[doc]
            if (pending != null) {
                val graceExpired = nowMillis() - pending.uploadedAt >= PENDING_ECHO_GRACE_MS
                val remoteStillAtUpload = remoteRaw == pending.remoteAtUpload
                if (remoteStillAtUpload && !graceExpired) {
                    return@withLock null
                }
            }
            // Reconcile against the latest persisted state, including local edits made during the network read.
            val base = working.copy(pendingEcho = working.pendingEcho - doc)
            val localDocument = adapter.get(base)
            val merged = adapter.merge(localDocument, remoteDocument)
            var clock = maxOf(
                base.clocks[doc] ?: 0L,
                adapter.maxCounter(localDocument),
                adapter.maxCounter(remoteDocument),
                adapter.maxCounter(merged),
            )
            val issueStamp: () -> HxStamp = {
                if (clock < HxSettingsContract.MAX_SAFE_COUNTER) clock += 1
                HxStamp(clock, working.writerId)
            }
            val finalDocument = adapter.resolveLegacy(base, merged, issueStamp)
            var next = adapter.set(base, finalDocument).copy(clocks = base.clocks + (doc to clock))
            if (adapter.legacyReady(next)) {
                next = adapter.clearLegacy(next)
            }

            val remoteMatchesFinal = when (parsed) {
                HxParseResult.Absent -> finalDocument == adapter.empty()
                is HxParseResult.Valid -> finalDocument == parsed.document
            }
            if (remoteMatchesFinal) {
                next = next.copy(dirty = next.dirty + (doc to false))
                if (next != stored) {
                    if (!store.write(next)) {
                        Timber.e("Failed to persist reconciled HX account data %s", doc.keyName)
                        return@withLock null
                    }
                    publish(next)
                }
                return@withLock null
            }

            // Persist merged state, advanced clock, cleared legacy source and dirty flag before any upload.
            // Cancellation during the upload then cannot lose migration stamps or let later edits reuse them.
            next = next.copy(dirty = next.dirty + (doc to true))
            if (next != stored) {
                if (!store.write(next)) {
                    Timber.e("Failed to persist pending HX account data %s before upload", doc.keyName)
                    return@withLock null
                }
                publish(next)
            }
            adapter.encode(finalDocument)
        }

        val content = uploadContent ?: return
        val writeResult = source.setAccountData(doc.eventType(), content)
        stateMutex.withLock {
            val stored = store.read()
            val currentDocument = adapter.get(stored)
            val unchangedSinceUpload = adapter.encode(currentDocument) == content
            if (writeResult.isSuccess) {
                if (unchangedSinceUpload) {
                    val updated = stored.copy(
                        dirty = stored.dirty + (doc to false),
                        pendingEcho = stored.pendingEcho + (
                            doc to HxPendingEcho(
                                content = content,
                                remoteAtUpload = remoteRaw,
                                uploadedAt = nowMillis(),
                            )
                        ),
                    )
                    if (updated != stored) {
                        if (store.write(updated)) {
                            publish(updated)
                        } else {
                            Timber.e("Failed to persist HX upload checkpoint %s", doc.keyName)
                        }
                    }
                }
            } else {
                Timber.w(writeResult.exceptionOrNull(), "Failed to write HX account data %s", doc.keyName)
                if (unchangedSinceUpload) {
                    val updated = stored.copy(
                        dirty = stored.dirty + (doc to true),
                        pendingEcho = stored.pendingEcho - doc,
                    )
                    if (updated != stored) {
                        if (store.write(updated)) {
                            publish(updated)
                        } else {
                            Timber.e("Failed to persist HX upload failure %s", doc.keyName)
                        }
                    }
                }
            }
        }
    }

    private suspend fun updateLocal(block: (HxLocalSnapshot) -> HxLocalSnapshot) {
        withContext(ioDispatcher) {
            stateMutex.withLock {
                val stored = store.read()
                val before = if (stored.writerId.isBlank()) stored.copy(writerId = newWriterId()) else stored
                val after = block(before)
                if (after != before) {
                    if (store.write(after)) {
                        publish(after)
                        requestSync()
                    } else {
                        Timber.e("Failed to persist HX settings update")
                    }
                }
            }
        }
    }

    private fun requestSync() {
        _syncRequests.tryEmit(Unit)
    }

    private fun issueStamp(
        snapshot: HxLocalSnapshot,
        doc: HxDocument,
        maxCounter: Long,
    ): HxStamp {
        val current = snapshot.clocks[doc] ?: 0L
        val counter = if (maxOf(current, maxCounter) < HxSettingsContract.MAX_SAFE_COUNTER) {
            maxOf(current, maxCounter) + 1
        } else {
            HxSettingsContract.MAX_SAFE_COUNTER
        }
        return HxStamp(counter, snapshot.writerId)
    }

    private fun publish(snapshot: HxLocalSnapshot) {
        _appearance.value = displayAppearance(snapshot)
        _pins.value = snapshot.pins
        _agentOverrides.value = displayAgentOverrides(snapshot)
        val ordered = displayPinnedOrder(snapshot)
        _pinnedRoomIdsOrdered.value = ordered
        _pinnedRoomIds.value = ordered.toSet()
        val hasLegacy = snapshot.legacyAppearance?.isEmpty == false ||
            snapshot.legacyPins?.isEmpty == false ||
            !snapshot.legacyAgentOverrides.isNullOrEmpty()
        _pendingWrites.value = snapshot.dirty.values.any { it } ||
            snapshot.pendingEcho.isNotEmpty() ||
            hasLegacy
    }

    private fun displayAppearance(snapshot: HxLocalSnapshot): HxAppearance {
        var doc = snapshot.appearance
        val legacy = snapshot.legacyAppearance ?: return doc
        val legacyStamp = HxStamp(0L, "legacy")
        HxSettingsContract.normalizeColor(legacy.accentColor)?.let { color ->
            if (doc.accentColor == null) doc = doc.copy(accentColor = HxStamped(color, legacyStamp))
        }
        HxSettingsContract.normalizeColor(legacy.sentBubbleColor)?.let { color ->
            if (doc.sentBubbleColor == null) doc = doc.copy(sentBubbleColor = HxStamped(color, legacyStamp))
        }
        HxSettingsContract.normalizeColor(legacy.receivedBubbleColor)?.let { color ->
            if (doc.receivedBubbleColor == null) doc = doc.copy(receivedBubbleColor = HxStamped(color, legacyStamp))
        }
        HxSettingsContract.clampRadius(legacy.bubbleRadiusDp)?.let { radius ->
            if (doc.bubbleRadius == null) doc = doc.copy(bubbleRadius = HxStamped(radius, legacyStamp))
        }
        return doc
    }

    private fun displayAgentOverrides(snapshot: HxLocalSnapshot): Map<String, Boolean?> {
        val result = (snapshot.legacyAgentOverrides ?: emptyMap()).toMutableMap()
        snapshot.agentOverrides.entries.forEach { (roomId, entry) ->
            val value = entry.value
            if (value == null) result.remove(roomId) else result[roomId] = value
        }
        return result
    }

    private fun displayPinnedOrder(snapshot: HxLocalSnapshot): List<String> {
        val result = LinkedHashSet<String>()
        val legacyOrder = snapshot.legacyPins?.let { legacy ->
            legacyOrderedRoomIds(legacy) ?: legacy.unordered?.sorted().orEmpty()
        }.orEmpty()
        legacyOrder.forEach { roomId ->
            if (roomId !in snapshot.pins.entries) {
                result.add(roomId)
            }
        }
        snapshot.pins.pinnedRoomIdsOrdered().forEach { roomId ->
            result.add(roomId)
        }
        return result.toList()
    }

    private fun newWriterId(): String = UUID.randomUUID().toString().replace("-", "")

    private interface DocumentAdapter<D> {
        val document: HxDocument
        fun empty(): D
        fun parse(raw: String?): HxParseResult<D>
        fun encode(document: D): String
        fun merge(first: D, second: D): D
        fun maxCounter(document: D): Long
        fun get(snapshot: HxLocalSnapshot): D
        fun set(snapshot: HxLocalSnapshot, document: D): HxLocalSnapshot
        fun legacyReady(snapshot: HxLocalSnapshot): Boolean
        fun resolveLegacy(
            snapshot: HxLocalSnapshot,
            merged: D,
            issueStamp: () -> HxStamp,
        ): D
        fun clearLegacy(snapshot: HxLocalSnapshot): HxLocalSnapshot
    }

    private val appearanceAdapter: DocumentAdapter<HxAppearance> = object : DocumentAdapter<HxAppearance> {
        override val document = HxDocument.APPEARANCE
        override fun empty() = HxAppearance()
        override fun parse(raw: String?) = parseHxAppearance(raw)
        override fun encode(document: HxAppearance) = encodeHxAppearance(document)
        override fun merge(first: HxAppearance, second: HxAppearance) =
            io.element.android.libraries.hxsettings.api.mergeHxAppearance(first, second)
        override fun maxCounter(document: HxAppearance) = document.maxCounter()
        override fun get(snapshot: HxLocalSnapshot) = snapshot.appearance
        override fun set(snapshot: HxLocalSnapshot, document: HxAppearance) = snapshot.copy(appearance = document)
        override fun legacyReady(snapshot: HxLocalSnapshot) = true
        override fun resolveLegacy(
            snapshot: HxLocalSnapshot,
            merged: HxAppearance,
            issueStamp: () -> HxStamp,
        ): HxAppearance {
            val legacy = snapshot.legacyAppearance ?: return merged
            if (legacy.isEmpty) return merged
            return migrateLegacyAppearance(merged, legacy, issueStamp)
        }
        override fun clearLegacy(snapshot: HxLocalSnapshot) = snapshot.copy(legacyAppearance = null)
    }

    private val pinsAdapter: DocumentAdapter<HxPins> = object : DocumentAdapter<HxPins> {
        override val document = HxDocument.PINS
        override fun empty() = HxPins()
        override fun parse(raw: String?) = parseHxPins(raw)
        override fun encode(document: HxPins) = encodeHxPins(document)
        override fun merge(first: HxPins, second: HxPins) =
            io.element.android.libraries.hxsettings.api.mergeHxPins(first, second)
        override fun maxCounter(document: HxPins) = document.maxCounter()
        override fun get(snapshot: HxLocalSnapshot) = snapshot.pins
        override fun set(snapshot: HxLocalSnapshot, document: HxPins) = snapshot.copy(pins = document)
        override fun legacyReady(snapshot: HxLocalSnapshot): Boolean {
            val legacy = snapshot.legacyPins ?: return true
            if (legacy.isEmpty) return true
            return legacyOrderedRoomIds(legacy) != null
        }
        override fun resolveLegacy(
            snapshot: HxLocalSnapshot,
            merged: HxPins,
            issueStamp: () -> HxStamp,
        ): HxPins {
            val legacy = snapshot.legacyPins ?: return merged
            if (legacy.isEmpty) return merged
            val ordered = legacyOrderedRoomIds(legacy) ?: return merged
            return migrateLegacyPins(merged, ordered, issueStamp)
        }
        override fun clearLegacy(snapshot: HxLocalSnapshot) = snapshot.copy(legacyPins = null)
    }

    private val agentsAdapter: DocumentAdapter<HxAgentOverrides> = object : DocumentAdapter<HxAgentOverrides> {
        override val document = HxDocument.AGENTS
        override fun empty() = HxAgentOverrides()
        override fun parse(raw: String?) = parseHxAgentOverrides(raw)
        override fun encode(document: HxAgentOverrides) = encodeHxAgentOverrides(document)
        override fun merge(first: HxAgentOverrides, second: HxAgentOverrides) =
            io.element.android.libraries.hxsettings.api.mergeHxAgentOverrides(first, second)
        override fun maxCounter(document: HxAgentOverrides) = document.maxCounter()
        override fun get(snapshot: HxLocalSnapshot) = snapshot.agentOverrides
        override fun set(snapshot: HxLocalSnapshot, document: HxAgentOverrides) =
            snapshot.copy(agentOverrides = document)
        override fun legacyReady(snapshot: HxLocalSnapshot) = true
        override fun resolveLegacy(
            snapshot: HxLocalSnapshot,
            merged: HxAgentOverrides,
            issueStamp: () -> HxStamp,
        ): HxAgentOverrides {
            val legacy = snapshot.legacyAgentOverrides ?: return merged
            if (legacy.isEmpty()) return merged
            return migrateLegacyAgentOverrides(merged, legacy, issueStamp)
        }
        override fun clearLegacy(snapshot: HxLocalSnapshot) = snapshot.copy(legacyAgentOverrides = null)
    }

    private fun HxDocument.eventType(): String = when (this) {
        HxDocument.APPEARANCE -> HxSettingsContract.EVENT_TYPE_APPEARANCE
        HxDocument.PINS -> HxSettingsContract.EVENT_TYPE_PINS
        HxDocument.AGENTS -> HxSettingsContract.EVENT_TYPE_AGENT_OVERRIDES
    }

    internal companion object {
        const val PENDING_ECHO_GRACE_MS = 60_000L
        private val legacyImportMutex = Mutex()
    }
}
