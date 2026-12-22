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
    private const val KEY_DETECTED_AT_PREFIX = "checked_"
    private const val KEY_CACHE_VERSION = "detection_cache_version"
    private const val RESOLVED_NOT_AI = ""
    private const val CACHE_VERSION = 2

    const val AGENT_PROFILE_FIELD = "io.harris.agent"
    internal const val NEGATIVE_CACHE_TTL_MS = 24L * 60 * 60 * 1000

    /** Maximum rooms to resolve in one room-list startup pass. */
    const val MAX_STARTUP_RESOLVE_ROOMS = 200

    private val lock = Any()
    private var prefs: SharedPreferences? = null
    private val detected = mutableMapOf<String, String?>()
    private val detectedAt = mutableMapOf<String, Long>()
    private val _agentRoomIds = MutableStateFlow<Set<String>>(emptySet())
    val agentRoomIds: StateFlow<Set<String>> = _agentRoomIds

    fun init(context: Context) {
        synchronized(lock) {
            if (prefs != null) return
            val p = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = p
            // Version bump: old caches (including negative results for rooms that were untagged
            // before profile-field detection existed) are discarded once and re-resolved.
            if (p.getInt(KEY_CACHE_VERSION, 1) != CACHE_VERSION) {
                val editor = p.edit()
                p.all.keys
                    .filter { it.startsWith(KEY_DETECTED_PREFIX) || it.startsWith(KEY_DETECTED_AT_PREFIX) }
                    .forEach { editor.remove(it) }
                editor.putInt(KEY_CACHE_VERSION, CACHE_VERSION).commit()
            }
            detected.clear()
            detectedAt.clear()
            p.all.forEach { (key, value) ->
                when {
                    key.startsWith(KEY_DETECTED_PREFIX) && value is String -> {
                        val roomId = key.removePrefix(KEY_DETECTED_PREFIX)
                        detected[roomId] = value.ifEmpty { null }
                    }
                    key.startsWith(KEY_DETECTED_AT_PREFIX) && value is Long -> {
                        detectedAt[key.removePrefix(KEY_DETECTED_AT_PREFIX)] = value
                    }
                }
            }
            publishLocked()
        }
    }

    fun isAgentRoom(roomId: String): Boolean = roomId in _agentRoomIds.value

    fun hasCachedResolution(roomId: String): Boolean = synchronized(lock) {
        if (!detected.containsKey(roomId)) return@synchronized false
        isCacheFresh(
            agentUserId = detected[roomId],
            checkedAt = detectedAt[roomId],
            now = System.currentTimeMillis(),
        )
    }

    /** Returns the other member's ID when the room has exactly two members. */
    fun otherMemberUserId(memberIds: List<String>, selfUserId: String): String? {
        if (memberIds.size != 2) return null
        return memberIds.singleOrNull { it != selfUserId }
    }

    /** Returns the other member's ID when the room has exactly two members and it is an agent. */
    fun detectAgentUserId(memberIds: List<String>, selfUserId: String): String? {
        val other = otherMemberUserId(memberIds, selfUserId) ?: return null
        return other.takeIf { it in HX_AGENT_USER_IDS }
    }

    /** A successful GET of the custom profile field returns a non-empty JSON object. */
    fun hasAgentProfileField(rawFieldValue: String?): Boolean {
        if (rawFieldValue.isNullOrBlank()) return false
        return !rawFieldValue.replace(" ", "").contains("\"$AGENT_PROFILE_FIELD\":null")
    }

    internal fun isCacheFresh(agentUserId: String?, checkedAt: Long?, now: Long): Boolean {
        if (agentUserId != null) return true
        if (checkedAt == null) return false
        val age = now - checkedAt
        return age in 0 until NEGATIVE_CACHE_TTL_MS
    }

    /**
     * Shared room-resolution path used by the room list and the call presenter.
     *
     * A failure to fetch the profile field is not cached, so the next resolution pass can retry.
     */
    suspend fun resolveRoom(
        roomId: String,
        memberIds: List<String>,
        selfUserId: String,
        fetchProfileField: suspend (userId: String, key: String) -> Result<String?>,
    ) {
        val other = otherMemberUserId(memberIds, selfUserId)
        if (other == null) {
            recordResolution(roomId, null)
            return
        }
        if (other in HX_AGENT_USER_IDS) {
            recordResolution(roomId, other)
            return
        }
        fetchProfileField(other, AGENT_PROFILE_FIELD).onSuccess { rawFieldValue ->
            recordResolution(
                roomId = roomId,
                agentUserId = other.takeIf { hasAgentProfileField(rawFieldValue) },
            )
        }
    }

    fun recordResolution(roomId: String, agentUserId: String?) {
        synchronized(lock) {
            val previous = detected[roomId]
            val now = System.currentTimeMillis()
            detected[roomId] = agentUserId
            detectedAt[roomId] = now
            prefs?.edit()
                ?.putString(KEY_DETECTED_PREFIX + roomId, agentUserId ?: RESOLVED_NOT_AI)
                ?.putLong(KEY_DETECTED_AT_PREFIX + roomId, now)
                ?.apply()
            if (previous != agentUserId) {
                publishLocked()
            }
        }
    }

    private fun publishLocked() {
        _agentRoomIds.value = buildSet {
            detected.forEach { (roomId, agentUserId) ->
                if (agentUserId != null) add(roomId)
            }
        }
    }
}

/** Combines local detection with the synced manual overrides. `true` wins, `false` suppresses detection. */
fun effectiveHxAgentRoomIds(
    detectedRoomIds: Set<String>,
    manualOverrides: Map<String, Boolean?>,
): Set<String> = buildSet {
    addAll(detectedRoomIds)
    manualOverrides.forEach { (roomId, override) ->
        when (override) {
            true -> add(roomId)
            false -> remove(roomId)
            null -> Unit
        }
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
