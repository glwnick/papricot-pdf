// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

import com.android.build.api.variant.LibraryAndroidComponentsExtension
import eu.gn33.papricot.buildlogic.GenerateBenchmarkDocumentsTask
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import org.gradle.kotlin.dsl.register

/** An Android library whose assets are the generated benchmark documents (`tools/benchmark/make_documents.py`). */
class BenchmarkDocumentsConventionPlugin : Plugin<Project> {
    override fun apply(target: Project): Unit = with(target) {
        pluginManager.apply("papricot.android.library")

        val generate = tasks.register<GenerateBenchmarkDocumentsTask>("generateBenchmarkDocuments") {
            script.set(rootProject.layout.projectDirectory.file("tools/benchmark/make_documents.py"))
        }
        extensions.configure<LibraryAndroidComponentsExtension> {
            onVariants { variant ->
                variant.sources.assets?.addGeneratedSourceDirectory(generate, GenerateBenchmarkDocumentsTask::outputDirectory)
            }
        }
    }
}
