/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.designsystem.hx

import io.element.android.libraries.hxsettings.api.orderLegacyPinsAfterMigration

/**
 * Fork-local chat pinning (Element XX) helpers.
 *
 * Runtime pins live in [io.element.android.libraries.hxsettings.api.HxSettingsRepository]; the legacy
 * SharedPreferences are only read by the one-time migration. These helpers remain for migration/order tests.
 */
object HxPins {
    private const val ORDER_SEPARATOR = "\n"

    internal fun orderAfterMigration(
        displayedRoomIds: List<String>,
        legacyPinned: Set<String>,
        explicitPins: List<String>,
    ): List<String> = orderLegacyPinsAfterMigration(displayedRoomIds, legacyPinned, explicitPins)

    internal fun serializeOrder(order: List<String>): String = order.joinToString(ORDER_SEPARATOR)

    internal fun parseOrder(raw: String): List<String> = raw
        .split(ORDER_SEPARATOR)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
}
