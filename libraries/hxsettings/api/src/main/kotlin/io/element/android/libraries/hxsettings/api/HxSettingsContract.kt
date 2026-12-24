/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.hxsettings.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Shared Element XX account-data contract. See `docs/hx-settings-sync.md` for the full wire format.
 */
object HxSettingsContract {
    const val SCHEMA_VERSION = 1
    const val EVENT_TYPE_APPEARANCE = "io.harris.elementxx.appearance"
    const val EVENT_TYPE_PINS = "io.harris.elementxx.pins"
    const val EVENT_TYPE_AGENT_OVERRIDES = "io.harris.elementxx.agent_overrides"

    const val MAX_SAFE_COUNTER = 9_007_199_254_740_991L
    const val DEFAULT_BUBBLE_RADIUS_DP = 12f
    const val MIN_BUBBLE_RADIUS_DP = 0f
    const val MAX_BUBBLE_RADIUS_DP = 24f

    private val WRITER_ID_REGEX = Regex("^[0-9A-Za-z-]{1,64}$")
    private val COLOR_REGEX = Regex("^#[0-9A-Fa-f]{6}$")

    fun isValidWriterId(writerId: String): Boolean = WRITER_ID_REGEX.matches(writerId)

    fun normalizeColor(input: String?): String? {
        if (input == null) return null
        val trimmed = input.trim()
        if (!COLOR_REGEX.matches(trimmed)) return null
        return trimmed.uppercase(Locale.ROOT)
    }

    fun clampRadius(radius: Float?): Float? {
        if (radius == null || !radius.isFinite()) return null
        return radius.coerceIn(MIN_BUBBLE_RADIUS_DP, MAX_BUBBLE_RADIUS_DP)
    }
}

data class HxStamp(
    val counter: Long,
    val writerId: String,
) : Comparable<HxStamp> {
    override fun compareTo(other: HxStamp): Int {
        val counterComparison = counter.compareTo(other.counter)
        return if (counterComparison != 0) counterComparison else writerId.compareTo(other.writerId)
    }
}

class HxStampIssuer(
    private val writerId: String,
    startCounter: Long,
) {
    private var counter: Long = startCounter.coerceIn(0L, HxSettingsContract.MAX_SAFE_COUNTER)

    fun next(): HxStamp {
        if (counter < HxSettingsContract.MAX_SAFE_COUNTER) {
            counter += 1
        }
        return HxStamp(counter, writerId)
    }
}

data class HxStamped<T>(
    val value: T?,
    val stamp: HxStamp,
)

data class HxAppearance(
    val accentColor: HxStamped<String?>? = null,
    val sentBubbleColor: HxStamped<String?>? = null,
    val receivedBubbleColor: HxStamped<String?>? = null,
    val bubbleRadius: HxStamped<Float?>? = null,
) {
    fun effectiveAccentColor(): String? = HxSettingsContract.normalizeColor(accentColor?.value)

    fun effectiveSentBubbleColor(): String? = HxSettingsContract.normalizeColor(sentBubbleColor?.value)

    fun effectiveReceivedBubbleColor(): String? = HxSettingsContract.normalizeColor(receivedBubbleColor?.value)

    fun effectiveBubbleRadiusDp(): Float =
        HxSettingsContract.clampRadius(bubbleRadius?.value) ?: HxSettingsContract.DEFAULT_BUBBLE_RADIUS_DP

    fun maxCounter(): Long =
        listOfNotNull(accentColor, sentBubbleColor, receivedBubbleColor, bubbleRadius)
            .maxOfOrNull { it.stamp.counter }
            ?: 0L
}

data class HxPinEntry(
    val present: Boolean,
    val stamp: HxStamp,
)

data class HxPins(
    val entries: Map<String, HxPinEntry> = emptyMap(),
) {
    fun pinnedRoomIdsOrdered(): List<String> = entries
        .filterValues { it.present }
        .entries
        .sortedWith(compareBy({ it.value.stamp.counter }, { it.value.stamp.writerId }, { it.key }))
        .map { it.key }

    fun maxCounter(): Long = entries.values.maxOfOrNull { it.stamp.counter } ?: 0L
}

data class HxAgentOverride(
    val value: Boolean?,
    val stamp: HxStamp,
)

