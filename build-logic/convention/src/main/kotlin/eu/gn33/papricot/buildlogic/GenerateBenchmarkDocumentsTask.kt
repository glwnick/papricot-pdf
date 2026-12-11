// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import javax.inject.Inject

/**
 * Writes the benchmark documents with `tools/benchmark/make_documents.py` into `benchmark-documents/` of
 * [outputDirectory], which becomes an assets folder. The script's output is deterministic.
 */
@CacheableTask
abstract class GenerateBenchmarkDocumentsTask @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val script: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        val target = outputDirectory.get().dir(ASSET_FOLDER).asFile
        target.deleteRecursively()
        exec.exec { commandLine("python3", "-I", script.get().asFile.absolutePath, target.absolutePath) }
    }

    private companion object {
        const val ASSET_FOLDER = "benchmark-documents"
    }
}
