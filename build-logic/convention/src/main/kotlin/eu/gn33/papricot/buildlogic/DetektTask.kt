// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Nested
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SkipWhenEmpty
import org.gradle.api.tasks.TaskAction
import org.gradle.jvm.toolchain.JavaLauncher
import org.gradle.process.ExecOperations
import javax.inject.Inject

/**
 * Runs the detekt command-line tool on all Kotlin sources of the repository, with the ktlint-based formatting
 * rules as a plugin. The command line is used instead of detekt's Gradle plugin so that the check does not depend
 * on how the Android Gradle plugin wires Kotlin source sets. Any finding fails the build; there is no baseline.
 */
@CacheableTask
abstract class DetektTask : DefaultTask() {
    @get:InputFiles
    @get:SkipWhenEmpty
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    /** Configuration files, later ones overriding earlier ones. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val config: ConfigurableFileCollection

    @get:Classpath
    abstract val detektClasspath: ConfigurableFileCollection

    @get:Classpath
    abstract val plugins: ConfigurableFileCollection

    @get:Nested
    abstract val launcher: Property<JavaLauncher>

    @get:Internal
    abstract val rootDirectory: DirectoryProperty

    /** Lets the formatting rules rewrite files; used by `detektFormat`, never by `check`. */
    @get:Input
    abstract val autoCorrect: Property<Boolean>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @get:Inject
    abstract val execOperations: ExecOperations

    @TaskAction
    fun run() {
        val root = rootDirectory.get().asFile
        val inputs = sources.files.sorted().joinToString(",") { it.relativeTo(root).path }
        execOperations.javaexec {
            executable = launcher.get().executablePath.asFile.absolutePath
            classpath = detektClasspath
            mainClass.set("io.gitlab.arturbosch.detekt.cli.Main")
            workingDir = root
            args(
                "--input", inputs,
                "--config", config.files.joinToString(",") { it.absolutePath },
                "--build-upon-default-config",
                "--plugins", plugins.files.joinToString(",") { it.absolutePath },
                "--report", "txt:${report.get().asFile.absolutePath}",
                "--base-path", root.absolutePath,
            )
            if (autoCorrect.get()) args("--auto-correct")
        }
    }
}
