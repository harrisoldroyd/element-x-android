/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.hxsettings.impl

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.hxsettings.api.HxAccountDataSource
import io.element.android.libraries.hxsettings.api.HxAgentOverride
import io.element.android.libraries.hxsettings.api.HxLegacyAppearance
import io.element.android.libraries.hxsettings.api.HxLegacyPins
import io.element.android.libraries.hxsettings.api.HxLegacySnapshot
import io.element.android.libraries.hxsettings.api.HxParseResult
import io.element.android.libraries.hxsettings.api.HxPinEntry
import io.element.android.libraries.hxsettings.api.HxSettingsContract
import io.element.android.libraries.hxsettings.api.HxStamp
import io.element.android.libraries.hxsettings.api.HxStamped
import io.element.android.libraries.hxsettings.api.parseHxAgentOverrides
import io.element.android.libraries.hxsettings.api.parseHxAppearance
import io.element.android.libraries.hxsettings.api.parseHxPins
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Test

class DefaultHxSettingsRepositoryTest {
    private class InMemoryLocalStore(var snapshot: HxLocalSnapshot = HxLocalSnapshot()) : HxLocalStore {
        var failWrites = false
        override fun read(): HxLocalSnapshot = snapshot
        override fun write(snapshot: HxLocalSnapshot): Boolean {
            if (failWrites) return false
            this.snapshot = snapshot
            return true
        }
    }

    private class FakeHxLegacySource(var snapshot: HxLegacySnapshot = HxLegacySnapshot()) : HxLegacySource {
        var clearCount = 0
        override fun read(): HxLegacySnapshot = snapshot
        override fun clear() {
            clearCount += 1
            snapshot = HxLegacySnapshot()
        }
    }

    private class FakeHxLegacyClaimStore(var claim: HxLegacyClaim = HxLegacyClaim()) : HxLegacyClaimStore {
        var failWrites = false
        var failWhenCopied = false
        override fun read(): HxLegacyClaim = claim
        override fun write(claim: HxLegacyClaim): Boolean {
            if (failWrites || failWhenCopied && claim.copied) return false
            this.claim = claim
            return true
        }
    }

    private class FakeHxAccountDataSource(
        val data: MutableMap<String, String?> = mutableMapOf(),
    ) : HxAccountDataSource {
        var failReads = false
        var failWrites = false
        var updateOnSet = true
        var setCount = 0
        var getCount = 0
        var getGate: CompletableDeferred<Unit>? = null
        var throwAfterSetEventType: String? = null

        override suspend fun getAccountData(eventType: String): Result<String?> {
            getCount += 1
            if (failReads) return Result.failure(IllegalStateException("offline"))
            val gate = getGate
            if (gate != null) {
                getGate = null
                gate.await()
            }
            return Result.success(data[eventType])
        }

        override suspend fun setAccountData(eventType: String, content: String): Result<Unit> {
            setCount += 1
            if (failWrites) return Result.failure(IllegalStateException("offline"))
            if (updateOnSet) data[eventType] = content
            if (throwAfterSetEventType == eventType) {
                throwAfterSetEventType = null
                throw CancellationException("injected cancellation")
            }
            return Result.success(Unit)
        }
    }

    private var now = 1_000_000L

