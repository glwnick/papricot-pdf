// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

plugins {
    alias(libs.plugins.papricot.android.e2e)
}

dependencies {
    implementation(projects.core.fonts)
    implementation(projects.core.testing)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.uiautomator)
}