data class HxAgentOverrides(
    val entries: Map<String, HxAgentOverride> = emptyMap(),
) {
    fun effectiveOverrides(): Map<String, Boolean?> = entries.mapValues { it.value.value }

    fun maxCounter(): Long = entries.values.maxOfOrNull { it.stamp.counter } ?: 0L
}

sealed interface HxParseResult<out T> {
    data object Absent : HxParseResult<Nothing>
    data class Valid<T>(val document: T) : HxParseResult<T>
    data class Malformed(val reason: String) : HxParseResult<Nothing>
    data class UnsupportedSchema(val schema: Long) : HxParseResult<Nothing>
}

private class HxUnsupportedSchemaException(val schema: Long) : Exception("Unsupported schema $schema")
private class HxMalformedException(message: String, cause: Throwable? = null) : Exception(message, cause)

private fun parseStamp(element: JsonElement?): HxStamp {
    val array = element as? JsonArray ?: throw HxMalformedException("stamp is not an array")
    if (array.size != 2) throw HxMalformedException("stamp must have two elements")
    val counterPrimitive = array[0] as? JsonPrimitive ?: throw HxMalformedException("stamp counter is not a number")
    if (counterPrimitive.isString) throw HxMalformedException("stamp counter is a string")
    val counter = counterPrimitive.longOrNull ?: throw HxMalformedException("stamp counter is not an integer")
    if (counter < 0 || counter > HxSettingsContract.MAX_SAFE_COUNTER) {
        throw HxMalformedException("stamp counter is out of range")
    }
    val writerPrimitive = array[1] as? JsonPrimitive ?: throw HxMalformedException("stamp writer is not a string")
    if (!writerPrimitive.isString) throw HxMalformedException("stamp writer is not a string")
    val writerId = writerPrimitive.content
    if (!HxSettingsContract.isValidWriterId(writerId)) throw HxMalformedException("invalid writer id")
    return HxStamp(counter = counter, writerId = writerId)
}

private fun parseRoot(raw: String): JsonObject {
    val element = try {
        Json.parseToJsonElement(raw)
    } catch (e: Exception) {
        throw HxMalformedException("invalid JSON: ${e.message}", e)
    }
    val obj = element as? JsonObject ?: throw HxMalformedException("root is not an object")
    val schemaPrimitive = obj["schema"] as? JsonPrimitive ?: throw HxMalformedException("missing schema")
    if (schemaPrimitive.isString) throw HxMalformedException("schema is a string")
    val schema = schemaPrimitive.longOrNull ?: throw HxMalformedException("schema is not an integer")
    if (schema > HxSettingsContract.SCHEMA_VERSION) throw HxUnsupportedSchemaException(schema)
    if (schema != HxSettingsContract.SCHEMA_VERSION.toLong()) throw HxMalformedException("unsupported schema $schema")
    return obj
}

private fun <T> parseDocument(raw: String?, parse: (JsonObject) -> T): HxParseResult<T> {
    if (raw == null) return HxParseResult.Absent
    return try {
        HxParseResult.Valid(parse(parseRoot(raw)))
    } catch (e: HxUnsupportedSchemaException) {
        HxParseResult.UnsupportedSchema(e.schema)
    } catch (e: Exception) {
        HxParseResult.Malformed(e.message ?: "malformed document")
    }
}

private fun <T> parseStamped(
    obj: JsonObject,
    name: String,
    parseValue: (JsonElement) -> T?,
): HxStamped<T?>? {
    if (!obj.containsKey(name)) return null
    val element = obj[name]
    if (element is JsonNull) throw HxMalformedException("$name is not an object")
    val entry = element as? JsonObject ?: throw HxMalformedException("$name is not an object")
    if (!entry.containsKey("value") || !entry.containsKey("stamp")) {
        throw HxMalformedException("$name is missing value or stamp")
    }
    val stamp = parseStamp(entry["stamp"])
    val value = parseValue(entry.getValue("value"))
    return HxStamped(value = value, stamp = stamp)
}

private fun parseColorValue(element: JsonElement): String? {
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: throw HxMalformedException("color value is not a string")
    if (!primitive.isString) throw HxMalformedException("color value is not a string")
    return HxSettingsContract.normalizeColor(primitive.content) ?: primitive.content
}

