/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.designsystem.hx

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.element.android.compound.theme.ElementTheme
import io.element.android.libraries.designsystem.theme.components.Surface
import io.element.android.libraries.designsystem.theme.components.Text
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The local Hermes agent accounts. */
val HX_AGENT_USER_IDS = setOf(
    "@cos:op3060.tail0a84e3.ts.net",
    "@cto:op3060.tail0a84e3.ts.net",
    "@cmo:op3060.tail0a84e3.ts.net",
    "@hor:op3060.tail0a84e3.ts.net",
)

/**
 * Fork-local AI agent room registry.
 *
 * Detection results and manual overrides are persisted in their own SharedPreferences file.
 * Membership resolution is done by the caller; this object only caches and classifies.
 */
object HxAgents {
    private const val PREFS_NAME = "element_xx_agents"
    private const val KEY_DETECTED_PREFIX = "detected_"
    private const val KEY_MANUAL_AI = "manual_ai_rooms"
    private const val KEY_MANUAL_NOT_AI = "manual_not_ai_rooms"
    private const val RESOLVED_NOT_AI = ""

    /** Maximum DM rooms to resolve in one room-list startup pass. */
    const val MAX_STARTUP_RESOLVE_ROOMS = 50

    private val lock = Any()
    private var prefs: SharedPreferences? = null
    private val detected = mutableMapOf<String, String?>()
    private val manualAi = mutableSetOf<String>()
    private val manualNotAi = mutableSetOf<String>()
    private val _agentRoomIds = MutableStateFlow<Set<String>>(emptySet())
    val agentRoomIds: StateFlow<Set<String>> = _agentRoomIds

    fun init(context: Context) {
        synchronized(lock) {
            if (prefs != null) return
            val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = p
            detected.clear()
            p.all.forEach { (key, value) ->
                if (key.startsWith(KEY_DETECTED_PREFIX) && value is String) {
                    val roomId = key.removePrefix(KEY_DETECTED_PREFIX)
                    detected[roomId] = value.ifEmpty { null }
                }
            }
            manualAi.clear()
            manualAi.addAll(p.getStringSet(KEY_MANUAL_AI, emptySet()).orEmpty())
            manualNotAi.clear()
            manualNotAi.addAll(p.getStringSet(KEY_MANUAL_NOT_AI, emptySet()).orEmpty())
            publishLocked()
        }
    }

    fun isAgentRoom(roomId: String): Boolean = roomId in _agentRoomIds.value

    fun hasCachedResolution(roomId: String): Boolean = synchronized(lock) {
        detected.containsKey(roomId)
    }

    /** Returns the other member's ID when the room has exactly two members and it is an agent. */
    fun detectAgentUserId(memberIds: List<String>, selfUserId: String): String? {
        if (memberIds.size != 2) return null
        val other = memberIds.singleOrNull { it != selfUserId } ?: return null
        return other.takeIf { it in HX_AGENT_USER_IDS }
    }

    fun recordResolution(roomId: String, agentUserId: String?) {
        synchronized(lock) {
            if (detected.containsKey(roomId) && detected[roomId] == agentUserId) return
            detected[roomId] = agentUserId
            prefs?.edit()
                ?.putString(KEY_DETECTED_PREFIX + roomId, agentUserId ?: RESOLVED_NOT_AI)
                ?.apply()
            publishLocked()
        }
    }

    /** Manual override wins over detection in both directions. */
    fun setManualAgent(roomId: String, enabled: Boolean) {
        synchronized(lock) {
            if (enabled) {
                manualAi.add(roomId)
                manualNotAi.remove(roomId)
            } else {
                manualAi.remove(roomId)
                manualNotAi.add(roomId)
            }
            prefs?.edit()
                ?.putStringSet(KEY_MANUAL_AI, manualAi.toSet())
                ?.putStringSet(KEY_MANUAL_NOT_AI, manualNotAi.toSet())
                ?.apply()
            publishLocked()
        }
    }

    private fun publishLocked() {
        val effective = buildSet {
            addAll(manualAi)
            detected.forEach { (roomId, agentUserId) ->
                if (agentUserId != null && roomId !in manualNotAi) add(roomId)
            }
        }
        _agentRoomIds.value = effective
    }
}

@Composable
fun HxAgentBadge(
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        color = ElementTheme.colors.bgBadgeAccent,
        contentColor = ElementTheme.colors.textBadgeAccent,
        shape = RoundedCornerShape(50),
    ) {
        Text(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            text = text,
            style = ElementTheme.typography.fontBodySmRegular,
            color = ElementTheme.colors.textBadgeAccent,
            maxLines = 1,
            softWrap = false,
        )
    }
}
