/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.hxsettings.impl

import com.google.common.truth.Truth.assertThat
import io.element.android.libraries.core.coroutine.CoroutineDispatchers
import io.element.android.libraries.hxsettings.api.HxActiveSettings
import io.element.android.libraries.hxsettings.api.HxAppearance
import io.element.android.libraries.hxsettings.api.HxPins
import io.element.android.libraries.hxsettings.api.HxSettingsRepository
import io.element.android.libraries.hxsettings.api.HxSettingsRepositoryFactory
import io.element.android.libraries.hxsettings.api.HxStamp
import io.element.android.libraries.hxsettings.api.HxStamped
import io.element.android.libraries.hxsettings.api.InMemoryHxSettingsRepository
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.sessionstorage.api.SessionData
import io.element.android.libraries.sessionstorage.api.SessionStore
import io.element.android.libraries.sessionstorage.test.InMemorySessionStore
import io.element.android.libraries.sessionstorage.test.aSessionData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class DefaultHxSettingsRuntimeTest {
    private class FlakySessionStore(
        var latest: SessionData?,
        var failuresRemaining: Int = 0,
    ) : SessionStore by InMemorySessionStore() {
        override suspend fun getLatestSession(): SessionData? {
            if (failuresRemaining > 0) {
                failuresRemaining -= 1
                throw IllegalStateException("session storage unavailable")
            }
            return latest
        }
    }

    private class RecordingRepository : HxSettingsRepository {
        val imports = mutableListOf<Boolean>()
        private val appearanceState = MutableStateFlow(HxAppearance())
        override val appearance: StateFlow<HxAppearance> = appearanceState.asStateFlow()
        private val pinsState = MutableStateFlow(HxPins())
        override val pins: StateFlow<HxPins> = pinsState.asStateFlow()
        override val pinnedRoomIdsOrdered: StateFlow<List<String>> = MutableStateFlow(emptyList())
        override val pinnedRoomIds: StateFlow<Set<String>> = MutableStateFlow(emptySet())
        override val agentOverrides: StateFlow<Map<String, Boolean?>> = MutableStateFlow(emptyMap())
        override val pendingWrites: StateFlow<Boolean> = MutableStateFlow(false)
        override val syncRequests: Flow<Unit> = emptyFlow()
        override suspend fun setAccentColor(color: String?) = Unit
        override suspend fun setSentBubbleColor(color: String?) = Unit
        override suspend fun setReceivedBubbleColor(color: String?) = Unit
        override suspend fun setBubbleRadius(radiusDp: Float) = Unit
        override suspend fun setPinned(roomId: String, isPinned: Boolean) = Unit
        override suspend fun ensurePinOrder(displayedRoomIds: List<String>) = Unit
        override suspend fun setAgentOverride(roomId: String, enabled: Boolean?) = Unit
        override suspend fun importLegacyIfOwner(allowClaim: Boolean) {
            imports += allowClaim
        }
        override suspend fun syncWithRemote(source: io.element.android.libraries.hxsettings.api.HxAccountDataSource) = Unit
    }

    @Test
    fun `ownership lookup failure fails closed and retries before authorizing a claim`() = runTest {
        val repository = RecordingRepository()
        val sessionStore = FlakySessionStore(
            latest = aSessionData(sessionId = "@alice:example.org"),
            failuresRemaining = 1,
        )

        val job = launch {
            importLegacyWhenOwnershipResolved(
                repository = repository,
                sessionStore = sessionStore,
                sessionId = SessionId("@bob:example.org"),
                retryDelayMs = 1_000L,
            )
        }
        runCurrent()

        assertThat(repository.imports).isEmpty()

        advanceUntilIdle()
        job.join()

        // Bob is not the latest account, so ownership resolves to denied, never to an authorized claim.
        assertThat(repository.imports).containsExactly(false)
    }

    @Test
    fun `ownership resolution distinguishes no session from storage failure`() = runTest {
        val alice = SessionId("@alice:example.org")
        val bob = SessionId("@bob:example.org")
        assertThat(resolveLegacyClaimPermission(FlakySessionStore(latest = null), alice)).isTrue()
        assertThat(resolveLegacyClaimPermission(FlakySessionStore(latest = aSessionData(sessionId = alice.value)), alice)).isTrue()
        assertThat(resolveLegacyClaimPermission(FlakySessionStore(latest = aSessionData(sessionId = alice.value)), bob)).isFalse()
        assertThat(
            resolveLegacyClaimPermission(
                FlakySessionStore(latest = null, failuresRemaining = 1),
                alice,
            )
        ).isNull()
    }

    @Test
    fun `appearanceFlowFor collects the requested session rather than the active account`() = runTest {
        val alice = SessionId("@alice:example.org")
        val bob = SessionId("@bob:example.org")
        val aliceRepository = InMemoryHxSettingsRepository(
            initialAppearance = HxAppearance(
                accentColor = HxStamped("#111111", HxStamp(1, "alice")),
            )
        )
        val bobRepository = InMemoryHxSettingsRepository(
            initialAppearance = HxAppearance(
                accentColor = HxStamped("#222222", HxStamp(1, "bob")),
            )
        )
        val factory = object : HxSettingsRepositoryFactory {
            override fun get(sessionId: SessionId): HxSettingsRepository = when (sessionId) {
                alice -> aliceRepository
                bob -> bobRepository
                else -> error("Unexpected session $sessionId")
            }
        }
        val dispatchers = CoroutineDispatchers(
            io = Dispatchers.Unconfined,
            computation = Dispatchers.Unconfined,
            main = Dispatchers.Unconfined,
        )
        val activeSettings: HxActiveSettings = DefaultHxActiveSettings(
            sessionStore = InMemorySessionStore(),
            repositoryFactory = factory,
            dispatchers = dispatchers,
        )

        assertThat(activeSettings.appearance.value.effectiveAccentColor()).isNull()
        assertThat(activeSettings.appearanceFlowFor(bob).value.effectiveAccentColor()).isEqualTo("#222222")

        bobRepository.setAccentColor("#333333")

        assertThat(activeSettings.appearanceFlowFor(bob).value.effectiveAccentColor()).isEqualTo("#333333")
        assertThat(activeSettings.appearanceFlowFor(alice).value.effectiveAccentColor()).isEqualTo("#111111")
    }
}
