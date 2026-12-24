/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.hxsettings.impl

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.element.android.libraries.hxsettings.api.HxAccountDataSource
import io.element.android.libraries.hxsettings.api.HxAgentOverrides
import io.element.android.libraries.hxsettings.api.HxAppearance
import io.element.android.libraries.hxsettings.api.HxLegacySnapshot
import io.element.android.libraries.hxsettings.api.HxParseResult
import io.element.android.libraries.hxsettings.api.HxPins
import io.element.android.libraries.hxsettings.api.HxSettingsContract
import io.element.android.libraries.hxsettings.api.HxStamp
import io.element.android.libraries.hxsettings.api.encodeHxAgentOverrides
import io.element.android.libraries.hxsettings.api.encodeHxAppearance
import io.element.android.libraries.hxsettings.api.encodeHxPins
import io.element.android.libraries.hxsettings.api.mergeHxAgentOverrides
import io.element.android.libraries.hxsettings.api.mergeHxAppearance
import io.element.android.libraries.hxsettings.api.mergeHxPins
import io.element.android.libraries.hxsettings.api.parseHxAgentOverrides
import io.element.android.libraries.hxsettings.api.parseHxAppearance
import io.element.android.libraries.hxsettings.api.parseHxPins
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Test

/**
 * Cross-language conformance tests driven by the shared `hx-settings-sync-interop.json` fixture.
 * The desktop implementation has an equivalent test consuming the same fixture, so both sides
 * parse and emit the exact same canonical schema-1 account-data documents.
 */
class HxSettingsInteropTest {
    private val fixture: JsonObject by lazy {
        val stream = HxSettingsInteropTest::class.java.classLoader
            ?.getResourceAsStream("hx-settings-sync-interop.json")
            ?: error("Missing hx-settings-sync-interop.json test resource")
        Json.parseToJsonElement(stream.bufferedReader().use { it.readText() }).jsonObject
    }

    @Test
    fun `shared codec fixture round-trips both writers' documents and rejects malformed ones`() {
        for (case in fixture.getValue("codecCases").jsonArray.map { it.jsonObject }) {
            val name = case.requiredString("name")
            val kind = case.requiredString("kind")
            val reject = case["reject"]?.jsonPrimitive?.booleanOrNull == true
            val canonical = if (reject) null else case.requiredString("canonical")
            for (input in case.getValue("inputs").jsonArray.map { it.jsonPrimitive.content }) {
                when (kind) {
                    "appearance" -> {
                        val parsed = parseHxAppearance(input)
                        if (reject) {
                            assertWithMessage("$name should reject input").that(parsed !is HxParseResult.Valid).isTrue()
                        } else {
                            assertWithMessage("$name should parse $input").that(parsed)
                                .isInstanceOf(HxParseResult.Valid::class.java)
                            val document = (parsed as HxParseResult.Valid).document
                            assertWithMessage("$name canonical output").that(encodeHxAppearance(document))
                                .isEqualTo(canonical)
                            case["effective"]?.let { effective ->
                                assertEffectiveAppearance(document, effective.jsonObject, name)
                            }
                        }
                    }
                    "pins" -> {
                        val parsed = parseHxPins(input)
                        if (reject) {
                            assertWithMessage("$name should reject input").that(parsed !is HxParseResult.Valid).isTrue()
                        } else {
                            assertWithMessage("$name should parse $input").that(parsed)
                                .isInstanceOf(HxParseResult.Valid::class.java)
                            val document = (parsed as HxParseResult.Valid).document
                            assertWithMessage("$name canonical output").that(encodeHxPins(document))
                                .isEqualTo(canonical)
                            assertWithMessage("$name round-trip").that(parseHxPins(canonical))
                                .isEqualTo(HxParseResult.Valid(document))
                            case["orderedPins"]?.let { ordered ->
                                assertWithMessage("$name pin order").that(document.pinnedRoomIdsOrdered())
                                    .isEqualTo(ordered.jsonArray.map { it.jsonPrimitive.content })
                            }
                        }
                    }
                    "overrides" -> {
                        val parsed = parseHxAgentOverrides(input)
                        if (reject) {
                            assertWithMessage("$name should reject input").that(parsed !is HxParseResult.Valid).isTrue()
                        } else {
                            assertWithMessage("$name should parse $input").that(parsed)
                                .isInstanceOf(HxParseResult.Valid::class.java)
                            val document = (parsed as HxParseResult.Valid).document
                            assertWithMessage("$name canonical output").that(encodeHxAgentOverrides(document))
                                .isEqualTo(canonical)
                            assertWithMessage("$name round-trip").that(parseHxAgentOverrides(canonical))
                                .isEqualTo(HxParseResult.Valid(document))
                        }
                    }
                    else -> error("Unknown fixture kind $kind")
                }
            }
        }
    }