private fun parseRadiusValue(element: JsonElement): Float? {
    if (element is JsonNull) return null
    val primitive = element as? JsonPrimitive ?: throw HxMalformedException("radius value is not a number")
    if (primitive.isString) throw HxMalformedException("radius value is not a number")
    val value = primitive.doubleOrNull ?: throw HxMalformedException("radius value is not a number")
    if (!value.isFinite()) throw HxMalformedException("radius value is not finite")
    return HxSettingsContract.clampRadius(value.toFloat())
}

fun parseHxAppearance(raw: String?): HxParseResult<HxAppearance> = parseDocument(raw) { obj ->
    HxAppearance(
        accentColor = parseStamped(obj, "accentColor", ::parseColorValue),
        sentBubbleColor = parseStamped(obj, "sentBubbleColor", ::parseColorValue),
        receivedBubbleColor = parseStamped(obj, "receivedBubbleColor", ::parseColorValue),
        bubbleRadius = parseStamped(obj, "bubbleRadius", ::parseRadiusValue),
    )
}

fun parseHxPins(raw: String?): HxParseResult<HxPins> = parseDocument(raw) { obj ->
    val pinsElement = obj["pins"] ?: throw HxMalformedException("missing pins")
    val pinsObj = pinsElement as? JsonObject ?: throw HxMalformedException("pins is not an object")
    val entries = pinsObj.mapValues { (roomId, valueElement) ->
        if (roomId.isBlank()) throw HxMalformedException("blank room id")
        val entry = valueElement as? JsonObject ?: throw HxMalformedException("pin entry is not an object")
        if (!entry.containsKey("present") || !entry.containsKey("stamp")) {
            throw HxMalformedException("pin entry is missing present or stamp")
        }
        val presentElement = entry["present"] as? JsonPrimitive
            ?: throw HxMalformedException("pin present is not a boolean")
        if (presentElement.isString) throw HxMalformedException("pin present is not a boolean")
        val present = presentElement.booleanOrNull ?: throw HxMalformedException("pin present is not a boolean")
        HxPinEntry(present = present, stamp = parseStamp(entry["stamp"]))
    }
    HxPins(entries = entries)
}

fun parseHxAgentOverrides(raw: String?): HxParseResult<HxAgentOverrides> = parseDocument(raw) { obj ->
    val overridesElement = obj["overrides"] ?: throw HxMalformedException("missing overrides")
    val overridesObj = overridesElement as? JsonObject ?: throw HxMalformedException("overrides is not an object")
    val entries = overridesObj.mapValues { (roomId, valueElement) ->
        if (roomId.isBlank()) throw HxMalformedException("blank room id")
        val entry = valueElement as? JsonObject ?: throw HxMalformedException("override entry is not an object")
        if (!entry.containsKey("value") || !entry.containsKey("stamp")) {
            throw HxMalformedException("override entry is missing value or stamp")
        }
        val valueElementInner = entry.getValue("value")
        val value = when {
            valueElementInner is JsonNull -> null
            else -> {
                val primitive = valueElementInner as? JsonPrimitive
                    ?: throw HxMalformedException("override value is not a boolean")
                if (primitive.isString) throw HxMalformedException("override value is not a boolean")
                primitive.booleanOrNull ?: throw HxMalformedException("override value is not a boolean")
            }
        }
        HxAgentOverride(value = value, stamp = parseStamp(entry["stamp"]))
    }
    HxAgentOverrides(entries = entries)
}

private fun encodeValue(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is String -> JsonPrimitive(value)
    is Boolean -> JsonPrimitive(value)
    is Float -> when {
        !value.isFinite() -> JsonPrimitive(value.toString())
        value.toLong().toFloat() == value -> JsonPrimitive(value.toLong())
        else -> JsonPrimitive(value.toString().toDouble())
    }
    is Double -> if (value.toLong().toDouble() == value) JsonPrimitive(value.toLong()) else JsonPrimitive(value)
    is Long -> JsonPrimitive(value)
    is Int -> JsonPrimitive(value)
    else -> JsonPrimitive(value.toString())
}

private fun encodeStamp(stamp: HxStamp): JsonArray = buildJsonArray {
    add(JsonPrimitive(stamp.counter))
    add(JsonPrimitive(stamp.writerId))
}

private fun <T> encodeStamped(stamped: HxStamped<T?>): JsonObject = buildJsonObject {
    put("value", encodeValue(stamped.value))
    put("stamp", encodeStamp(stamped.stamp))
}

