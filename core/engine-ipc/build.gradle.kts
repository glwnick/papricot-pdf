// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

plugins {
    alias(libs.plugins.papricot.android.library)
}

android {
    buildFeatures.aidl = true
}

dependencies {
    api(projects.core.engineApi)
    implementation(projects.core.engineMupdf)
    implementation(libs.kotlinx.coroutines.core)

    androidTestImplementation(projects.core.signing)
    androidTestImplementation(projects.core.fonts)
    androidTestImplementation(projects.core.testing)
}
