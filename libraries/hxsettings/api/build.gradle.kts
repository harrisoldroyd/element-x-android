import extension.testCommonDependencies

/*
 * Copyright (c) 2026 Harris Oldroyd
 *
 * SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-Element-Commercial.
 */

plugins {
    id("io.element.android-library")
}

android {
    namespace = "io.element.android.libraries.hxsettings.api"
}

dependencies {
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)
    implementation(projects.libraries.matrix.api)
    testCommonDependencies(libs)
}
