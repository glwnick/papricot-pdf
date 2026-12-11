// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

import com.android.build.api.dsl.TestExtension
import com.android.build.api.variant.TestAndroidComponentsExtension
import eu.gn33.papricot.buildlogic.PROFILING_BUILD_TYPE
import eu.gn33.papricot.buildlogic.configureKotlinCompilation
import eu.gn33.papricot.buildlogic.derivedNamespace
import eu.gn33.papricot.buildlogic.intVersion
import eu.gn33.papricot.buildlogic.javaTarget
import eu.gn33.papricot.buildlogic.libs
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/**
 * A Macrobenchmark module: a test APK that drives the app's `benchmark` build (the release build, signed with the
 * debug key) from outside, the way Android and users start it. Only the `benchmark` variant and the `profiling`
 * variant, which records the Baseline Profile, exist.
 */
class AndroidMacrobenchmarkConventionPlugin : Plugin<Project> {
    override fun apply(target: Project): Unit = with(target) {
        pluginManager.apply("com.android.test")

        extensions.configure<TestExtension> {
            namespace = derivedNamespace()
            compileSdk = libs.intVersion("compileSdk")
            compileSdkMinor = libs.intVersion("compileSdkMinor")
            targetProjectPath = ":app"
            experimentalProperties["android.experimental.self-instrumenting"] = true

            defaultConfig {
                minSdk = libs.intVersion("minSdk")
                targetSdk = libs.intVersion("targetSdk")
                testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
                // The emulators are the regression baseline (docs/adr/0007-benchmarks.md); real devices give the real values.
                testInstrumentationRunnerArguments["androidx.benchmark.suppressErrors"] = "EMULATOR"
            }

            buildTypes {
                create("benchmark") {
                    isDebuggable = true
                    signingConfig = signingConfigs.getByName("debug")
                    matchingFallbacks += "release"
                }
                // Records the app's Baseline Profile against its build without R8 (docs/adr/0010-startup.md).
                create(PROFILING_BUILD_TYPE) {
                    isDebuggable = true
                    signingConfig = signingConfigs.getByName("debug")
                    matchingFallbacks += "release"
                }
            }

            compileOptions {
                sourceCompatibility = javaTarget
                targetCompatibility = javaTarget
            }

            lint {
                targetSdk = libs.intVersion("targetSdk")
                warningsAsErrors = true
                abortOnError = true
            }
        }

        extensions.configure<TestAndroidComponentsExtension> {
            beforeVariants { variant -> variant.enable = variant.buildType in setOf("benchmark", PROFILING_BUILD_TYPE) }
        }

        configureKotlinCompilation()
    }
}