    @Test
    fun `shared merge fixture is commutative associative and idempotent across both languages`() {
        for (case in fixture.getValue("mergeCases").jsonArray.map { it.jsonObject }) {
            val name = case.requiredString("name")
            val kind = case.requiredString("kind")
            val left = case.requiredString("left")
            val right = case.requiredString("right")
            val expected = case.requiredString("merged")
            when (kind) {
                "appearance" -> {
                    val leftDoc = parseValidAppearance(left, name)
                    val rightDoc = parseValidAppearance(right, name)
                    val merged = mergeHxAppearance(leftDoc, rightDoc)
                    assertWithMessage("$name left+right").that(encodeHxAppearance(merged))
                        .isEqualTo(expected)
                    assertWithMessage("$name right+left")
                        .that(encodeHxAppearance(mergeHxAppearance(rightDoc, leftDoc)))
                        .isEqualTo(expected)
                    assertWithMessage("$name idempotent")
                        .that(encodeHxAppearance(mergeHxAppearance(merged, merged)))
                        .isEqualTo(expected)
                    assertWithMessage("$name absorbing")
                        .that(encodeHxAppearance(mergeHxAppearance(merged, leftDoc)))
                        .isEqualTo(expected)
                }
                "pins" -> {
                    val leftDoc = parseValidPins(left, name)
                    val rightDoc = parseValidPins(right, name)
                    val merged = mergeHxPins(leftDoc, rightDoc)
                    assertWithMessage("$name left+right").that(encodeHxPins(merged))
                        .isEqualTo(expected)
                    assertWithMessage("$name right+left")
                        .that(encodeHxPins(mergeHxPins(rightDoc, leftDoc)))
                        .isEqualTo(expected)
                    assertWithMessage("$name idempotent")
                        .that(encodeHxPins(mergeHxPins(merged, merged)))
                        .isEqualTo(expected)
                    assertWithMessage("$name absorbing")
                        .that(encodeHxPins(mergeHxPins(merged, leftDoc)))
                        .isEqualTo(expected)
                    case["orderedPins"]?.let { ordered ->
                        assertWithMessage("$name pin order").that(merged.pinnedRoomIdsOrdered())
                            .isEqualTo(ordered.jsonArray.map { it.jsonPrimitive.content })
                    }
                }
                "overrides" -> {
                    val leftDoc = parseValidOverrides(left, name)
                    val rightDoc = parseValidOverrides(right, name)
                    val merged = mergeHxAgentOverrides(leftDoc, rightDoc)
                    assertWithMessage("$name left+right").that(encodeHxAgentOverrides(merged))
                        .isEqualTo(expected)
                    assertWithMessage("$name right+left")
                        .that(encodeHxAgentOverrides(mergeHxAgentOverrides(rightDoc, leftDoc)))
                        .isEqualTo(expected)
                    assertWithMessage("$name idempotent")
                        .that(encodeHxAgentOverrides(mergeHxAgentOverrides(merged, merged)))
                        .isEqualTo(expected)
                    assertWithMessage("$name absorbing")
                        .that(encodeHxAgentOverrides(mergeHxAgentOverrides(merged, leftDoc)))
                        .isEqualTo(expected)
                }
                else -> error("Unknown fixture kind $kind")
            }
        }
    }

