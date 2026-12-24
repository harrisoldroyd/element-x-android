/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.hxsettings.impl

import android.content.Context
import android.content.SharedPreferences
import io.element.android.libraries.androidutils.hash.hash
import io.element.android.libraries.hxsettings.api.HxAgentOverrides
import io.element.android.libraries.hxsettings.api.HxAppearance
import io.element.android.libraries.hxsettings.api.HxLegacyAppearance
import io.element.android.libraries.hxsettings.api.HxLegacyPins
import io.element.android.libraries.hxsettings.api.HxLegacySnapshot
import io.element.android.libraries.hxsettings.api.HxParseResult
import io.element.android.libraries.hxsettings.api.HxPins
import io.element.android.libraries.hxsettings.api.HxSettingsContract
import io.element.android.libraries.hxsettings.api.encodeHxAgentOverrides
import io.element.android.libraries.hxsettings.api.encodeHxAppearance
import io.element.android.libraries.hxsettings.api.encodeHxPins
import io.element.android.libraries.hxsettings.api.hxColorFromLegacyArgb
import io.element.android.libraries.hxsettings.api.legacyAgentOverridesToMap
import io.element.android.libraries.hxsettings.api.parseHxAgentOverrides
import io.element.android.libraries.hxsettings.api.parseHxAppearance
import io.element.android.libraries.hxsettings.api.parseHxPins
import io.element.android.libraries.matrix.api.core.SessionId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import timber.log.Timber

internal enum class HxDocument(val keyName: String) {
    APPEARANCE("appearance"),
    PINS("pins"),
    AGENTS("agents"),
}

internal data class HxPendingEcho(
    val content: String,
    val remoteAtUpload: String?,
    val uploadedAt: Long,
)

internal data class HxLocalSnapshot(
    val writerId: String = "",
    val appearance: HxAppearance = HxAppearance(),
    val pins: HxPins = HxPins(),
    val agentOverrides: HxAgentOverrides = HxAgentOverrides(),
    val clocks: Map<HxDocument, Long> = emptyMap(),
    val dirty: Map<HxDocument, Boolean> = emptyMap(),
    val pendingEcho: Map<HxDocument, HxPendingEcho> = emptyMap(),
    val legacyAppearance: HxLegacyAppearance? = null,
    val legacyPins: HxLegacyPins? = null,
    val legacyAgentOverrides: Map<String, Boolean>? = null,
    val legacyImported: Boolean = false,
)

internal interface HxLocalStore {
    fun read(): HxLocalSnapshot
    fun write(snapshot: HxLocalSnapshot): Boolean
}

