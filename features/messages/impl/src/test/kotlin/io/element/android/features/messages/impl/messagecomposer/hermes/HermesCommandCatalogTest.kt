/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.features.messages.impl.messagecomposer.hermes

import com.google.common.truth.Truth.assertThat
import io.element.android.tests.testutils.robolectric.RobolectricTest
import org.junit.Test

class HermesCommandCatalogTest : RobolectricTest() {
    @Test
    fun `room eligibility requires encrypted direct one-to-one with known Hermes member`() {
        assertThat(
            HermesCommandCatalog.isEligibleRoom(
                isInThread = false,
                isDirect = true,
                isDm = true,
                isEncrypted = true,
                activeMembersCount = 2,
                directMemberId = BOT,
            )
        ).isTrue()
        assertThat(
            HermesCommandCatalog.isEligibleRoom(false, true, true, false, 2, BOT)
        ).isFalse()
        assertThat(
            HermesCommandCatalog.isEligibleRoom(false, true, true, true, 3, BOT)
        ).isFalse()
        assertThat(
            HermesCommandCatalog.isEligibleRoom(false, true, true, true, 2, "@unknown:example.org")
        ).isFalse()
        assertThat(
            HermesCommandCatalog.isEligibleRoom(true, true, true, true, 2, BOT)
        ).isFalse()
    }

    @Test
    fun `query only activates for a command at the beginning without arguments`() {
        assertThat(HermesCommandCatalog.query("!")).isEqualTo("")
        assertThat(HermesCommandCatalog.query("!summ")).isEqualTo("summ")
        assertThat(HermesCommandCatalog.query("!3-statement-model")).isEqualTo("3-statement-model")
        assertThat(HermesCommandCatalog.query("!summarize", dismissedMessage = "!summarize")).isNull()
        assertThat(HermesCommandCatalog.query("!summarizex", dismissedMessage = "!summarize")).isEqualTo("summarizex")
        assertThat(HermesCommandCatalog.query("hello !summ")).isNull()
        assertThat(HermesCommandCatalog.query(" !summ")).isNull()
        assertThat(HermesCommandCatalog.query("!summ argument")).isNull()
        assertThat(HermesCommandCatalog.query("/summ")).isNull()
        assertThat(HermesCommandCatalog.query("/!summ")).isNull()
    }

    @Test
    fun `suggestions retain all prefix matches for scrolling`() {
        val commands = listOf(
            HermesCommand("neon", "Neon"),
            HermesCommand("nearby", "Nearby"),
            HermesCommand("nested", "Nested"),
            HermesCommand("network", "Network"),
            HermesCommand("next", "Next"),
            HermesCommand("other", "Other"),
        )

        assertThat(HermesCommandCatalog.suggestions(commands, null)).isEmpty()
        assertThat(HermesCommandCatalog.suggestions(commands, "")).hasSize(6)
        assertThat(HermesCommandCatalog.suggestions(commands, "Ne")).containsExactlyElementsIn(commands.take(5)).inOrder()
        assertThat(HermesCommandCatalog.suggestions(commands, "ne"))
            .containsExactly(
                HermesCommand("neon", "Neon"),
                HermesCommand("nearby", "Nearby"),
                HermesCommand("nested", "Nested"),
                HermesCommand("network", "Network"),
                HermesCommand("next", "Next"),
            )
            .inOrder()
    }

    @Test
    fun `failed requests retry only after query state changes`() {
        assertThat(HermesCommandCatalog.shouldRetryRequest(startedRevision = 4, currentRevision = 4)).isFalse()
        assertThat(HermesCommandCatalog.shouldRetryRequest(startedRevision = 4, currentRevision = 5)).isTrue()
        assertThat(HermesCommandCatalog.isCurrentRequest(requestGeneration = 7, currentGeneration = 8)).isFalse()
        assertThat(HermesCommandCatalog.isCurrentRequest(requestGeneration = 8, currentGeneration = 8)).isTrue()
    }

    @Test
    fun `response accepts only matching type sender version request and requester`() {
        val result = HermesCommandCatalog.parseResponse(
            originalEventJson = eventJson(sender = BOT, requestId = REQUEST_ID, requester = REQUESTER),
            eventSender = BOT,
            expectedSender = BOT,
            expectedRequestId = REQUEST_ID,
            expectedRequester = REQUESTER,
        )

        assertThat(result).containsExactly(HermesCommand("summarize", "Summarize this room"))
    }

