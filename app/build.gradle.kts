// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

plugins {
    alias(libs.plugins.papricot.android.application)
    alias(libs.plugins.papricot.android.compose)
    alias(libs.plugins.papricot.android.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    defaultConfig {
        // Semantic version; the version code goes up by one with every bundle uploaded to Google Play
        // (docs/adr/0032-play-release.md), which refuses a code it has seen.
        versionCode = 6
        versionName = "0.3.5"
    }
}

dependencies {
    implementation(projects.core.ui)
    implementation(projects.core.engineIpc)
    implementation(projects.core.signing)
    implementation(projects.core.storage)
    implementation(projects.core.settings)
    implementation(projects.feature.home)
    implementation(projects.feature.viewer)
    implementation(projects.feature.organize)
    implementation(projects.feature.settings)
    implementation(projects.feature.sign)
    implementation(projects.feature.tools)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    testImplementation(libs.junit4)
    testImplementation(libs.truth)

    androidTestImplementation(projects.core.testing)
    androidTestImplementation(projects.core.ui)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4.accessibility)
    androidTestImplementation(libs.androidx.test.uiautomator)
    // InkMatchTest draws strokes with ink and with the engine to compare them.
    androidTestImplementation(libs.androidx.ink.brush)
    androidTestImplementation(libs.androidx.ink.rendering)
    androidTestImplementation(libs.androidx.ink.strokes)
}
