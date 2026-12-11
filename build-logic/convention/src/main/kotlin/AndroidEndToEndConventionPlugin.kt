// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

import com.android.build.api.dsl.TestExtension
import com.android.build.api.variant.TestAndroidComponentsExtension
import eu.gn33.papricot.buildlogic.configureKotlinCompilation
import eu.gn33.papricot.buildlogic.derivedNamespace
import eu.gn33.papricot.buildlogic.intVersion
import eu.gn33.papricot.buildlogic.javaTarget
import eu.gn33.papricot.buildlogic.libs
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

/**
 * An end-to-end test module: a test APK that drives the app's debug build from outside its process, as a user does,
 * so a test can stop the app and start it again (docs/adr/0017-recents.md). Instrumented tests inside the app cannot:
 * they run in the app's process and stop with it. Only the `debug` variant exists; `connectedDebugAndroidTest` runs it
 * with the other instrumented tests.
 */
class AndroidEndToEndConventionPlugin : Plugin<Project> {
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
            beforeVariants { variant -> variant.enable = variant.buildType == "debug" }
        }

        // The tests stop the app and clear its data, which would also stop the app's own instrumented tests: those
        // run in the app's process.
        tasks.matching { it.name == "connectedDebugAndroidTest" }.configureEach { mustRunAfter(":app:connectedDebugAndroidTest") }

        configureKotlinCompilation()
    }
}
