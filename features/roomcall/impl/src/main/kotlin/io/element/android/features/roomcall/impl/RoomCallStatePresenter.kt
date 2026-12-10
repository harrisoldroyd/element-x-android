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
        // Element XX: never offer calls in a one-to-one room with the local agent accounts.
        // Membership, not RoomInfo.isDm: a DM without the account-data flag still has two members.
        val hxSuppressCalls by produceState(initialValue = false, room.roomId) {
            value = runCatching {
                val ids = room.getMembers(limit = 3).getOrNull()?.map { it.userId.value }.orEmpty()
                ids.size == 2 && ids.any { it in HX_NO_CALL_USER_IDS }
            }.getOrDefault(false)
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

private val HX_NO_CALL_USER_IDS = setOf(
    "@cos:op3060.tail0a84e3.ts.net",
    "@cto:op3060.tail0a84e3.ts.net",
    "@cmo:op3060.tail0a84e3.ts.net",
    "@hor:op3060.tail0a84e3.ts.net",
)

fun CallIntentConsensus.isAudio(): Boolean {
    val intent = when (this) {
        is CallIntentConsensus.Full -> callIntent
        is CallIntentConsensus.Partial -> callIntent
        is CallIntentConsensus.None -> return false
    }
    return intent == CallIntent.AUDIO
}
