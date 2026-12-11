// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.kotlin.dsl.dependencies

/**
 * A feature module: an Android library with Compose, Hilt and the shared core UI.
 * Enforces the module rule from PLAN.md: feature modules depend only on :core:*, never on each other.
 */
class AndroidFeatureConventionPlugin : Plugin<Project> {
    override fun apply(target: Project): Unit = with(target) {
        pluginManager.apply("papricot.android.library")
        pluginManager.apply("papricot.android.compose")
        pluginManager.apply("papricot.android.hilt")

        dependencies {
            add("implementation", project(":core:model"))
            add("implementation", project(":core:ui"))
        }

        configurations.configureEach {
            dependencies.withType(ProjectDependency::class.java).configureEach {
                // Android test configurations reference the module itself; only other feature modules are forbidden.
                if (path.startsWith(":feature:") && path != target.path) {
                    throw GradleException(
                        "${target.path} must not depend on $path: feature modules may depend only on :core:* modules.",
                    )
                }
            }
        }
    }
}
