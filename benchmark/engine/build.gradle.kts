// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

// Engine microbenchmarks (docs/adr/0007-benchmarks.md). They run as release (non-debuggable) instrumented tests,
// because debuggable code runs much slower and would measure the wrong thing.
plugins {
    alias(libs.plugins.papricot.android.library)
}

android {
    testBuildType = "release"
    // Compiles the test APK ahead of time after installing it, as the androidx.benchmark Gradle plugin would, so
    // results do not depend on when the JIT kicks in.
    experimentalProperties["android.experimental.force-aot-compilation"] = true
    defaultConfig {
        testInstrumentationRunner = "eu.gn33.papricot.benchmark.engine.EngineBenchmarkRunner"
        // The emulators are the regression baseline; real devices give the real values.
        testInstrumentationRunnerArguments["androidx.benchmark.suppressErrors"] = "EMULATOR"
        // Timing only: the optional method-tracing pass adds minutes and cannot write its file on Android 17.
        testInstrumentationRunnerArguments["androidx.benchmark.profiling.mode"] = "None"
    }
}

dependencies {
    androidTestImplementation(projects.core.engineIpc)
    androidTestImplementation(projects.core.engineMupdf)
    androidTestImplementation(projects.core.signing)
    androidTestImplementation(projects.core.testing)
    androidTestImplementation(projects.benchmark.common)
    androidTestImplementation(libs.androidx.benchmark.junit4)
    androidTestImplementation(libs.kotlinx.coroutines.core)
}
