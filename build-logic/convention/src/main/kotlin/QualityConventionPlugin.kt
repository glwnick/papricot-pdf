// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

import eu.gn33.papricot.buildlogic.DetektTask
import eu.gn33.papricot.buildlogic.libs
import eu.gn33.papricot.buildlogic.stringVersion
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JavaToolchainService
import org.gradle.kotlin.dsl.register
import javax.inject.Inject

/**
 * Repository-wide quality checks, applied to the root project only. `./gradlew detekt` runs detekt with the ktlint
 * formatting rules on every Kotlin file outside build outputs and vendored code; `check` (and so `build`) runs it.
 * `./gradlew detektFormat` applies the formatting fixes that can be made automatically.
 */
abstract class QualityConventionPlugin @Inject constructor(
    private val toolchains: JavaToolchainService
) : Plugin<Project> {
    override fun apply(target: Project): Unit = with(target) {
        require(this == rootProject) { "papricot.quality belongs on the root project only" }
        pluginManager.apply("base")

        val detektCli = configurations.create("detektCli") {
            isCanBeConsumed = false
            isTransitive = true
        }
        val detektPlugins = configurations.create("detektPlugins") {
            isCanBeConsumed = false
            // The formatting plugin's own dependencies are part of detekt-cli or shaded into the plugin.
            isTransitive = false
        }
        dependencies.add(detektCli.name, libs.findLibrary("detekt-cli").get())
        dependencies.add(detektPlugins.name, libs.findLibrary("detekt-formatting").get())

        fun DetektTask.configure(fix: Boolean) {
            group = "verification"
            sources.from(
                fileTree(rootDir) {
                    include("**/*.kt", "**/*.kts")
                    exclude("**/build/**", "**/.gradle/**", "third_party/mupdf/**", ".kotlin/**", "**/.kotlin/**")
                },
            )
            config.from(layout.projectDirectory.file("config/detekt/detekt.yml"))
            if (fix) config.from(layout.projectDirectory.file("config/detekt/detekt-format.yml"))
            detektClasspath.from(detektCli)
            plugins.from(detektPlugins)
            launcher.set(
                toolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(libs.stringVersion("jdk"))) }
            )
            rootDirectory.set(layout.projectDirectory)
            autoCorrect.set(fix)
            report.set(
                layout.buildDirectory.file(if (fix) "reports/detekt/detekt-format.txt" else "reports/detekt/detekt.txt")
            )
        }
        val detekt = tasks.register<DetektTask>("detekt") {
            description = "Runs detekt and the ktlint formatting rules on all Kotlin sources."
            configure(fix = false)
        }
        tasks.register<DetektTask>("detektFormat") {
            description = "Fixes what the ktlint formatting rules can fix automatically, then reports the rest."
            configure(fix = true)
            // It rewrites sources, so it must always run.
            outputs.upToDateWhen { false }
        }
        tasks.named("check") { dependsOn(detekt) }
    }
}