    @Test
    fun `response rejects stale duplicate identity mismatch and encrypted envelope`() {
        val json = eventJson(sender = BOT, requestId = REQUEST_ID, requester = REQUESTER)
        assertRejected(json, eventSender = BOT, requestId = "stale")
        assertThat(
            HermesCommandCatalog.parseResponse(
                originalEventJson = json,
                eventSender = BOT,
                expectedSender = "@other:example.org",
                expectedRequestId = REQUEST_ID,
                expectedRequester = REQUESTER,
            )
        ).isNull()
        assertRejected(json, eventSender = "@other:example.org", requestId = REQUEST_ID)
        assertRejected(json, eventSender = REQUESTER, requestId = REQUEST_ID)
        assertRejected(
            json.replace(""""requester":"$REQUESTER"""", """"requester":"@other:example.org""""),
            BOT,
            REQUEST_ID,
        )
        assertRejected(
            json.replace(""""version":1""", """"version":2"""),
            BOT,
            REQUEST_ID,
        )
        assertRejected(
            json.replace(""""version":1""", """"version":"1""""),
            BOT,
            REQUEST_ID,
        )
        assertRejected(
            """{"type":"m.room.encrypted","sender":"$BOT","content":{"ciphertext":"hidden"}}""",
            BOT,
            REQUEST_ID,
        )
        assertRejected(
            eventJson(sender = BOT, requestId = REQUEST_ID, requester = REQUESTER)
                .replace(""""type":"$HERMES_CATALOG_RESPONSE_EVENT"""", """"type":"io.elementxx.hermes.catalog.request""""),
            BOT,
            REQUEST_ID,
        )
    }

    @Test
    fun `response skips malformed commands and keeps numeric slugs`() {
        val response = eventJson(
            sender = BOT,
            requestId = REQUEST_ID,
            requester = REQUESTER,
            commands = """
                [
                    {"name":"!bad","description":"Bad prefix","parameters":{}},
                    {"name":"3-statement-model","description":"Model","parameters":{}}
                ]
            """.trimIndent(),
        )

        assertThat(
            HermesCommandCatalog.parseResponse(
                originalEventJson = response,
                eventSender = BOT,
                expectedSender = BOT,
                expectedRequestId = REQUEST_ID,
                expectedRequester = REQUESTER,
            )
        ).containsExactly(HermesCommand("3-statement-model", "Model"))
    }

    @Test
    fun `response rejects invalid json without throwing`() {
        assertRejected("{", BOT, REQUEST_ID)
        assertRejected(
            """
                {
                    "type":"$HERMES_CATALOG_RESPONSE_EVENT",
                    "sender":"$BOT",
                    "content":{
                        "version":1,
                        "request_id":"$REQUEST_ID",
                        "requester":"$REQUESTER",
                        "commands":{}
                    }
                }
            """.trimIndent(),
            BOT,
            REQUEST_ID,
        )
    }

    @Test
    fun `response accepts an explicitly empty catalog`() {
        val response = eventJson(
            sender = BOT,
            requestId = REQUEST_ID,
            requester = REQUESTER,
            commands = "[]",
        )

        assertThat(
            HermesCommandCatalog.parseResponse(
                originalEventJson = response,
                eventSender = BOT,
                expectedSender = BOT,
                expectedRequestId = REQUEST_ID,
                expectedRequester = REQUESTER,
            )
        ).isEmpty()
    }

    @Test
    fun `response rejects malformed command names`() {
        val invalid = eventJson(
            sender = BOT,
            requestId = REQUEST_ID,
            requester = REQUESTER,
            commands = """[{"name":"!summarize","description":"Bad prefix","parameters":{}}]""",
        )
        assertRejected(invalid, BOT, REQUEST_ID)
        assertRejected(
            eventJson(sender = BOT, requestId = REQUEST_ID, requester = REQUESTER, commands = "[{bad json]"),
            BOT,
            REQUEST_ID,
        )
    }

    private fun assertRejected(json: String, eventSender: String, requestId: String) {
        assertThat(
            HermesCommandCatalog.parseResponse(
                originalEventJson = json,
                eventSender = eventSender,
                expectedSender = BOT,
                expectedRequestId = requestId,
                expectedRequester = REQUESTER,
            )
        ).isNull()
    }

    private fun eventJson(
        sender: String,
        requestId: String,
        requester: String,
        commands: String = """[{"name":"summarize","description":"Summarize this room","parameters":{}}]""",
    ) = """{"type":"$HERMES_CATALOG_RESPONSE_EVENT","sender":"$sender","content":{""" +
        """"version":1,"request_id":"$requestId","requester":"$requester","commands":$commands}}"""

    private companion object {
        const val BOT = "@cos:op3060.tail0a84e3.ts.net"
        const val REQUESTER = "@me:example.org"
        const val REQUEST_ID = "c6b8cfdd-01e1-43aa-9a87-57fc41e68a57"
    }
}