    @Test
    fun `offline local edits merge with desktop-authored documents and upload canonical wires`() = runTest {
        val scenario = fixture.getValue("offlineScenario").jsonObject
        val localWriterId = scenario.requiredString("localWriterId")
        val store = InteropLocalStore(HxLocalSnapshot(writerId = localWriterId))
        val repository = DefaultHxSettingsRepository(
            sessionUserId = "@alice:example.org",
            store = store,
            claimStore = InteropClaimStore(),
            legacySource = EmptyLegacySource(),
            nowMillis = { 1_000_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val edits = scenario.getValue("localEdits").jsonObject
        for (edit in edits.getValue("appearance").jsonArray.map { it.jsonObject }) {
            when (val field = edit.requiredString("field")) {
                "accentColor" -> repository.setAccentColor(edit.getValue("value").jsonPrimitive.content)
                "sentBubbleColor" -> repository.setSentBubbleColor(edit.getValue("value").jsonPrimitive.content)
                "receivedBubbleColor" -> repository.setReceivedBubbleColor(edit.getValue("value").jsonPrimitive.content)
                "bubbleRadius" -> repository.setBubbleRadius(
                    edit.getValue("value").jsonPrimitive.doubleOrNull?.toFloat() ?: error("Invalid radius")
                )
                else -> error("Unknown appearance field $field")
            }
        }
        for (edit in edits.getValue("pins").jsonArray.map { it.jsonObject }) {
            repository.setPinned(edit.requiredString("roomId"), edit.requiredBoolean("pinned"))
        }
        for (edit in edits.getValue("overrides").jsonArray.map { it.jsonObject }) {
            repository.setAgentOverride(edit.requiredString("roomId"), edit.nullableBoolean("value"))
        }

        val remote = scenario.getValue("remote").jsonObject
        val source = InteropAccountDataSource(
            mutableMapOf(
                HxSettingsContract.EVENT_TYPE_APPEARANCE to remote.requiredString("appearance"),
                HxSettingsContract.EVENT_TYPE_PINS to remote.requiredString("pins"),
                HxSettingsContract.EVENT_TYPE_AGENT_OVERRIDES to remote.requiredString("overrides"),
            )
        )
        source.failReads = true
        repository.syncWithRemote(source)
        assertThat(source.setCount).isEqualTo(0)
        assertThat(source.data[HxSettingsContract.EVENT_TYPE_PINS]).isEqualTo(remote.requiredString("pins"))

        source.failReads = false
        repository.syncWithRemote(source)

        val merged = scenario.getValue("merged").jsonObject
        assertThat(source.data[HxSettingsContract.EVENT_TYPE_APPEARANCE])
            .isEqualTo(merged.requiredString("appearance"))
        assertThat(source.data[HxSettingsContract.EVENT_TYPE_PINS]).isEqualTo(merged.requiredString("pins"))
        assertThat(source.data[HxSettingsContract.EVENT_TYPE_AGENT_OVERRIDES])
            .isEqualTo(merged.requiredString("overrides"))
        assertThat(encodeHxAppearance(store.snapshot.appearance)).isEqualTo(merged.requiredString("appearance"))
        assertThat(encodeHxPins(store.snapshot.pins)).isEqualTo(merged.requiredString("pins"))
        assertThat(encodeHxAgentOverrides(store.snapshot.agentOverrides))
            .isEqualTo(merged.requiredString("overrides"))

        val effective = scenario.getValue("effective").jsonObject
        assertEffectiveAppearance(store.snapshot.appearance, effective.getValue("appearance").jsonObject, "offline merge")
        val orderedPins = effective.getValue("orderedPins").jsonArray.map { it.jsonPrimitive.content }
        assertThat(repository.pinnedRoomIdsOrdered.value).isEqualTo(orderedPins)
        val visibleOverrides = effective.getValue("visibleOverrides").jsonObject
            .mapValues { it.value.jsonPrimitive.booleanOrNull ?: error("Invalid override visibility") }
        assertThat(repository.agentOverrides.value).isEqualTo(visibleOverrides)

        val setCountAfterMerge = source.setCount
        repository.syncWithRemote(source)
        assertThat(source.setCount).isEqualTo(setCountAfterMerge)

        val post = scenario.getValue("postMerge").jsonObject
        val pinEdit = post.getValue("pin").jsonObject
        repository.setPinned(pinEdit.requiredString("roomId"), pinEdit.requiredBoolean("pinned"))
        assertThat(store.snapshot.pins.entries.getValue(pinEdit.requiredString("roomId")).stamp)
            .isEqualTo(pinEdit.stamp("stamp"))
        val appearanceEdit = post.getValue("appearance").jsonObject
        repository.setAccentColor(appearanceEdit.requiredString("value"))
        assertThat(store.snapshot.appearance.accentColor?.stamp).isEqualTo(appearanceEdit.stamp("stamp"))
        val overrideEdit = post.getValue("override").jsonObject
        repository.setAgentOverride(overrideEdit.requiredString("roomId"), overrideEdit.nullableBoolean("value"))
        assertThat(store.snapshot.agentOverrides.entries.getValue(overrideEdit.requiredString("roomId")).stamp)
            .isEqualTo(overrideEdit.stamp("stamp"))
    }

    private fun assertEffectiveAppearance(document: HxAppearance, expected: JsonObject, name: String) {
        assertWithMessage("$name effective accent").that(document.effectiveAccentColor())
            .isEqualTo(expected.nullableString("accentColor"))
        assertWithMessage("$name effective sent").that(document.effectiveSentBubbleColor())
            .isEqualTo(expected.nullableString("sentBubbleColor"))
        assertWithMessage("$name effective received").that(document.effectiveReceivedBubbleColor())
            .isEqualTo(expected.nullableString("receivedBubbleColor"))
        assertWithMessage("$name effective radius").that(document.effectiveBubbleRadiusDp())
            .isEqualTo(expected.getValue("bubbleRadius").jsonPrimitive.doubleOrNull?.toFloat())
    }

    private fun parseValidAppearance(raw: String, name: String): HxAppearance =
        (parseHxAppearance(raw) as? HxParseResult.Valid ?: error("$name invalid appearance")).document

    private fun parseValidPins(raw: String, name: String): HxPins =
        (parseHxPins(raw) as? HxParseResult.Valid ?: error("$name invalid pins")).document

    private fun parseValidOverrides(raw: String, name: String): HxAgentOverrides =
        (parseHxAgentOverrides(raw) as? HxParseResult.Valid ?: error("$name invalid overrides")).document

    private fun JsonObject.requiredString(name: String): String = getValue(name).jsonPrimitive.content

    private fun JsonObject.requiredBoolean(name: String): Boolean =
        getValue(name).jsonPrimitive.booleanOrNull ?: error("Expected boolean $name")

    private fun JsonObject.nullableString(name: String): String? =
        getValue(name).let { if (it is JsonNull) null else it.jsonPrimitive.content }

    private fun JsonObject.nullableBoolean(name: String): Boolean? =
        getValue(name).let {
            if (it is JsonNull) null else it.jsonPrimitive.booleanOrNull ?: error("Expected boolean $name")
        }

    private fun JsonObject.stamp(name: String): HxStamp {
        val array: JsonArray = getValue(name).jsonArray
        return HxStamp(array[0].jsonPrimitive.long, array[1].jsonPrimitive.content)
    }

    private class InteropLocalStore(var snapshot: HxLocalSnapshot = HxLocalSnapshot()) : HxLocalStore {
        override fun read(): HxLocalSnapshot = snapshot
        override fun write(snapshot: HxLocalSnapshot): Boolean {
            this.snapshot = snapshot
            return true
        }
    }

    private class InteropClaimStore(var claim: HxLegacyClaim = HxLegacyClaim()) : HxLegacyClaimStore {
        override fun read(): HxLegacyClaim = claim
        override fun write(claim: HxLegacyClaim): Boolean {
            this.claim = claim
            return true
        }
    }

    private class EmptyLegacySource : HxLegacySource {
        override fun read(): HxLegacySnapshot = HxLegacySnapshot()
        override fun clear() = Unit
    }

    private class InteropAccountDataSource(
        val data: MutableMap<String, String?> = mutableMapOf(),
    ) : HxAccountDataSource {
        var failReads = false
        var setCount = 0

        override suspend fun getAccountData(eventType: String): Result<String?> =
            if (failReads) {
                Result.failure(IllegalStateException("offline"))
            } else {
                Result.success(data[eventType])
            }

        override suspend fun setAccountData(eventType: String, content: String): Result<Unit> {
            setCount += 1
            data[eventType] = content
            return Result.success(Unit)
        }
    }
}
