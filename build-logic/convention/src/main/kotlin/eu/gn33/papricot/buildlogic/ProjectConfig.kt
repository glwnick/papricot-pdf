// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.buildlogic

import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.withType
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile

/** Base package and application ID; module namespaces are derived from it. */
const val BASE_PACKAGE = "eu.gn33.papricot"

/** The app build without R8 that records the Baseline Profile (docs/adr/0010-startup.md). */
const val PROFILING_BUILD_TYPE = "profiling"

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

internal fun VersionCatalog.intVersion(alias: String): Int =
    findVersion(alias).orElseThrow { IllegalStateException("Missing version '$alias' in libs.versions.toml") }
        .requiredVersion
        .toInt()

internal fun VersionCatalog.stringVersion(alias: String): String =
    findVersion(alias).orElseThrow { IllegalStateException("Missing version '$alias' in libs.versions.toml") }
        .requiredVersion

/** Derives a namespace from the project path, for example `:core:engine-api` -> `eu.gn33.papricot.core.engine.api`. */
internal fun Project.derivedNamespace(): String =
    BASE_PACKAGE + path.replace(':', '.').replace('-', '.')

internal val Project.javaTarget: JavaVersion
    get() = JavaVersion.toVersion(libs.stringVersion("jvmTarget"))

/** Kotlin compiler settings shared by every module: same bytecode target and warnings treated as errors. */
internal fun Project.configureKotlinCompilation() {
    tasks.withType<KotlinJvmCompile>().configureEach {
        compilerOptions {
            jvmTarget.set(JvmTarget.fromTarget(libs.stringVersion("jvmTarget")))
            allWarningsAsErrors.set(true)
        }
    }
}

/**
 * Every Android module declares AndroidJUnitRunner as its instrumentation runner, so every module also
 * needs the runner and the JUnit4 extensions on its androidTest classpath.
 */
internal fun Project.addInstrumentationTestBasics() {
    dependencies.add("androidTestImplementation", libs.findLibrary("androidx-test-runner").get())
    dependencies.add("androidTestImplementation", libs.findLibrary("androidx-test-ext-junit").get())
}
