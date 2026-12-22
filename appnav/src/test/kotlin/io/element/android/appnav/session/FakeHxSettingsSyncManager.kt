/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

package io.element.android.appnav.session

import io.element.android.libraries.hxsettings.api.HxSettingsSyncManager
import io.element.android.libraries.matrix.api.MatrixClient
import io.element.android.libraries.matrix.api.core.SessionId

class FakeHxSettingsSyncManager : HxSettingsSyncManager {
    val attached = mutableListOf<MatrixClient>()
    val detached = mutableListOf<SessionId>()

    override fun attach(matrixClient: MatrixClient) {
        attached += matrixClient
    }

    override fun detach(sessionId: SessionId) {
        detached += sessionId
    }
}