fun encodeHxAppearance(document: HxAppearance): String = buildJsonObject {
    put("schema", HxSettingsContract.SCHEMA_VERSION)
    document.accentColor?.let { put("accentColor", encodeStamped(it)) }
    document.sentBubbleColor?.let { put("sentBubbleColor", encodeStamped(it)) }
    document.receivedBubbleColor?.let { put("receivedBubbleColor", encodeStamped(it)) }
    document.bubbleRadius?.let { put("bubbleRadius", encodeStamped(it)) }
}.toString()

fun encodeHxPins(document: HxPins): String = buildJsonObject {
    put("schema", HxSettingsContract.SCHEMA_VERSION)
    put("pins", buildJsonObject {
        document.entries.toSortedMap().forEach { (roomId, entry) ->
            put(roomId, buildJsonObject {
                put("present", entry.present)
                put("stamp", encodeStamp(entry.stamp))
            })
        }
    })
}.toString()

fun encodeHxAgentOverrides(document: HxAgentOverrides): String = buildJsonObject {
    put("schema", HxSettingsContract.SCHEMA_VERSION)
    put("overrides", buildJsonObject {
        document.entries.toSortedMap().forEach { (roomId, entry) ->
            put(roomId, buildJsonObject {
                put("value", encodeValue(entry.value))
                put("stamp", encodeStamp(entry.stamp))
            })
        }
    })
}.toString()

private fun tieBreakKey(value: Any?): String = when (value) {
    null -> ""
    is Boolean -> if (value) "1" else "0"
    else -> value.toString()
}

private fun <T> mergeStamped(
    first: HxStamped<T?>?,
    second: HxStamped<T?>?,
): HxStamped<T?>? {
    if (first == null) return second
    if (second == null) return first
    val comparison = first.stamp.compareTo(second.stamp)
    if (comparison > 0) return first
    if (comparison < 0) return second
    // Equal stamps from the same writer are not expected; resolve deterministically for commutativity.
    return if (tieBreakKey(first.value) >= tieBreakKey(second.value)) first else second
}

fun mergeHxAppearance(first: HxAppearance, second: HxAppearance): HxAppearance = HxAppearance(
    accentColor = mergeStamped(first.accentColor, second.accentColor),
    sentBubbleColor = mergeStamped(first.sentBubbleColor, second.sentBubbleColor),
    receivedBubbleColor = mergeStamped(first.receivedBubbleColor, second.receivedBubbleColor),
    bubbleRadius = mergeStamped(first.bubbleRadius, second.bubbleRadius),
)

private fun mergePinEntries(first: HxPinEntry, second: HxPinEntry): HxPinEntry {
    val comparison = first.stamp.compareTo(second.stamp)
    if (comparison > 0) return first
    if (comparison < 0) return second
    return if (tieBreakKey(first.present) >= tieBreakKey(second.present)) first else second
}

fun mergeHxPins(first: HxPins, second: HxPins): HxPins {
    val merged = buildMap {
        putAll(first.entries)
        second.entries.forEach { (roomId, entry) ->
            put(roomId, this[roomId]?.let { mergePinEntries(it, entry) } ?: entry)
        }
    }
    return HxPins(entries = merged)
}

private fun mergeAgentEntries(first: HxAgentOverride, second: HxAgentOverride): HxAgentOverride {
    val comparison = first.stamp.compareTo(second.stamp)
    if (comparison > 0) return first
    if (comparison < 0) return second
    return if (tieBreakKey(first.value) >= tieBreakKey(second.value)) first else second
}

fun mergeHxAgentOverrides(first: HxAgentOverrides, second: HxAgentOverrides): HxAgentOverrides {
    val merged = buildMap {
        putAll(first.entries)
        second.entries.forEach { (roomId, entry) ->
            put(roomId, this[roomId]?.let { mergeAgentEntries(it, entry) } ?: entry)
        }
    }
    return HxAgentOverrides(entries = merged)
}

/** Values read from the pre-multi-account SharedPreferences. */
data class HxLegacyAppearance(
    val accentColor: String? = null,
    val sentBubbleColor: String? = null,
    val receivedBubbleColor: String? = null,
    val bubbleRadiusDp: Float? = null,
) {
    val isEmpty: Boolean
        get() = accentColor == null && sentBubbleColor == null && receivedBubbleColor == null && bubbleRadiusDp == null
}

