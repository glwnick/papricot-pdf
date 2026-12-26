// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

plugins {
    alias(libs.plugins.papricot.android.library)
}

dependencies {
    api(projects.core.engineApi)
    // What the storage doubles (`storage` package) stand in for.
    implementation(projects.core.storage)

    // The engine contract tests live in main so every engine implementation can run them.
    api(libs.junit4)
    api(libs.truth)
    api(libs.kotlinx.coroutines.test)
    implementation(libs.kotlinx.coroutines.core)
    // Device helpers (`device` package) for tests that drive the system picker.
    implementation(libs.androidx.test.uiautomator)
}
