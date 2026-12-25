// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

import com.android.build.api.dsl.LibraryExtension
import eu.gn33.papricot.buildlogic.addInstrumentationTestBasics
import eu.gn33.papricot.buildlogic.configureKotlinCompilation
import eu.gn33.papricot.buildlogic.derivedNamespace
import eu.gn33.papricot.buildlogic.intVersion
import eu.gn33.papricot.buildlogic.javaTarget
import eu.gn33.papricot.buildlogic.libs
import eu.gn33.papricot.buildlogic.stringVersion
import eu.gn33.papricot.buildlogic.unpackagedResources
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project): Unit = with(target) {
        pluginManager.apply("com.android.library")

        extensions.configure<LibraryExtension> {
            namespace = derivedNamespace()
            compileSdk = libs.intVersion("compileSdk")
            compileSdkMinor = libs.intVersion("compileSdkMinor")
            ndkVersion = libs.stringVersion("ndk")

            defaultConfig {
                minSdk = libs.intVersion("minSdk")
                testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
            }

            compileOptions {
                sourceCompatibility = javaTarget
                targetCompatibility = javaTarget
            }

            packaging.resources.excludes += unpackagedResources

            testOptions.targetSdk = libs.intVersion("targetSdk")

            lint {
                targetSdk = libs.intVersion("targetSdk")
                warningsAsErrors = true
                abortOnError = true
                lintConfig = rootProject.file("config/lint/lint.xml")
            }
        }

        configureKotlinCompilation()
        addInstrumentationTestBasics()
    }
}
