/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.libraries.hxsettings.impl.di

import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import io.element.android.libraries.di.SessionScope
import io.element.android.libraries.hxsettings.api.HxSettingsRepository
import io.element.android.libraries.hxsettings.api.HxSettingsRepositoryFactory
import io.element.android.libraries.matrix.api.core.SessionId

@BindingContainer
@ContributesTo(SessionScope::class)
object SessionHxSettingsBindingContainer {
    @Provides
    fun providesHxSettingsRepository(
        repositoryFactory: HxSettingsRepositoryFactory,
        sessionId: SessionId,
    ): HxSettingsRepository {
        return repositoryFactory.get(sessionId)
    }
}