data class HxLegacyPins(
    val ordered: List<String>? = null,
    val unordered: Set<String>? = null,
) {
    val isEmpty: Boolean
        get() = ordered.isNullOrEmpty() && unordered.isNullOrEmpty()
}

data class HxLegacySnapshot(
    val appearance: HxLegacyAppearance? = null,
    val pins: HxLegacyPins? = null,
    val agentOverrides: Map<String, Boolean>? = null,
) {
    val isEmpty: Boolean
        get() = appearance?.isEmpty ?: true &&
            pins?.isEmpty ?: true &&
            agentOverrides.isNullOrEmpty()
}

/** Manual-AI wins when both legacy sets contain a room, matching Android's old runtime behaviour. */
fun legacyAgentOverridesToMap(
    manualAi: Set<String>,
    manualNotAi: Set<String>,
): Map<String, Boolean> = buildMap {
    manualNotAi.forEach { roomId -> if (roomId.isNotBlank()) put(roomId, false) }
    manualAi.forEach { roomId -> if (roomId.isNotBlank()) put(roomId, true) }
}

fun legacyOrderedRoomIds(pins: HxLegacyPins): List<String>? {
    pins.ordered?.let { ordered ->
        return ordered.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
    return null
}

fun orderLegacyPinsAfterMigration(
    displayedRoomIds: List<String>,
    legacyPinned: Set<String>,
    explicitPins: List<String>,
): List<String> {
    val result = LinkedHashSet<String>()
    displayedRoomIds.forEach { roomId ->
        if (roomId in legacyPinned) result.add(roomId)
    }
    legacyPinned.filterNot { it in result }.sorted().forEach { result.add(it) }
    explicitPins.forEach { result.add(it) }
    return result.toList()
}

fun migrateLegacyAppearance(
    remote: HxAppearance,
    legacy: HxLegacyAppearance,
    issueStamp: () -> HxStamp,
): HxAppearance {
    var result = remote
    if (result.accentColor == null) {
        HxSettingsContract.normalizeColor(legacy.accentColor)?.let { color ->
            result = result.copy(accentColor = HxStamped(color, issueStamp()))
        }
    }
    if (result.sentBubbleColor == null) {
        HxSettingsContract.normalizeColor(legacy.sentBubbleColor)?.let { color ->
            result = result.copy(sentBubbleColor = HxStamped(color, issueStamp()))
        }
    }
    if (result.receivedBubbleColor == null) {
        HxSettingsContract.normalizeColor(legacy.receivedBubbleColor)?.let { color ->
            result = result.copy(receivedBubbleColor = HxStamped(color, issueStamp()))
        }
    }
    if (result.bubbleRadius == null) {
        HxSettingsContract.clampRadius(legacy.bubbleRadiusDp)?.let { radius ->
            result = result.copy(bubbleRadius = HxStamped(radius, issueStamp()))
        }
    }
    return result
}

fun migrateLegacyPins(
    remote: HxPins,
    legacyOrderedRoomIds: List<String>,
    issueStamp: () -> HxStamp,
): HxPins {
    val entries = remote.entries.toMutableMap()
    legacyOrderedRoomIds.forEach { roomId ->
        val trimmed = roomId.trim()
        if (trimmed.isNotEmpty() && trimmed !in entries) {
            entries[trimmed] = HxPinEntry(present = true, stamp = issueStamp())
        }
    }
    return HxPins(entries = entries)
}

fun migrateLegacyAgentOverrides(
    remote: HxAgentOverrides,
    legacyOverrides: Map<String, Boolean>,
    issueStamp: () -> HxStamp,
): HxAgentOverrides {
    val entries = remote.entries.toMutableMap()
    legacyOverrides.toSortedMap().forEach { (roomId, enabled) ->
        if (roomId.isNotBlank() && roomId !in entries) {
            entries[roomId] = HxAgentOverride(value = enabled, stamp = issueStamp())
        }
    }
    return HxAgentOverrides(entries = entries)
}

fun hxColorFromLegacyArgb(argb: Long): String = String.format(
    Locale.ROOT,
    "#%06X",
    argb.toInt() and 0xFFFFFF,
)
