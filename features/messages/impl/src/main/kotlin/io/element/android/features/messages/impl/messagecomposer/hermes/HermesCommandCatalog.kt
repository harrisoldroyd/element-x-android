/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.features.messages.impl.messagecomposer.hermes

import io.element.android.libraries.designsystem.hx.HX_AGENT_USER_IDS
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.UUID

internal const val HERMES_CATALOG_REQUEST_EVENT = "io.elementxx.hermes.catalog.request"
internal const val HERMES_CATALOG_RESPONSE_EVENT = "io.elementxx.hermes.catalog.response"

data class HermesCommand(
    val name: String,
    val description: String,
)

internal object HermesCommandCatalog {
    private val CommandNamePattern = Regex("[a-z0-9][a-z0-9_-]*")
    fun isEligibleRoom(
        isInThread: Boolean,
        isDirect: Boolean,
        isDm: Boolean,
        isEncrypted: Boolean?,
        activeMembersCount: Long,
        directMemberId: String?,
    ): Boolean =
        !isInThread &&
            isDirect &&
            isDm &&
            isEncrypted == true &&
            activeMembersCount == 2L &&
            directMemberId?.let { it in HX_AGENT_USER_IDS } == true

    fun newRequestId(): String = UUID.randomUUID().toString()

    fun requestContent(requestId: String): String = JSONObject()
        .put("version", 1)
        .put("request_id", requestId)
        .toString()

    fun query(message: String, dismissedMessage: String? = null): String? {
        if (message == dismissedMessage || !message.startsWith('!')) return null
        val commandText = message.substring(1)
        if (commandText.any(Char::isWhitespace)) return null
        return commandText
    }

    fun shouldRetryRequest(startedRevision: Int, currentRevision: Int): Boolean =
        currentRevision > startedRevision

    fun isCurrentRequest(requestGeneration: Int, currentGeneration: Int): Boolean =
        requestGeneration == currentGeneration

    fun suggestions(commands: List<HermesCommand>, query: String?): List<HermesCommand> =
        query?.let { prefix ->
            commands.asSequence()
                .filter { it.name.startsWith(prefix, ignoreCase = true) }
                .toList()
        }.orEmpty()

    /**
     * Returns commands only for a response whose event envelope and contract fields match the
     * outstanding request. Event identity is supplied by the Matrix timeline, not event content.
     */
    fun parseResponse(
        originalEventJson: String,
        eventSender: String,
        expectedSender: String,
        expectedRequestId: String,
        expectedRequester: String,
    ): List<HermesCommand>? {
        if (eventSender != expectedSender || expectedSender !in HX_AGENT_USER_IDS) return null
        return try {
            val event = JSONObject(originalEventJson)
            if (event.optString("type") != HERMES_CATALOG_RESPONSE_EVENT ||
                event.optString("sender") != eventSender
            ) {
                return null
            }

            val content = event.getJSONObject("content")
            if (content.opt("version") != 1 ||
                content.getString("request_id") != expectedRequestId ||
                content.getString("requester") != expectedRequester
            ) {
                return null
            }

            content.getJSONArray("commands").toCommands()
        } catch (_: JSONException) {
            null
        }
    }

    private fun JSONArray.toCommands(): List<HermesCommand>? {
        val commands = ArrayList<HermesCommand>(length())
        val names = HashSet<String>(length())
        for (index in 0 until length()) {
            val item = optJSONObject(index)
            if (item != null) {
                val name = item.optString("name")
                val description = item.optString("description")
                val hasParameters = item.has("parameters") && item.opt("parameters") != JSONObject.NULL
                val hasValidName = name.matches(CommandNamePattern)
                val hasDescription = description.isNotBlank()
                if (hasValidName && hasParameters && hasDescription) {
                    if (names.add(name)) {
                        commands += HermesCommand(name, description)
                    }
                }
            }
        }
        return commands.takeIf { it.isNotEmpty() || length() == 0 }
    }
}