    private fun createRepository(
        userId: String = "@alice:example.org",
        store: InMemoryLocalStore = InMemoryLocalStore(),
        claimStore: FakeHxLegacyClaimStore = FakeHxLegacyClaimStore(),
        legacySource: FakeHxLegacySource = FakeHxLegacySource(),
    ) = DefaultHxSettingsRepository(
        sessionUserId = userId,
        store = store,
        claimStore = claimStore,
        legacySource = legacySource,
        nowMillis = { now },
        ioDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun `local edits persist across restart while offline and keep pending state`() = runTest {
        val store = InMemoryLocalStore()
        val first = createRepository(store = store)

        first.setAccentColor("#0dbd8b")
        first.setBubbleRadius(99f)
        first.setPinned("!a:example.org", true)
        first.setPinned("!b:example.org", true)
        first.setPinned("!a:example.org", false)
        first.setAgentOverride("!c:example.org", true)

        assertThat(first.appearance.value.effectiveAccentColor()).isEqualTo("#0DBD8B")
        assertThat(first.appearance.value.effectiveBubbleRadiusDp()).isEqualTo(24f)
        assertThat(first.pinnedRoomIdsOrdered.value).containsExactly("!b:example.org")
        assertThat(first.agentOverrides.value["!c:example.org"]).isTrue()
        assertThat(first.pendingWrites.value).isTrue()

        val restarted = createRepository(store = store)
        assertThat(restarted.appearance.value.effectiveAccentColor()).isEqualTo("#0DBD8B")
        assertThat(restarted.pinnedRoomIdsOrdered.value).containsExactly("!b:example.org")
        assertThat(restarted.agentOverrides.value["!c:example.org"]).isTrue()
        assertThat(restarted.pendingWrites.value).isTrue()
        assertThat(restarted.pins.value.entries["!a:example.org"]?.present).isFalse()
    }

    @Test
    fun `offline write failure retries and uploads all three documents`() = runTest {
        val source = FakeHxAccountDataSource().apply { failWrites = true }
        val repository = createRepository()
        repository.setAccentColor("#0DBD8B")
        repository.setPinned("!a:example.org", true)
        repository.setAgentOverride("!b:example.org", false)

        repository.syncWithRemote(source)
        assertThat(source.data).isEmpty()
        assertThat(repository.pendingWrites.value).isTrue()

        source.failWrites = false
        repository.syncWithRemote(source)

        assertThat(source.data.keys).containsExactly(
            HxSettingsContract.EVENT_TYPE_APPEARANCE,
            HxSettingsContract.EVENT_TYPE_PINS,
            HxSettingsContract.EVENT_TYPE_AGENT_OVERRIDES,
        )
        val appearance = parseHxAppearance(source.data[HxSettingsContract.EVENT_TYPE_APPEARANCE])
        assertThat(appearance).isInstanceOf(HxParseResult.Valid::class.java)
        assertThat((appearance as HxParseResult.Valid).document.effectiveAccentColor()).isEqualTo("#0DBD8B")

        val pins = parseHxPins(source.data[HxSettingsContract.EVENT_TYPE_PINS]) as HxParseResult.Valid
        assertThat(pins.document.pinnedRoomIdsOrdered()).containsExactly("!a:example.org")

        val agents = parseHxAgentOverrides(source.data[HxSettingsContract.EVENT_TYPE_AGENT_OVERRIDES]) as HxParseResult.Valid
        assertThat(agents.document.entries["!b:example.org"]?.value).isFalse()
    }

    @Test
    fun `successful upload waits for echo and does not blindly re-upload stale cache`() = runTest {
        val source = FakeHxAccountDataSource().apply { updateOnSet = false }
        val repository = createRepository()
        repository.setAccentColor("#0DBD8B")

        repository.syncWithRemote(source)
        assertThat(source.setCount).isEqualTo(1)
        assertThat(repository.appearance.value.effectiveAccentColor()).isEqualTo("#0DBD8B")
        assertThat(repository.pendingWrites.value).isTrue()

        now += 1_000L
        repository.syncWithRemote(source)
        assertThat(source.setCount).isEqualTo(1)

        // A changed remote snapshot (echo or another device write) clears the pending marker.
        source.updateOnSet = true
        source.data[HxSettingsContract.EVENT_TYPE_APPEARANCE] =
            """{"schema":1,"accentColor":{"value":"#0DBD8B","stamp":[999,"remote"]}}"""
        repository.syncWithRemote(source)
        assertThat(source.setCount).isEqualTo(1)
        assertThat(repository.appearance.value.effectiveAccentColor()).isEqualTo("#0DBD8B")
        assertThat(repository.pendingWrites.value).isFalse()
    }

    @Test
    fun `echo grace expiry repairs a lost upload`() = runTest {
        val source = FakeHxAccountDataSource().apply { updateOnSet = false }
        val repository = createRepository()
        repository.setAccentColor("#0DBD8B")
        repository.syncWithRemote(source)
        assertThat(source.setCount).isEqualTo(1)

        now += DefaultHxSettingsRepository.PENDING_ECHO_GRACE_MS + 1
        source.updateOnSet = true
        repository.syncWithRemote(source)
        assertThat(source.setCount).isEqualTo(2)
        assertThat(source.data[HxSettingsContract.EVENT_TYPE_APPEARANCE]).isNotNull()
    }

    @Test
    fun `malformed or newer remote schema is never overwritten`() = runTest {
        val newer = """{"schema":2,"accentColor":{"value":"#000000","stamp":[1,"future"]}}"""
        val source = FakeHxAccountDataSource(mutableMapOf(HxSettingsContract.EVENT_TYPE_APPEARANCE to newer))
        val repository = createRepository()
        repository.setAccentColor("#0DBD8B")

        repository.syncWithRemote(source)

        assertThat(source.data[HxSettingsContract.EVENT_TYPE_APPEARANCE]).isEqualTo(newer)
        assertThat(source.setCount).isEqualTo(0)
        assertThat(repository.appearance.value.effectiveAccentColor()).isEqualTo("#0DBD8B")
        assertThat(repository.pendingWrites.value).isTrue()
    }

    @Test
    fun `remote read failure leaves local pending`() = runTest {
        val source = FakeHxAccountDataSource().apply { failReads = true }
        val repository = createRepository()
        repository.setAccentColor("#0DBD8B")

        repository.syncWithRemote(source)

        assertThat(source.setCount).isEqualTo(0)
        assertThat(repository.pendingWrites.value).isTrue()
    }

    @Test
    fun `concurrent pins merge, preserve tombstones and upload repair document`() = runTest {
        val remote = """
            {
              "schema": 1,
              "pins": {
                "!a:example.org": {"present": true, "stamp": [5, "remote"]},
                "!b:example.org": {"present": false, "stamp": [6, "remote"]}
              }
            }
        """.trimIndent()
        val source = FakeHxAccountDataSource(mutableMapOf(HxSettingsContract.EVENT_TYPE_PINS to remote))
        val repository = createRepository()
        repository.setPinned("!c:example.org", true)

        repository.syncWithRemote(source)

        val uploaded = parseHxPins(source.data[HxSettingsContract.EVENT_TYPE_PINS]) as HxParseResult.Valid
        assertThat(uploaded.document.entries.keys).containsExactly("!a:example.org", "!b:example.org", "!c:example.org")
        assertThat(uploaded.document.entries["!a:example.org"]).isEqualTo(HxPinEntry(true, HxStamp(5, "remote")))
        assertThat(uploaded.document.entries["!b:example.org"]).isEqualTo(HxPinEntry(false, HxStamp(6, "remote")))
        assertThat(uploaded.document.entries["!c:example.org"]?.present).isTrue()
        assertThat(repository.pins.value.entries["!b:example.org"]?.present).isFalse()
    }

    @Test
    fun `legacy import is claimed once, durable before clearing, and syncs all sections`() = runTest {
        val legacy = HxLegacySnapshot(
            appearance = HxLegacyAppearance(accentColor = "#112233", sentBubbleColor = "#445566", bubbleRadiusDp = 7f),
            pins = HxLegacyPins(ordered = listOf("!p1:example.org", "!p2:example.org")),
            agentOverrides = mapOf("!ai:example.org" to true, "!human:example.org" to false),
        )
        val claimStore = FakeHxLegacyClaimStore()
        val store = InMemoryLocalStore()
        val legacySource = FakeHxLegacySource(legacy)
        val repository = createRepository(store = store, claimStore = claimStore, legacySource = legacySource)

        repository.importLegacyIfOwner(allowClaim = true)

        assertThat(legacySource.clearCount).isEqualTo(1)
        assertThat(claimStore.claim).isEqualTo(HxLegacyClaim("@alice:example.org", copied = true))
        assertThat(store.snapshot.legacyImported).isTrue()
        assertThat(store.snapshot.legacyAppearance).isNotNull()
        assertThat(repository.appearance.value.effectiveAccentColor()).isEqualTo("#112233")
        assertThat(repository.pinnedRoomIdsOrdered.value).containsExactly("!p1:example.org", "!p2:example.org").inOrder()
        assertThat(repository.agentOverrides.value).containsExactly("!ai:example.org", true, "!human:example.org", false)
        assertThat(repository.pendingWrites.value).isTrue()

        val source = FakeHxAccountDataSource()
        repository.syncWithRemote(source)
        val appearance = (parseHxAppearance(source.data[HxSettingsContract.EVENT_TYPE_APPEARANCE]) as HxParseResult.Valid).document
        assertThat(appearance.effectiveAccentColor()).isEqualTo("#112233")
        assertThat(appearance.effectiveSentBubbleColor()).isEqualTo("#445566")
        assertThat(appearance.effectiveBubbleRadiusDp()).isEqualTo(7f)
        val pins = (parseHxPins(source.data[HxSettingsContract.EVENT_TYPE_PINS]) as HxParseResult.Valid).document
        assertThat(pins.pinnedRoomIdsOrdered()).containsExactly("!p1:example.org", "!p2:example.org").inOrder()
        val agents = (parseHxAgentOverrides(source.data[HxSettingsContract.EVENT_TYPE_AGENT_OVERRIDES]) as HxParseResult.Valid).document
        assertThat(agents.entries["!ai:example.org"]?.value).isTrue()
        assertThat(agents.entries["!human:example.org"]?.value).isFalse()
    }

    @Test
    fun `non-owner accounts never import legacy data`() = runTest {
        val legacySource = FakeHxLegacySource(
            HxLegacySnapshot(pins = HxLegacyPins(ordered = listOf("!private:example.org")))
        )
        val claimStore = FakeHxLegacyClaimStore(HxLegacyClaim(ownerUserId = "@alice:example.org", copied = false))
        val repository = createRepository(
            userId = "@bob:example.org",
            claimStore = claimStore,
            legacySource = legacySource,
        )

        repository.importLegacyIfOwner(allowClaim = true)

        assertThat(repository.pins.value.entries).isEmpty()
        assertThat(legacySource.clearCount).isEqualTo(0)
        assertThat(claimStore.claim.ownerUserId).isEqualTo("@alice:example.org")
        assertThat(repository.pendingWrites.value).isFalse()
    }

    @Test
    fun `unclaimed legacy data waits until an account is allowed to claim`() = runTest {
        val legacySource = FakeHxLegacySource(
            HxLegacySnapshot(appearance = HxLegacyAppearance(accentColor = "#112233"))
        )
        val claimStore = FakeHxLegacyClaimStore()
        val repository = createRepository(claimStore = claimStore, legacySource = legacySource)

        repository.importLegacyIfOwner(allowClaim = false)
        assertThat(claimStore.claim.ownerUserId).isNull()
        assertThat(repository.appearance.value.effectiveAccentColor()).isNull()
        assertThat(legacySource.clearCount).isEqualTo(0)

        repository.importLegacyIfOwner(allowClaim = true)
        assertThat(claimStore.claim.ownerUserId).isEqualTo("@alice:example.org")
        assertThat(repository.appearance.value.effectiveAccentColor()).isEqualTo("#112233")
        assertThat(legacySource.clearCount).isEqualTo(1)
    }

    @Test
    fun `legacy merge lets remote win including tombstones and fills only absent entries`() = runTest {
        val remoteAppearance = """
            {
              "schema": 1,
              "accentColor": {"value": null, "stamp": [5, "remote"]},
              "bubbleRadius": {"value": 3, "stamp": [6, "remote"]}
            }
        """.trimIndent()
        val remotePins = """
            {
              "schema": 1,
              "pins": {
                "!p1:example.org": {"present": false, "stamp": [5, "remote"]},
                "!z:example.org": {"present": true, "stamp": [6, "remote"]}
              }
            }
        """.trimIndent()
        val remoteAgents = """
            {
              "schema": 1,
              "overrides": {
                "!both:example.org": {"value": false, "stamp": [5, "remote"]}
              }
            }
        """.trimIndent()
        val source = FakeHxAccountDataSource(
            mutableMapOf(
                HxSettingsContract.EVENT_TYPE_APPEARANCE to remoteAppearance,
                HxSettingsContract.EVENT_TYPE_PINS to remotePins,
                HxSettingsContract.EVENT_TYPE_AGENT_OVERRIDES to remoteAgents,
            )
        )
        val legacy = HxLegacySnapshot(
            appearance = HxLegacyAppearance(accentColor = "#112233", sentBubbleColor = "#445566", bubbleRadiusDp = 20f),
            pins = HxLegacyPins(ordered = listOf("!p1:example.org", "!p2:example.org")),
            agentOverrides = mapOf("!both:example.org" to true, "!ai:example.org" to true),
        )
        val repository = createRepository(legacySource = FakeHxLegacySource(legacy))
        repository.importLegacyIfOwner(allowClaim = true)

        repository.syncWithRemote(source)

        val appearance = (parseHxAppearance(source.data[HxSettingsContract.EVENT_TYPE_APPEARANCE]) as HxParseResult.Valid).document
        assertThat(appearance.accentColor?.value).isNull()
        assertThat(appearance.sentBubbleColor?.value).isEqualTo("#445566")
        assertThat(appearance.bubbleRadius?.value).isEqualTo(3f)

        val pins = (parseHxPins(source.data[HxSettingsContract.EVENT_TYPE_PINS]) as HxParseResult.Valid).document
        assertThat(pins.entries["!p1:example.org"]).isEqualTo(HxPinEntry(false, HxStamp(5, "remote")))
        assertThat(pins.entries["!p2:example.org"]?.present).isTrue()
        assertThat(pins.entries["!p2:example.org"]?.stamp?.counter).isGreaterThan(6L)
        assertThat(pins.pinnedRoomIdsOrdered()).containsExactly("!z:example.org", "!p2:example.org").inOrder()

        val agents = (parseHxAgentOverrides(source.data[HxSettingsContract.EVENT_TYPE_AGENT_OVERRIDES]) as HxParseResult.Valid).document
        assertThat(agents.entries["!both:example.org"]).isEqualTo(HxAgentOverride(false, HxStamp(5, "remote")))
        assertThat(agents.entries["!ai:example.org"]?.value).isTrue()
    }

    @Test
    fun `unordered legacy pins wait for room list order before syncing`() = runTest {
        val source = FakeHxAccountDataSource(
            mutableMapOf(
                HxSettingsContract.EVENT_TYPE_PINS to
                    """{"schema":1,"pins":{"!z:example.org":{"present":true,"stamp":[2,"remote"]}}}"""
            )
        )
        val legacy = HxLegacySnapshot(pins = HxLegacyPins(unordered = setOf("!a:example.org", "!b:example.org")))
        val repository = createRepository(legacySource = FakeHxLegacySource(legacy))
        repository.importLegacyIfOwner(allowClaim = true)

        repository.syncWithRemote(source)

        val beforeOrder = (parseHxPins(source.data[HxSettingsContract.EVENT_TYPE_PINS]) as HxParseResult.Valid).document
        assertThat(beforeOrder.entries.keys).containsExactly("!z:example.org")
        assertThat(repository.pendingWrites.value).isTrue()

        repository.ensurePinOrder(listOf("!b:example.org", "!a:example.org"))
        assertThat(repository.pinnedRoomIdsOrdered.value)
            .containsExactly("!b:example.org", "!a:example.org", "!z:example.org")
            .inOrder()

        repository.syncWithRemote(source)
        val afterOrder = (parseHxPins(source.data[HxSettingsContract.EVENT_TYPE_PINS]) as HxParseResult.Valid).document
        assertThat(afterOrder.pinnedRoomIdsOrdered())
            .containsExactly("!z:example.org", "!b:example.org", "!a:example.org")
            .inOrder()
        assertThat(afterOrder.entries["!b:example.org"]?.stamp?.counter).isEqualTo(3L)
        assertThat(afterOrder.entries["!a:example.org"]?.stamp?.counter).isEqualTo(4L)
    }

    @Test
    fun `remote edit after sync wins by stamp and local edit gets a higher stamp`() = runTest {
        val source = FakeHxAccountDataSource()
        val repository = createRepository()
        repository.setAccentColor("#0DBD8B")
        repository.syncWithRemote(source)
        repository.syncWithRemote(source)

        source.data[HxSettingsContract.EVENT_TYPE_APPEARANCE] =
            """{"schema":1,"accentColor":{"value":"#123456","stamp":[50,"remote"]}}"""
        repository.syncWithRemote(source)
        assertThat(repository.appearance.value.effectiveAccentColor()).isEqualTo("#123456")

        repository.setAccentColor("#ABCDEF")
        val localStamp = repository.appearance.value.accentColor!!.stamp
        assertThat(localStamp.counter).isGreaterThan(50L)

        repository.syncWithRemote(source)
        val uploaded = (parseHxAppearance(source.data[HxSettingsContract.EVENT_TYPE_APPEARANCE]) as HxParseResult.Valid).document
        assertThat(uploaded.effectiveAccentColor()).isEqualTo("#ABCDEF")
        assertThat(uploaded.accentColor?.stamp?.counter).isGreaterThan(50L)
    }

    @Test
    fun `headless defaults and explicit null colors create tombstones`() = runTest {
        val source = FakeHxAccountDataSource()
        val repository = createRepository()
        repository.setAccentColor("#0DBD8B")
        repository.syncWithRemote(source)
        repository.syncWithRemote(source)

        repository.setAccentColor(null)
        repository.syncWithRemote(source)

        val appearance = (parseHxAppearance(source.data[HxSettingsContract.EVENT_TYPE_APPEARANCE]) as HxParseResult.Valid).document
        assertThat(appearance.accentColor).isEqualTo(HxStamped<String?>(null, appearance.accentColor!!.stamp))
        assertThat(appearance.effectiveAccentColor()).isNull()
        assertThat(appearance.accentColor).isNotNull()
    }

    @Test
    fun `legacy import retains legacy keys when account copy write fails and retries cleanly`() = runTest {
        val legacy = HxLegacySnapshot(appearance = HxLegacyAppearance(accentColor = "#112233"))
        val store = InMemoryLocalStore().apply { failWrites = true }
        val claimStore = FakeHxLegacyClaimStore()
        val legacySource = FakeHxLegacySource(legacy)
        val repository = createRepository(store = store, claimStore = claimStore, legacySource = legacySource)

        repository.importLegacyIfOwner(allowClaim = true)

        assertThat(store.snapshot.legacyImported).isFalse()
        assertThat(legacySource.clearCount).isEqualTo(0)
        assertThat(legacySource.snapshot.isEmpty).isFalse()
        assertThat(claimStore.claim).isEqualTo(HxLegacyClaim("@alice:example.org", copied = false))
        assertThat(repository.appearance.value.effectiveAccentColor()).isNull()

        store.failWrites = false
        repository.importLegacyIfOwner(allowClaim = true)

        assertThat(store.snapshot.legacyImported).isTrue()
        assertThat(legacySource.clearCount).isEqualTo(1)
        assertThat(claimStore.claim).isEqualTo(HxLegacyClaim("@alice:example.org", copied = true))
        assertThat(repository.appearance.value.effectiveAccentColor()).isEqualTo("#112233")
    }

    @Test
    fun `legacy claim is not marked copied and legacy keys are kept until claim write succeeds`() = runTest {
        val legacy = HxLegacySnapshot(appearance = HxLegacyAppearance(accentColor = "#112233"))
        val store = InMemoryLocalStore()
        val claimStore = FakeHxLegacyClaimStore().apply { failWhenCopied = true }
        val legacySource = FakeHxLegacySource(legacy)
        val repository = createRepository(store = store, claimStore = claimStore, legacySource = legacySource)

        repository.importLegacyIfOwner(allowClaim = true)

        assertThat(store.snapshot.legacyImported).isTrue()
        assertThat(repository.appearance.value.effectiveAccentColor()).isEqualTo("#112233")
        assertThat(claimStore.claim).isEqualTo(HxLegacyClaim("@alice:example.org", copied = false))
        assertThat(legacySource.clearCount).isEqualTo(0)
        assertThat(legacySource.snapshot.isEmpty).isFalse()

        claimStore.failWhenCopied = false
        repository.importLegacyIfOwner(allowClaim = true)

        assertThat(claimStore.claim).isEqualTo(HxLegacyClaim("@alice:example.org", copied = true))
        assertThat(legacySource.clearCount).isEqualTo(1)
    }

    @Test
    @Suppress("SuspendFunSwallowedCancellation") // This test verifies that cancellation is propagated.
    fun `migration stamps are durable before upload so cancellation cannot reuse a counter`() = runTest {
        val legacy = HxLegacySnapshot(appearance = HxLegacyAppearance(accentColor = "#FFFFFF"))
        val store = InMemoryLocalStore()
        val repository = createRepository(store = store, legacySource = FakeHxLegacySource(legacy))
        repository.importLegacyIfOwner(allowClaim = true)
        val source = FakeHxAccountDataSource().apply {
            throwAfterSetEventType = HxSettingsContract.EVENT_TYPE_APPEARANCE
        }

        val exception = try {
            repository.syncWithRemote(source)
            null
        } catch (e: CancellationException) {
            e
        }

        assertThat(exception).isInstanceOf(CancellationException::class.java)
        assertThat(source.data[HxSettingsContract.EVENT_TYPE_APPEARANCE]).isNotNull()
        assertThat(store.snapshot.clocks[HxDocument.APPEARANCE]).isEqualTo(1L)

        val restarted = createRepository(store = store)
        assertThat(restarted.appearance.value.effectiveAccentColor()).isEqualTo("#FFFFFF")
        restarted.setAccentColor("#000000")
        assertThat(restarted.appearance.value.accentColor?.stamp?.counter).isEqualTo(2L)

        restarted.syncWithRemote(source)
        val uploaded = (parseHxAppearance(source.data[HxSettingsContract.EVENT_TYPE_APPEARANCE]) as HxParseResult.Valid).document
        assertThat(uploaded.effectiveAccentColor()).isEqualTo("#000000")
        assertThat(uploaded.accentColor?.stamp?.counter).isEqualTo(2L)
    }

    @Test
    fun `local edit persists and reconciles while sync network call is in flight`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val source = FakeHxAccountDataSource().apply { getGate = gate }
        val repository = createRepository()

        val sync = async(Dispatchers.Unconfined) { repository.syncWithRemote(source) }
        assertThat(source.getCount).isEqualTo(1)

        repository.setAccentColor("#0DBD8B")
        assertThat(repository.appearance.value.effectiveAccentColor()).isEqualTo("#0DBD8B")

        gate.complete(Unit)
        sync.await()

        val uploaded = (parseHxAppearance(source.data[HxSettingsContract.EVENT_TYPE_APPEARANCE]) as HxParseResult.Valid).document
        assertThat(uploaded.effectiveAccentColor()).isEqualTo("#0DBD8B")
        assertThat(source.setCount).isEqualTo(1)
    }

    @Test
    fun `pin order received before legacy import resolves immediately and syncs without another room emission`() = runTest {
        val source = FakeHxAccountDataSource()
        val legacy = HxLegacySnapshot(
            pins = HxLegacyPins(unordered = setOf("!a:example.org", "!b:example.org")),
        )
        val repository = createRepository(legacySource = FakeHxLegacySource(legacy))

        repository.ensurePinOrder(listOf("!b:example.org", "!a:example.org"))
        assertThat(repository.pinnedRoomIdsOrdered.value).isEmpty()

        repository.importLegacyIfOwner(allowClaim = true)
        assertThat(repository.pinnedRoomIdsOrdered.value)
            .containsExactly("!b:example.org", "!a:example.org")
            .inOrder()

        repository.syncWithRemote(source)
        val uploaded = (parseHxPins(source.data[HxSettingsContract.EVENT_TYPE_PINS]) as HxParseResult.Valid).document
        assertThat(uploaded.pinnedRoomIdsOrdered())
            .containsExactly("!b:example.org", "!a:example.org")
            .inOrder()
    }
}
