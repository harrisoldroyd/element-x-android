/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2024, 2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.roomcall.impl

import com.google.common.truth.Truth.assertThat
import io.element.android.features.call.api.CurrentCall
import io.element.android.features.call.api.CurrentCallService
import io.element.android.features.call.test.FakeCurrentCallService
import io.element.android.features.enterprise.test.FakeSessionEnterpriseService
import io.element.android.features.roomcall.api.RoomCallState
import io.element.android.libraries.designsystem.hx.HxAgents
import io.element.android.libraries.hxsettings.api.InMemoryHxSettingsRepository
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.RoomId
import io.element.android.libraries.matrix.api.core.SessionId
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.notification.CallIntent
import io.element.android.libraries.matrix.api.room.CallIntentConsensus
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.room.StateEventType
import io.element.android.libraries.matrix.test.A_ROOM_ID
import io.element.android.libraries.matrix.test.FakeMatrixClient
import io.element.android.libraries.matrix.test.room.FakeBaseRoom
import io.element.android.libraries.matrix.test.room.FakeJoinedRoom
import io.element.android.libraries.matrix.test.room.aRoomInfo
import io.element.android.libraries.matrix.test.room.aRoomMember
import io.element.android.libraries.matrix.test.room.powerlevels.FakeRoomPermissions
import io.element.android.tests.testutils.lambda.lambdaError
import io.element.android.tests.testutils.test
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test

class RoomCallStatePresenterTest {
    @Before
    fun setUp() {
        // Existing tests use the default fake room without member data; record it as a known
        // non-agent so call-state tests exercise their normal (non-HQ) behaviour.
        HxAgents.recordResolution(A_ROOM_ID.value, null)
    }

