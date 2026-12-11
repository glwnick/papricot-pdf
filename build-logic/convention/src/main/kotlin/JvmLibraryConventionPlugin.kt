// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

import eu.gn33.papricot.buildlogic.configureKotlinCompilation
import eu.gn33.papricot.buildlogic.javaTarget
import eu.gn33.papricot.buildlogic.libs
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.kotlin.dsl.configure

/** A pure Kotlin module with no Android dependencies, for domain types and interfaces. */
class JvmLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project): Unit = with(target) {
        pluginManager.apply("org.jetbrains.kotlin.jvm")

        extensions.configure<JavaPluginExtension> {
            sourceCompatibility = javaTarget
            targetCompatibility = javaTarget
        }

        configureKotlinCompilation()

        dependencies.add("testImplementation", libs.findLibrary("junit4").get())
        dependencies.add("testImplementation", libs.findLibrary("truth").get())
    }
}
