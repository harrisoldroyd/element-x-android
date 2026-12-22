import extension.setupDependencyInjection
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
    namespace = "io.element.android.libraries.hxsettings.impl"
}

setupDependencyInjection()

dependencies {
    api(projects.libraries.hxsettings.api)
    implementation(libs.coroutines.core)
    implementation(libs.serialization.json)
    implementation(projects.libraries.androidutils)
    implementation(projects.libraries.di)
    implementation(projects.libraries.core)
    implementation(projects.libraries.matrix.api)
    implementation(projects.libraries.sessionStorage.api)
    implementation(projects.features.networkmonitor.api)
    implementation(projects.services.appnavstate.api)
    implementation(libs.timber)
    testCommonDependencies(libs)
    testImplementation(projects.libraries.matrix.test)
    testImplementation(projects.libraries.sessionStorage.test)
    testImplementation(projects.features.networkmonitor.test)
    testImplementation(projects.services.appnavstate.test)
}