    @Test
    fun `present - initial state`() = runTest {
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomPermissions = roomPermissions(false),
                getMembersResult = { Result.success(emptyList()) },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            skipItems(1)
            val initialState = awaitItem()
            assertThat(initialState).isEqualTo(
                RoomCallState.StandBy(
                    canStartCall = false,
                    isDM = false
                )
            )
        }
    }

    @Test
    fun `present - a DM with no other member cannot start a call`() = runTest {
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                initialRoomInfo = aRoomInfo(isDm = true, activeMembersCount = 1, joinedMembersCount = 1),
                roomPermissions = roomPermissions(true),
                getMembersResult = { Result.success(emptyList()) },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            skipItems(1)
            assertThat(awaitItem()).isEqualTo(
                RoomCallState.StandBy(
                    canStartCall = false,
                    isDM = true
                )
            )
        }
    }

    @Test
    fun `present - a DM becomes callable once the other member is active`() = runTest {
        val baseRoom = FakeBaseRoom(
            initialRoomInfo = aRoomInfo(isDm = true, activeMembersCount = 1, joinedMembersCount = 1),
            roomPermissions = roomPermissions(true),
            getMembersResult = { Result.success(emptyList()) },
        )
        val room = FakeJoinedRoom(baseRoom = baseRoom)
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            skipItems(1)
            assertThat(awaitItem()).isEqualTo(RoomCallState.StandBy(canStartCall = false, isDM = true))
            baseRoom.givenRoomInfo(aRoomInfo(isDm = true, activeMembersCount = 2, joinedMembersCount = 2))
            assertThat(awaitItem()).isEqualTo(RoomCallState.StandBy(canStartCall = true, isDM = true))
        }
    }

    @Test
    fun `present - a DM whose other member is only invited cannot be called`() = runTest {
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                initialRoomInfo = aRoomInfo(isDm = true, activeMembersCount = 2, joinedMembersCount = 1),
                roomPermissions = roomPermissions(true),
                getMembersResult = { Result.success(emptyList()) },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            skipItems(1)
            assertThat(awaitItem()).isEqualTo(RoomCallState.StandBy(canStartCall = false, isDM = true))
        }
    }

    @Test
    fun `present - element call not available`() = runTest {
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomPermissions = roomPermissions(false),
                getMembersResult = { Result.success(emptyList()) },
            )
        )
        val presenter = createRoomCallStatePresenter(
            joinedRoom = room,
            isElementCallAvailable = false,
        )
        presenter.test {
            val initialState = awaitItem()
            assertThat(initialState).isEqualTo(
                RoomCallState.Unavailable
            )
        }
    }

    @Test
    fun `present - initial state - user can join call`() = runTest {
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomPermissions = roomPermissions(true),
                getMembersResult = { Result.success(emptyList()) },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            skipItems(1)
            val initialState = awaitItem()
            assertThat(initialState).isEqualTo(
                RoomCallState.StandBy(
                    canStartCall = true,
                    isDM = false
                )
            )
        }
    }

    @Test
    fun `present - initial state - when is DM room`() = runTest {
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                initialRoomInfo = aRoomInfo(isDm = true, joinedMembersCount = 2),
                roomPermissions = roomPermissions(true),
                getMembersResult = { Result.success(emptyList()) },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            skipItems(1)
            val initialState = awaitItem()
            assertThat(initialState).isEqualTo(
                RoomCallState.StandBy(
                    canStartCall = true,
                    isDM = true
                )
            )
        }
    }

    @Test
    fun `present - call is disabled if user cannot join it even if there is an ongoing call`() = runTest {
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomPermissions = roomPermissions(false),
                initialRoomInfo = aRoomInfo(hasRoomCall = true),
                getMembersResult = { Result.success(emptyList()) },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            skipItems(1)
            assertThat(awaitItem()).isEqualTo(
                RoomCallState.OnGoing(
                    canJoinCall = false,
                    isAudioCall = false,
                    isUserInTheCall = false,
                    isUserLocallyInTheCall = false,
                )
            )
        }
    }

    @Test
    fun `present - user has joined the call on another session`() = runTest {
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomPermissions = roomPermissions(true),
                getMembersResult = { Result.success(emptyList()) },
            ).apply {
                givenRoomInfo(
                    aRoomInfo(
                        hasRoomCall = true,
                        activeRoomCallParticipants = listOf(sessionId),
                    )
                )
            }
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            skipItems(1)
            assertThat(awaitItem()).isEqualTo(
                RoomCallState.OnGoing(
                    canJoinCall = true,
                    isAudioCall = false,
                    isUserInTheCall = true,
                    isUserLocallyInTheCall = false,
                )
            )
        }
    }

    @Test
    fun `present - user has joined the call locally`() = runTest {
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomPermissions = roomPermissions(true),
                getMembersResult = { Result.success(emptyList()) },
            ).apply {
                givenRoomInfo(
                    aRoomInfo(
                        hasRoomCall = true,
                        activeRoomCallParticipants = listOf(sessionId),
                    )
                )
            }
        )
        val presenter = createRoomCallStatePresenter(
            joinedRoom = room,
            currentCallService = FakeCurrentCallService(MutableStateFlow(CurrentCall.RoomCall(room.roomId))),
        )
        presenter.test {
            skipItems(1)
            assertThat(awaitItem()).isEqualTo(
                RoomCallState.OnGoing(
                    canJoinCall = true,
                    isAudioCall = false,
                    isUserInTheCall = true,
                    isUserLocallyInTheCall = true,
                )
            )
        }
    }

    @Test
    fun `present - active call with audio Intent`() = runTest {
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomPermissions = roomPermissions(true),
                getMembersResult = { Result.success(emptyList()) },
            ).apply {
                givenRoomInfo(
                    aRoomInfo(
                        hasRoomCall = true,
                        activeCallIntentConsensus = CallIntentConsensus.Full(CallIntent.AUDIO),
                        activeRoomCallParticipants = emptyList(),
                    )
                )
            }
        )
        val presenter = createRoomCallStatePresenter(
            joinedRoom = room,
            currentCallService = FakeCurrentCallService(MutableStateFlow(CurrentCall.RoomCall(room.roomId))),
        )
        presenter.test {
            skipItems(1)
            assertThat(awaitItem()).isEqualTo(
                RoomCallState.OnGoing(
                    canJoinCall = true,
                    isAudioCall = true,
                    isUserInTheCall = false,
                    isUserLocallyInTheCall = true,
                )
            )
        }
    }

    @Test
    fun `present - active call with partial audio Intent`() = runTest {
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomPermissions = roomPermissions(true),
                getMembersResult = { Result.success(emptyList()) },
            ).apply {
                givenRoomInfo(
                    aRoomInfo(
                        hasRoomCall = true,
                        activeCallIntentConsensus = CallIntentConsensus.Partial(CallIntent.AUDIO, 1, 4),
                    )
                )
            }
        )
        val presenter = createRoomCallStatePresenter(
            joinedRoom = room,
            currentCallService = FakeCurrentCallService(MutableStateFlow(CurrentCall.RoomCall(room.roomId))),
        )
        presenter.test {
            skipItems(1)
            assertThat(awaitItem()).isEqualTo(
                RoomCallState.OnGoing(
                    canJoinCall = true,
                    isAudioCall = true,
                    isUserInTheCall = false,
                    isUserLocallyInTheCall = true,
                )
            )
        }
    }

    @Test
    fun `present - active call with no intent defaults to Audio`() = runTest {
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomPermissions = roomPermissions(true),
                getMembersResult = { Result.success(emptyList()) },
            ).apply {
                givenRoomInfo(
                    aRoomInfo(
                        hasRoomCall = true,
                        activeCallIntentConsensus = CallIntentConsensus.None,
                    )
                )
            }
        )
        val presenter = createRoomCallStatePresenter(
            joinedRoom = room,
            currentCallService = FakeCurrentCallService(MutableStateFlow(CurrentCall.RoomCall(room.roomId))),
        )
        presenter.test {
            skipItems(1)
            assertThat(awaitItem()).isEqualTo(
                RoomCallState.OnGoing(
                    canJoinCall = true,
                    isAudioCall = false,
                    isUserInTheCall = false,
                    isUserLocallyInTheCall = true,
                )
            )
        }
    }

    @Test
    fun `present - user leaves the call`() = runTest {
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomPermissions = roomPermissions(true),
                getMembersResult = { Result.success(emptyList()) },
            ).apply {
                givenRoomInfo(
                    aRoomInfo(
                        hasRoomCall = true,
                        activeRoomCallParticipants = listOf(sessionId),
                    )
                )
            }
        )
        val currentCall = MutableStateFlow<CurrentCall>(CurrentCall.RoomCall(room.roomId))
        val currentCallService = FakeCurrentCallService(currentCall = currentCall)
        val presenter = createRoomCallStatePresenter(
            joinedRoom = room,
            currentCallService = currentCallService
        )
        presenter.test {
            skipItems(1)
            assertThat(awaitItem()).isEqualTo(
                RoomCallState.OnGoing(
                    canJoinCall = true,
                    isAudioCall = false,
                    isUserInTheCall = true,
                    isUserLocallyInTheCall = true,
                )
            )
            currentCall.value = CurrentCall.None
            assertThat(awaitItem()).isEqualTo(
                RoomCallState.OnGoing(
                    canJoinCall = true,
                    isAudioCall = false,
                    isUserInTheCall = true,
                    isUserLocallyInTheCall = false,
                )
            )
            room.givenRoomInfo(
                aRoomInfo(
                    hasRoomCall = true,
                    activeRoomCallParticipants = emptyList(),
                )
            )
            assertThat(awaitItem()).isEqualTo(
                RoomCallState.OnGoing(
                    canJoinCall = true,
                    isAudioCall = false,
                    isUserInTheCall = false,
                    isUserLocallyInTheCall = false,
                )
            )
            room.givenRoomInfo(
                aRoomInfo(
                    hasRoomCall = false,
                    activeRoomCallParticipants = emptyList(),
                )
            )
            assertThat(awaitItem()).isEqualTo(
                RoomCallState.StandBy(
                    canStartCall = true,
                    isDM = false
                )
            )
        }
    }

    @Test
    fun `present - call is hidden for a two member room whose other member has the agent profile field`() = runTest {
        val selfId = "@testui:op3060.tail0a84e3.ts.net"
        val trainerId = UserId("@trainer:op3060.tail0a84e3.ts.net")
        val roomId = RoomId("!hx-call-tag-test:example.org")
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                sessionId = SessionId(selfId),
                roomId = roomId,
                initialRoomInfo = aRoomInfo(isDm = true, activeMembersCount = 2, joinedMembersCount = 2),
                roomPermissions = roomPermissions(true),
                getMembersResult = {
                    Result.success(
                        listOf(
                            aRoomMember(userId = UserId(selfId)),
                            aRoomMember(userId = trainerId),
                        )
                    )
                },
            )
        )
        val matrixClient = FakeMatrixClient().apply {
            givenGetProfileFieldResult(
                userId = trainerId,
                key = HxAgents.AGENT_PROFILE_FIELD,
                result = Result.success("""{"io.harris.agent":{"v":1,"profile":"trainer"}}"""),
            )
        }
        val presenter = createRoomCallStatePresenter(joinedRoom = room, matrixClient = matrixClient)
        presenter.test {
            assertThat(awaitItem()).isEqualTo(RoomCallState.Unavailable)
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(HxAgents.isAgentRoom(roomId.value)).isTrue()
    }

    @Test
    fun `present - known agent room hides calls even when membership is not two`() = runTest {
        val selfId = "@testui:op3060.tail0a84e3.ts.net"
        val roomId = RoomId("!hx-known-agent-three:example.org")
        HxAgents.recordResolution(roomId.value, "@cto:op3060.tail0a84e3.ts.net")
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                sessionId = SessionId(selfId),
                roomId = roomId,
                initialRoomInfo = aRoomInfo(isDm = false, activeMembersCount = 3, joinedMembersCount = 3),
                roomPermissions = roomPermissions(true),
                getMembersResult = {
                    Result.success(
                        listOf(
                            aRoomMember(userId = UserId(selfId)),
                            aRoomMember(userId = UserId("@cto:op3060.tail0a84e3.ts.net")),
                            aRoomMember(userId = UserId("@other:example.org")),
                        )
                    )
                },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            assertThat(awaitItem()).isEqualTo(RoomCallState.Unavailable)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `present - known agent room hides calls when getMembers fails`() = runTest {
        val roomId = RoomId("!hx-known-agent-members-fail:example.org")
        HxAgents.recordResolution(roomId.value, "@trainer:op3060.tail0a84e3.ts.net")
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomId = roomId,
                initialRoomInfo = aRoomInfo(isDm = true, activeMembersCount = 2, joinedMembersCount = 2),
                roomPermissions = roomPermissions(true),
                getMembersResult = { Result.failure(IllegalStateException("members unavailable")) },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            assertThat(awaitItem()).isEqualTo(RoomCallState.Unavailable)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `present - unresolved room with getMembers failure hides calls fail closed`() = runTest {
        val roomId = RoomId("!hx-unresolved-members-fail:example.org")
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomId = roomId,
                initialRoomInfo = aRoomInfo(isDm = true, activeMembersCount = 2, joinedMembersCount = 2),
                roomPermissions = roomPermissions(true),
                getMembersResult = { Result.failure(IllegalStateException("members unavailable")) },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            assertThat(awaitItem()).isEqualTo(RoomCallState.Unavailable)
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(HxAgents.hasCachedResolution(roomId.value)).isFalse()
    }

    @Test
    fun `present - cached non-agent room keeps calls when getMembers later fails`() = runTest {
        val roomId = RoomId("!hx-cached-nonagent-members-fail:example.org")
        HxAgents.recordResolution(roomId.value, null)
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomId = roomId,
                initialRoomInfo = aRoomInfo(isDm = true, activeMembersCount = 2, joinedMembersCount = 2),
                roomPermissions = roomPermissions(true),
                getMembersResult = { Result.failure(IllegalStateException("members unavailable")) },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            skipItems(1)
            assertThat(awaitItem()).isEqualTo(RoomCallState.StandBy(canStartCall = true, isDM = true))
        }
    }

    @Test
    fun `present - hardcoded agent hides calls unconditionally`() = runTest {
        val selfId = "@testui:op3060.tail0a84e3.ts.net"
        val ctoId = UserId("@cto:op3060.tail0a84e3.ts.net")
        val roomId = RoomId("!hx-hardcoded-agent:example.org")
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                sessionId = SessionId(selfId),
                roomId = roomId,
                initialRoomInfo = aRoomInfo(isDm = true, activeMembersCount = 2, joinedMembersCount = 2),
                roomPermissions = roomPermissions(true),
                getMembersResult = {
                    Result.success(
                        listOf(
                            aRoomMember(userId = UserId(selfId)),
                            aRoomMember(userId = ctoId),
                        )
                    )
                },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            assertThat(awaitItem()).isEqualTo(RoomCallState.Unavailable)
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(HxAgents.isAgentRoom(roomId.value)).isTrue()
    }

    @Test
    fun `present - known agent room hides join call when a room call is ongoing`() = runTest {
        val roomId = RoomId("!hx-known-agent-ongoing-call:example.org")
        HxAgents.recordResolution(roomId.value, "@cos:op3060.tail0a84e3.ts.net")
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                roomId = roomId,
                roomPermissions = roomPermissions(true),
                initialRoomInfo = aRoomInfo(
                    isDm = true,
                    hasRoomCall = true,
                    activeMembersCount = 2,
                    joinedMembersCount = 2,
                    activeCallIntentConsensus = CallIntentConsensus.Full(CallIntent.AUDIO),
                ),
                getMembersResult = {
                    Result.success(
                        listOf(
                            aRoomMember(userId = UserId("@testui:op3060.tail0a84e3.ts.net")),
                            aRoomMember(userId = UserId("@cos:op3060.tail0a84e3.ts.net")),
                        )
                    )
                },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            assertThat(awaitItem()).isEqualTo(RoomCallState.Unavailable)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `present - non-agent group room keeps calls`() = runTest {
        val selfId = "@testui:op3060.tail0a84e3.ts.net"
        val roomId = RoomId("!hx-nonagent-group:example.org")
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                sessionId = SessionId(selfId),
                roomId = roomId,
                initialRoomInfo = aRoomInfo(isDm = false, activeMembersCount = 3, joinedMembersCount = 3),
                roomPermissions = roomPermissions(true),
                getMembersResult = {
                    Result.success(
                        listOf(
                            aRoomMember(userId = UserId(selfId)),
                            aRoomMember(userId = UserId("@one:example.org")),
                            aRoomMember(userId = UserId("@two:example.org")),
                        )
                    )
                },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            skipItems(1)
            assertThat(awaitItem()).isEqualTo(RoomCallState.StandBy(canStartCall = true, isDM = false))
        }
    }

    @Test
    fun `present - call remains available for a non-tagged two member room`() = runTest {
        val selfId = "@testui:op3060.tail0a84e3.ts.net"
        val otherId = UserId("@human:op3060.tail0a84e3.ts.net")
        val roomId = RoomId("!hx-call-untagged-test:example.org")
        val room = FakeJoinedRoom(
            baseRoom = FakeBaseRoom(
                sessionId = SessionId(selfId),
                roomId = roomId,
                initialRoomInfo = aRoomInfo(isDm = true, activeMembersCount = 2, joinedMembersCount = 2),
                roomPermissions = roomPermissions(true),
                getMembersResult = {
                    Result.success(
                        listOf(
                            aRoomMember(userId = UserId(selfId)),
                            aRoomMember(userId = otherId),
                        )
                    )
                },
            )
        )
        val presenter = createRoomCallStatePresenter(joinedRoom = room)
        presenter.test {
            skipItems(1)
            assertThat(awaitItem()).isEqualTo(RoomCallState.StandBy(canStartCall = true, isDM = true))
        }
        assertThat(HxAgents.isAgentRoom(roomId.value)).isFalse()
    }

    // Only the event types used by the test are expected, any other type is an error
    @Suppress("ElseCaseInsteadOfExhaustiveWhen")
    private fun roomPermissions(canJoinCall: Boolean): FakeRoomPermissions {
        return FakeRoomPermissions(
            canSendState = { stateEvent ->
                when (stateEvent) {
                    StateEventType.CallMember -> canJoinCall
                    else -> lambdaError()
                }
            }
        )
    }

    private fun createRoomCallStatePresenter(
        joinedRoom: JoinedRoom,
        currentCallService: CurrentCallService = FakeCurrentCallService(),
        isElementCallAvailable: Boolean = true,
        matrixClient: MatrixClient = FakeMatrixClient(),
    ): RoomCallStatePresenter {
        return RoomCallStatePresenter(
            room = joinedRoom,
            currentCallService = currentCallService,
            sessionEnterpriseService = FakeSessionEnterpriseService(
                isElementCallAvailableResult = { isElementCallAvailable },
            ),
            matrixClient = matrixClient,
            hxSettingsRepository = InMemoryHxSettingsRepository(),
        )
    }
}
