/*
 * Copyright (c) 2025 Element Creations Ltd.
 * Copyright 2024, 2025 New Vector Ltd.
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 * Please see LICENSE files in the repository root for full details.
 */

package io.element.android.features.roomcall.impl

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import dev.zacsweers.metro.Inject
import io.element.android.features.call.api.CurrentCall
import io.element.android.features.call.api.CurrentCallService
import io.element.android.features.enterprise.api.SessionEnterpriseService
import io.element.android.features.roomcall.api.RoomCallState
import io.element.android.libraries.architecture.Presenter
import io.element.android.libraries.core.extensions.runCatchingExceptions
import io.element.android.libraries.designsystem.hx.HX_AGENT_USER_IDS
import io.element.android.libraries.designsystem.hx.HxAgents
import io.element.android.libraries.designsystem.hx.effectiveHxAgentRoomIds
import io.element.android.libraries.hxsettings.api.HxSettingsRepository
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.UserId
import io.element.android.libraries.matrix.api.notification.CallIntent
import io.element.android.libraries.matrix.api.room.CallIntentConsensus
import io.element.android.libraries.matrix.api.room.JoinedRoom
import io.element.android.libraries.matrix.api.room.powerlevels.canCall
import io.element.android.libraries.matrix.api.room.powerlevels.permissionsAsState

@Inject
class RoomCallStatePresenter(
    private val room: JoinedRoom,
    private val currentCallService: CurrentCallService,
    private val sessionEnterpriseService: SessionEnterpriseService,
    private val matrixClient: MatrixClient,
    private val hxSettingsRepository: HxSettingsRepository,
) : Presenter<RoomCallState> {
    @Composable
    override fun present(): RoomCallState {
        val isAvailable by produceState(false) {
            value = sessionEnterpriseService.isElementCallAvailable()
        }
        val roomInfo by room.roomInfoFlow.collectAsState()
        val canJoinCall by room.permissionsAsState(false) { perms -> perms.canCall() }
        val isUserInTheCall by remember {
            derivedStateOf {
                room.sessionId in roomInfo.activeRoomCallParticipants
            }
        }
        val currentCall by currentCallService.currentCall.collectAsState()
        val detectedAgentRoomIds by HxAgents.agentRoomIds.collectAsState()
        val manualAgentOverrides by hxSettingsRepository.agentOverrides.collectAsState()
        val hxAgentRoomIds = effectiveHxAgentRoomIds(detectedAgentRoomIds, manualAgentOverrides)
        val roomId = room.roomId.value
        val manualOverride = manualAgentOverrides[roomId]
        // Element XX: never offer calls in an agent room, using the same hardcoded-list plus
        // profile-field rule and cache as the Agent badge. Calls stay hidden while a room is
        // unresolved, and are only shown after it is genuinely resolved as a non-agent.
        val hxSuppressCalls by produceState(
            initialValue = when (manualOverride) {
                true -> true
                false -> false
                null -> if (HxAgents.isAgentRoom(roomId)) {
                    true
                } else {
                    !HxAgents.hasCachedResolution(roomId)
                }
            },
            room.roomId,
            hxAgentRoomIds,
            manualOverride,
        ) {
            value = runCatchingExceptions {
                if (manualOverride == true) {
                    true
                } else if (manualOverride == false) {
                    false
                } else if (HxAgents.isAgentRoom(roomId)) {
                    true
                } else {
                    val memberIds = runCatchingExceptions { room.getMembers(limit = 3) }
                        .getOrNull()
                        ?.getOrNull()
                        ?.map { it.userId.value }
                    if (memberIds == null) {
                        // Fail closed unless this room was already genuinely resolved as non-agent.
                        !HxAgents.hasCachedResolution(roomId)
                    } else {
                        val selfUserId = room.sessionId.value
                        val hardcodedAgent = memberIds.firstOrNull { it != selfUserId && it in HX_AGENT_USER_IDS }
                        when {
                            hardcodedAgent != null -> {
                                // Hardcoded agents always suppress calls, even if membership is noisy.
                                HxAgents.recordResolution(roomId, hardcodedAgent)
                                true
                            }
                            memberIds.size != 2 -> {
                                // Profile-tagged agents are defined for two-member rooms;
                                // group rooms keep calls unless hardcoded/known above.
                                false
                            }
                            else -> {
                                if (!HxAgents.hasCachedResolution(roomId)) {
                                    HxAgents.resolveRoom(
                                        roomId = roomId,
                                        memberIds = memberIds,
                                        selfUserId = selfUserId,
                                        fetchProfileField = { userId, key ->
                                            matrixClient.getProfileField(UserId(userId), key)
                                        },
                                    )
                                }
                                // A failed profile lookup leaves the cache unresolved: fail closed.
                                // A fresh cached negative allows calls; a cached positive suppresses.
                                !HxAgents.hasCachedResolution(roomId) || HxAgents.isAgentRoom(roomId)
                            }
                        }
                    }
                }
            }.getOrDefault(true)
        }
        val isUserLocallyInTheCall by remember {
            derivedStateOf {
                (currentCall as? CurrentCall.RoomCall)?.roomId == room.roomId
            }
        }
        val callState by remember {
            derivedStateOf {
                when {
                    hxSuppressCalls -> RoomCallState.Unavailable
                    isAvailable.not() -> RoomCallState.Unavailable
                    roomInfo.hasRoomCall -> RoomCallState.OnGoing(
                        canJoinCall = canJoinCall,
                        isUserInTheCall = isUserInTheCall,
                        isUserLocallyInTheCall = isUserLocallyInTheCall,
                        isAudioCall = roomInfo.activeCallIntentConsensus.isAudio(),
                    )
                    else -> {
                        val isEmptyDm = roomInfo.isDm && roomInfo.joinedMembersCount <= 1
                        RoomCallState.StandBy(
                            canStartCall = canJoinCall && !isEmptyDm,
                            isDM = roomInfo.isDm
                        )
                    }
                }
            }
        }
        return callState
    }
}

fun CallIntentConsensus.isAudio(): Boolean {
    val intent = when (this) {
        is CallIntentConsensus.Full -> callIntent
        is CallIntentConsensus.Partial -> callIntent
        is CallIntentConsensus.None -> return false
    }
    return intent == CallIntent.AUDIO
}
