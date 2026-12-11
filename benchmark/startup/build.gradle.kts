// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

plugins {
    alias(libs.plugins.papricot.android.macrobenchmark)
}

android {
    defaultConfig.testInstrumentationRunner = "eu.gn33.papricot.benchmark.startup.StartupBenchmarkRunner"
}

dependencies {
    implementation(projects.benchmark.common)
    implementation(libs.androidx.benchmark.macro.junit4)
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.uiautomator)
}