internal class SharedPreferencesHxLocalStore(
    context: Context,
    sessionId: SessionId,
) : HxLocalStore {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(
        "session_${sessionId.value.hash().take(16)}_hx_settings",
        Context.MODE_PRIVATE,
    )

    override fun read(): HxLocalSnapshot {
        val appearance = when (val result = parseHxAppearance(prefs.getString(KEY_APPEARANCE, null))) {
            is HxParseResult.Valid -> result.document
            HxParseResult.Absent, is HxParseResult.Malformed, is HxParseResult.UnsupportedSchema -> HxAppearance()
        }
        val pins = when (val result = parseHxPins(prefs.getString(KEY_PINS, null))) {
            is HxParseResult.Valid -> result.document
            HxParseResult.Absent, is HxParseResult.Malformed, is HxParseResult.UnsupportedSchema -> HxPins()
        }
        val agentOverrides = when (val result = parseHxAgentOverrides(prefs.getString(KEY_AGENTS, null))) {
            is HxParseResult.Valid -> result.document
            HxParseResult.Absent, is HxParseResult.Malformed, is HxParseResult.UnsupportedSchema -> HxAgentOverrides()
        }
        val clocks = HxDocument.values().associateWith { doc ->
            prefs.getLong(clockKey(doc), 0L)
        }
        val dirty = HxDocument.values().associateWith { doc ->
            prefs.getBoolean(dirtyKey(doc), false)
        }
        val pendingEcho = buildMap {
            HxDocument.values().forEach { doc ->
                prefs.getString(pendingEchoKey(doc), null)?.let { content ->
                    put(
                        doc,
                        HxPendingEcho(
                            content = content,
                            remoteAtUpload = prefs.getString(pendingRemoteKey(doc), null),
                            uploadedAt = prefs.getLong(pendingAtKey(doc), 0L),
                        ),
                    )
                }
            }
        }
        val legacyAppearance = if (prefs.getBoolean(KEY_LEGACY_APPEARANCE_PRESENT, false)) {
            HxLegacyAppearance(
                accentColor = prefs.getString(KEY_LEGACY_ACCENT, null),
                sentBubbleColor = prefs.getString(KEY_LEGACY_SENT, null),
                receivedBubbleColor = prefs.getString(KEY_LEGACY_RECEIVED, null),
                bubbleRadiusDp = if (prefs.contains(KEY_LEGACY_RADIUS)) prefs.getFloat(KEY_LEGACY_RADIUS, 0f) else null,
            )
        } else {
            null
        }
        val legacyPins = if (prefs.getBoolean(KEY_LEGACY_PINS_PRESENT, false)) {
            HxLegacyPins(
                ordered = if (prefs.contains(KEY_LEGACY_PINS_ORDERED)) {
                    decodeStringList(prefs.getString(KEY_LEGACY_PINS_ORDERED, null))
                } else {
                    null
                },
                unordered = if (prefs.contains(KEY_LEGACY_PINS_UNORDERED)) {
                    prefs.getStringSet(KEY_LEGACY_PINS_UNORDERED, null)?.toSet()
                } else {
                    null
                },
            )
        } else {
            null
        }
        val legacyAgents = if (prefs.getBoolean(KEY_LEGACY_AGENTS_PRESENT, false)) {
            decodeBooleanMap(prefs.getString(KEY_LEGACY_AGENTS, null))
        } else {
            null
        }
        return HxLocalSnapshot(
            writerId = prefs.getString(KEY_WRITER_ID, null).orEmpty(),
            appearance = appearance,
            pins = pins,
            agentOverrides = agentOverrides,
            clocks = clocks,
            dirty = dirty,
            pendingEcho = pendingEcho,
            legacyAppearance = legacyAppearance,
            legacyPins = legacyPins,
            legacyAgentOverrides = legacyAgents,
            legacyImported = prefs.getBoolean(KEY_LEGACY_IMPORTED, false),
        )
    }

    override fun write(snapshot: HxLocalSnapshot): Boolean {
        val editor = prefs.edit().clear()
        editor.putString(KEY_WRITER_ID, snapshot.writerId)
        editor.putString(KEY_APPEARANCE, encodeHxAppearance(snapshot.appearance))
        editor.putString(KEY_PINS, encodeHxPins(snapshot.pins))
        editor.putString(KEY_AGENTS, encodeHxAgentOverrides(snapshot.agentOverrides))
        HxDocument.values().forEach { doc ->
            editor.putLong(clockKey(doc), snapshot.clocks[doc] ?: 0L)
            editor.putBoolean(dirtyKey(doc), snapshot.dirty[doc] ?: false)
            val pending = snapshot.pendingEcho[doc]
            if (pending != null) {
                editor.putString(pendingEchoKey(doc), pending.content)
                if (pending.remoteAtUpload != null) {
                    editor.putString(pendingRemoteKey(doc), pending.remoteAtUpload)
                }
                editor.putLong(pendingAtKey(doc), pending.uploadedAt)
            }
        }
        snapshot.legacyAppearance?.let { legacy ->
            editor.putBoolean(KEY_LEGACY_APPEARANCE_PRESENT, true)
            legacy.accentColor?.let { editor.putString(KEY_LEGACY_ACCENT, it) }
            legacy.sentBubbleColor?.let { editor.putString(KEY_LEGACY_SENT, it) }
            legacy.receivedBubbleColor?.let { editor.putString(KEY_LEGACY_RECEIVED, it) }
            legacy.bubbleRadiusDp?.let { editor.putFloat(KEY_LEGACY_RADIUS, it) }
        }
        snapshot.legacyPins?.let { legacy ->
            editor.putBoolean(KEY_LEGACY_PINS_PRESENT, true)
            legacy.ordered?.let { editor.putString(KEY_LEGACY_PINS_ORDERED, encodeStringList(it)) }
            legacy.unordered?.let { editor.putStringSet(KEY_LEGACY_PINS_UNORDERED, it) }
        }
        snapshot.legacyAgentOverrides?.let { legacy ->
            editor.putBoolean(KEY_LEGACY_AGENTS_PRESENT, true)
            editor.putString(KEY_LEGACY_AGENTS, encodeBooleanMap(legacy))
        }
        editor.putBoolean(KEY_LEGACY_IMPORTED, snapshot.legacyImported)
        return editor.commit().also { committed ->
            if (!committed) {
                Timber.e("Failed to persist HX settings for session")
            }
        }
    }

    private fun clockKey(doc: HxDocument) = "clock_${doc.keyName}"
    private fun dirtyKey(doc: HxDocument) = "dirty_${doc.keyName}"
    private fun pendingEchoKey(doc: HxDocument) = "pending_echo_${doc.keyName}"
    private fun pendingRemoteKey(doc: HxDocument) = "pending_remote_${doc.keyName}"
    private fun pendingAtKey(doc: HxDocument) = "pending_at_${doc.keyName}"

    private fun encodeStringList(values: List<String>): String = buildJsonArray {
        values.forEach { add(JsonPrimitive(it)) }
    }.toString()

    private fun decodeStringList(raw: String?): List<String>? {
        if (raw == null) return null
        return try {
            (Json.parseToJsonElement(raw) as JsonArray).mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        } catch (_: Exception) {
            null
        }
    }

    private fun encodeBooleanMap(values: Map<String, Boolean>): String = buildJsonObject {
        values.toSortedMap().forEach { (key, value) -> put(key, JsonPrimitive(value)) }
    }.toString()

    private fun decodeBooleanMap(raw: String?): Map<String, Boolean>? {
        if (raw == null) return null
        return try {
            (Json.parseToJsonElement(raw) as JsonObject).mapNotNull { (key, element) ->
                val primitive = element as? JsonPrimitive ?: return@mapNotNull null
                if (primitive.isString) return@mapNotNull null
                val value = primitive.booleanOrNull ?: return@mapNotNull null
                key to value
            }.toMap()
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val KEY_WRITER_ID = "writer_id"
        const val KEY_APPEARANCE = "appearance_doc"
        const val KEY_PINS = "pins_doc"
        const val KEY_AGENTS = "agents_doc"
        const val KEY_LEGACY_IMPORTED = "legacy_imported"
        const val KEY_LEGACY_APPEARANCE_PRESENT = "legacy_appearance_present"
        const val KEY_LEGACY_ACCENT = "legacy_accent"
        const val KEY_LEGACY_SENT = "legacy_sent"
        const val KEY_LEGACY_RECEIVED = "legacy_received"
        const val KEY_LEGACY_RADIUS = "legacy_radius"
        const val KEY_LEGACY_PINS_PRESENT = "legacy_pins_present"
        const val KEY_LEGACY_PINS_ORDERED = "legacy_pins_ordered"
        const val KEY_LEGACY_PINS_UNORDERED = "legacy_pins_unordered"
        const val KEY_LEGACY_AGENTS_PRESENT = "legacy_agents_present"
        const val KEY_LEGACY_AGENTS = "legacy_agents"
    }
}

internal interface HxLegacySource {
    fun read(): HxLegacySnapshot
    fun clear()
}

internal class SharedPreferencesHxLegacySource(context: Context) : HxLegacySource {
    private val appContext = context.applicationContext
    private val customisationPrefs = appContext.getSharedPreferences(PREFS_CUSTOMISATION, Context.MODE_PRIVATE)
    private val pinsPrefs = appContext.getSharedPreferences(PREFS_PINS, Context.MODE_PRIVATE)
    private val agentsPrefs = appContext.getSharedPreferences(PREFS_AGENTS, Context.MODE_PRIVATE)

    override fun read(): HxLegacySnapshot {
        val appearance = readAppearance()
        val pins = readPins()
        val agents = readAgents()
        return HxLegacySnapshot(
            appearance = appearance?.takeUnless { it.isEmpty },
            pins = pins?.takeUnless { it.isEmpty },
            agentOverrides = agents?.takeUnless { it.isEmpty() },
        )
    }

    private fun readAppearance(): HxLegacyAppearance? {
        val accent = if (customisationPrefs.contains(KEY_ACCENT)) {
            hxColorFromLegacyArgb(customisationPrefs.getLong(KEY_ACCENT, 0L))
        } else {
            null
        }
        val sent = if (customisationPrefs.contains(KEY_SENT)) {
            hxColorFromLegacyArgb(customisationPrefs.getLong(KEY_SENT, 0L))
        } else {
            null
        }
        val received = if (customisationPrefs.contains(KEY_RECEIVED)) {
            hxColorFromLegacyArgb(customisationPrefs.getLong(KEY_RECEIVED, 0L))
        } else {
            null
        }
        val radius = if (customisationPrefs.contains(KEY_RADIUS)) {
            HxSettingsContract.clampRadius(customisationPrefs.getFloat(KEY_RADIUS, HxSettingsContract.DEFAULT_BUBBLE_RADIUS_DP))
        } else {
            null
        }
        val appearance = HxLegacyAppearance(
            accentColor = accent,
            sentBubbleColor = sent,
            receivedBubbleColor = received,
            bubbleRadiusDp = radius,
        )
        return appearance.takeUnless { it.isEmpty }
    }

    private fun readPins(): HxLegacyPins? {
        val ordered = if (pinsPrefs.contains(KEY_PINS_ORDERED)) {
            parseLegacyOrder(pinsPrefs.getString(KEY_PINS_ORDERED, "").orEmpty())
        } else {
            null
        }
        val unordered = if (ordered == null && pinsPrefs.contains(KEY_PINS_UNORDERED)) {
            pinsPrefs.getStringSet(KEY_PINS_UNORDERED, emptySet()).orEmpty()
                .filter { it.isNotBlank() }
                .toSet()
        } else {
            null
        }
        if (ordered != null) return HxLegacyPins(ordered = ordered)
        if (!unordered.isNullOrEmpty()) return HxLegacyPins(unordered = unordered)
        return null
    }

    private fun readAgents(): Map<String, Boolean>? {
        val manualAi = agentsPrefs.getStringSet(KEY_MANUAL_AI, emptySet()).orEmpty()
        val manualNotAi = agentsPrefs.getStringSet(KEY_MANUAL_NOT_AI, emptySet()).orEmpty()
        val overrides = legacyAgentOverridesToMap(manualAi, manualNotAi)
        return overrides.takeUnless { it.isEmpty() }
    }

    override fun clear() {
        customisationPrefs.edit()
            .remove(KEY_ACCENT)
            .remove(KEY_SENT)
            .remove(KEY_RECEIVED)
            .remove(KEY_RADIUS)
            .commit()
        pinsPrefs.edit()
            .remove(KEY_PINS_ORDERED)
            .remove(KEY_PINS_UNORDERED)
            .commit()
        // Keep the agent detection cache; only remove the legacy manual override sets.
        agentsPrefs.edit()
            .remove(KEY_MANUAL_AI)
            .remove(KEY_MANUAL_NOT_AI)
            .commit()
    }

    private fun parseLegacyOrder(raw: String): List<String> = raw
        .split("\n")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()

    private companion object {
        const val PREFS_CUSTOMISATION = "element_xx_customisation"
        const val PREFS_PINS = "element_xx_pins"
        const val PREFS_AGENTS = "element_xx_agents"

        const val KEY_ACCENT = "accent"
        const val KEY_SENT = "sent_bubble"
        const val KEY_RECEIVED = "received_bubble"
        const val KEY_RADIUS = "bubble_radius"

        const val KEY_PINS_ORDERED = "pinned_room_ids_ordered"
        const val KEY_PINS_UNORDERED = "pinned_room_ids"

        const val KEY_MANUAL_AI = "manual_ai_rooms"
        const val KEY_MANUAL_NOT_AI = "manual_not_ai_rooms"
    }
}

internal data class HxLegacyClaim(
    val ownerUserId: String? = null,
    val copied: Boolean = false,
)

internal interface HxLegacyClaimStore {
    fun read(): HxLegacyClaim
    fun write(claim: HxLegacyClaim): Boolean
}

internal class SharedPreferencesHxLegacyClaimStore(context: Context) : HxLegacyClaimStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun read(): HxLegacyClaim = HxLegacyClaim(
        ownerUserId = prefs.getString(KEY_OWNER, null),
        copied = prefs.getBoolean(KEY_COPIED, false),
    )

    override fun write(claim: HxLegacyClaim): Boolean {
        return prefs.edit()
            .apply {
                if (claim.ownerUserId == null) remove(KEY_OWNER) else putString(KEY_OWNER, claim.ownerUserId)
                putBoolean(KEY_COPIED, claim.copied)
            }
            .commit()
            .also { committed ->
                if (!committed) {
                    Timber.e("Failed to persist HX legacy claim")
                }
            }
    }

    private companion object {
        const val PREFS_NAME = "element_xx_legacy_migration"
        const val KEY_OWNER = "claimed_by"
        const val KEY_COPIED = "copied"
    }
}
