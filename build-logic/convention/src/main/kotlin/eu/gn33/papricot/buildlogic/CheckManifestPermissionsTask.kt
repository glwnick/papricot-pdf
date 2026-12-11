// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.buildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.w3c.dom.Element
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Fails the build if the merged manifest requests or defines any permission that is not in the allowlist.
 *
 * This enforces the core privacy promise (no INTERNET, no storage, no trackers' permissions) even when a
 * dependency silently adds a permission through manifest merging.
 * Allowlist format: one permission per line, `#` starts a comment, `${applicationId}` is substituted.
 */
@CacheableTask
abstract class CheckManifestPermissionsTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val mergedManifest: RegularFileProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val allowlist: RegularFileProperty

    @get:Input
    abstract val applicationId: Property<String>

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val appId = applicationId.get()
        val allowed = allowlist.get().asFile.readLines()
            .map { it.substringBefore('#').trim() }
            .filter { it.isNotEmpty() }
            .map { it.replace("\${applicationId}", appId) }
            .toSet()

        val found = readPermissions()
        val unexpected = found - allowed
        report.get().asFile.writeText(found.sorted().joinToString(separator = "\n", postfix = "\n"))

        if (unexpected.isNotEmpty()) {
            throw GradleException(
                buildString {
                    appendLine("The merged manifest contains permissions that are not allowed:")
                    unexpected.sorted().forEach { appendLine("  - $it") }
                    appendLine("Find the dependency that adds them (see the manifest merger report) and remove it,")
                    appendLine("or strip the permission with tools:node=\"remove\".")
                    append("Only extend ${allowlist.get().asFile.name} with the maintainer's approval (PLAN.md section 4.2).")
                },
            )
        }
    }

    private fun readPermissions(): Set<String> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val document = factory.newDocumentBuilder().parse(mergedManifest.get().asFile)
        val tags = listOf("uses-permission", "uses-permission-sdk-23", "permission")
        return tags.flatMap { tag ->
            val nodes = document.getElementsByTagName(tag)
            (0 until nodes.length).map { index ->
                (nodes.item(index) as Element).getAttributeNS(ANDROID_NAMESPACE, "name")
            }
        }.toSet()
    }

    private companion object {
        const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
    }
}
