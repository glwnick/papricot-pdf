// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

plugins {
    alias(libs.plugins.papricot.android.library)
}

dependencies {
    api(projects.core.engineApi)
    implementation(projects.thirdParty.mupdfAndroid)
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(projects.core.testing)

    androidTestImplementation(projects.core.fonts)
    androidTestImplementation(projects.core.testing)
}
