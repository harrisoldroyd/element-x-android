/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.designsystem.hx

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.element.android.libraries.hxsettings.api.HxSettingsRepository

@Composable
fun HxCustomisationSection(
    modifier: Modifier = Modifier,
    repository: HxSettingsRepository = LocalHxSettingsRepository.current,
) {
    HxCustomisationSectionContent(modifier = modifier, repository = repository)
}
