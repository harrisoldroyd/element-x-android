/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.hxsettings.impl

import android.content.Context
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.element.android.features.networkmonitor.api.NetworkMonitor
import io.element.android.features.networkmonitor.api.NetworkStatus
import io.element.android.libraries.core.coroutine.CoroutineDispatchers
import io.element.android.libraries.di.annotations.ApplicationContext
import io.element.android.libraries.hxsettings.api.HxAccountDataSource
import io.element.android.libraries.hxsettings.api.HxActiveSettings
import io.element.android.libraries.hxsettings.api.HxAppearance
import io.element.android.libraries.hxsettings.api.HxSettingsRepository
import io.element.android.libraries.hxsettings.api.HxSettingsRepositoryFactory
import io.element.android.libraries.hxsettings.api.HxSettingsSyncManager
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.roomlist.RoomListService
import io.element.android.libraries.sessionstorage.api.LoggedInState
import io.element.android.libraries.sessionstorage.api.SessionStore
import io.element.android.services.appnavstate.api.AppForegroundStateService
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class, binding = binding<HxSettingsRepositoryFactory>())
class DefaultHxSettingsRepositoryFactory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dispatchers: CoroutineDispatchers,
) : HxSettingsRepositoryFactory {
    private val repositories = ConcurrentHashMap<SessionId, DefaultHxSettingsRepository>()

    override fun get(sessionId: SessionId): HxSettingsRepository = repositories.computeIfAbsent(sessionId) {
        DefaultHxSettingsRepository(
            sessionUserId = sessionId.value,
            store = SharedPreferencesHxLocalStore(context, sessionId),
            claimStore = SharedPreferencesHxLegacyClaimStore(context),
            legacySource = SharedPreferencesHxLegacySource(context),
            ioDispatcher = dispatchers.io,
        )
    }
}

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class, binding = binding<HxActiveSettings>())
class DefaultHxActiveSettings @Inject constructor(
    private val sessionStore: SessionStore,
    private val repositoryFactory: HxSettingsRepositoryFactory,
    dispatchers: CoroutineDispatchers,
) : HxActiveSettings {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.computation + CoroutineName("HxActiveSettings"))

    @OptIn(ExperimentalCoroutinesApi::class)
    override val appearance: StateFlow<HxAppearance> = sessionStore.loggedInStateFlow()
        .map { state -> (state as? LoggedInState.LoggedIn)?.sessionId?.let(::SessionId) }
        .distinctUntilChanged()
        .flatMapLatest { sessionId ->
            if (sessionId == null) {
                flowOf(HxAppearance())
            } else {
                repositoryFactory.get(sessionId).appearance
            }
        }
        .stateIn(scope, SharingStarted.Eagerly, HxAppearance())

    override fun appearanceFor(sessionId: SessionId): HxAppearance {
        return repositoryFactory.get(sessionId).appearance.value
    }

    override fun appearanceFlowFor(sessionId: SessionId): StateFlow<HxAppearance> {
        return repositoryFactory.get(sessionId).appearance
    }
}

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class, binding = binding<HxSettingsSyncManager>())
class DefaultHxSettingsSyncManager @Inject constructor(
    private val repositoryFactory: HxSettingsRepositoryFactory,
    private val sessionStore: SessionStore,
    private val networkMonitor: NetworkMonitor,
    private val appForegroundStateService: AppForegroundStateService,
    dispatchers: CoroutineDispatchers,
) : HxSettingsSyncManager {
    private val scope = CoroutineScope(SupervisorJob() + dispatchers.io + CoroutineName("HxSettingsSync"))
    private val jobs = ConcurrentHashMap<SessionId, kotlinx.coroutines.Job>()

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun attach(matrixClient: MatrixClient) {
        val sessionId = matrixClient.sessionId
        jobs.remove(sessionId)?.cancel()
        val job = scope.launch {
            try {
                val repository = repositoryFactory.get(sessionId)
                coroutineScope {
                    launch {
                        // Ownership lookup failures fail closed and retry instead of authorizing a claim.
                        importLegacyWhenOwnershipResolved(repository, sessionStore, sessionId)
                    }
                    launch {
                        waitForInitialSync(matrixClient)

                        val isActive = combine(
                            networkMonitor.connectivity,
                            appForegroundStateService.isInForeground,
                        ) { connectivity, inForeground ->
                            connectivity == NetworkStatus.Connected && inForeground
                        }.distinctUntilChanged()

                        val source = MatrixAccountDataSource(matrixClient)
                        isActive
                            .flatMapLatest { active ->
                                if (!active) {
                                    emptyFlow()
                                } else {
                                    merge(
                                        flowOf(Unit),
                                        repository.pendingWrites.filter { it }.map { Unit },
                                        repository.syncRequests,
                                        matrixClient.syncService.syncState.map { Unit },
                                        periodicPolls(),
                                    )
                                }
                            }
                            .collect {
                                repository.syncWithRemote(source)
                            }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.e(e, "HX settings sync stopped for %s", sessionId.value)
            }
        }
        jobs[sessionId] = job
    }

    override fun detach(sessionId: SessionId) {
        jobs.remove(sessionId)?.cancel()
    }

    private suspend fun waitForInitialSync(matrixClient: MatrixClient) {
        val roomListService = matrixClient.roomListService
        roomListService.state
            .map { state -> state == RoomListService.State.Running || roomListService.isInitialSyncDone }
            .distinctUntilChanged()
            .first { it }
    }

    private fun periodicPolls() = flow {
        while (currentCoroutineContext().isActive) {
            delay(POLL_INTERVAL_MS)
            emit(Unit)
        }
    }

    private class MatrixAccountDataSource(
        private val matrixClient: MatrixClient,
    ) : HxAccountDataSource {
        override suspend fun getAccountData(eventType: String): Result<String?> {
            return matrixClient.getAccountData(eventType)
        }

        override suspend fun setAccountData(eventType: String, content: String): Result<Unit> {
            return matrixClient.setAccountData(eventType, content)
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 15_000L
    }
}

/**
 * Returns true when [sessionId] is the owner (or there is no session), false for another owner,
 * and null when session storage could not be read. Callers must treat null as "do not claim".
 */
internal suspend fun resolveLegacyClaimPermission(
    sessionStore: SessionStore,
    sessionId: SessionId,
): Boolean? {
    return try {
        val latest = sessionStore.getLatestSession()
        latest == null || latest.userId == sessionId.value
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Throwable) {
        Timber.w(e, "Failed to resolve legacy HX settings owner")
        null
    }
}

internal suspend fun importLegacyWhenOwnershipResolved(
    repository: HxSettingsRepository,
    sessionStore: SessionStore,
    sessionId: SessionId,
    retryDelayMs: Long = LEGACY_OWNER_RETRY_MS,
) {
    while (currentCoroutineContext().isActive) {
        val allowClaim = resolveLegacyClaimPermission(sessionStore, sessionId)
        if (allowClaim != null) {
            try {
                repository.importLegacyIfOwner(allowClaim)
                return
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                Timber.w(e, "Failed to import legacy HX settings for %s", sessionId.value)
            }
        }
        delay(retryDelayMs)
    }
}

private const val LEGACY_OWNER_RETRY_MS = 5_000L
