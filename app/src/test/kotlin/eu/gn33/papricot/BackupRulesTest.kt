// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Nothing the app keeps goes to cloud backup (PLAN.md section 4.1, docs/adr/0031-privacy-controls.md): the rules the
 * manifest names exclude every place an app can keep files, on Android 9 to 11 for every kind of backup, and on
 * Android 12 and newer for cloud backup; a transfer to a new device carries the settings file only.
 */
class BackupRulesTest {
    @Test
    fun theManifestNamesTheRules() {
        val application = parse(MANIFEST).getElementsByTagName("application").item(0) as Element

        assertThat(application.getAttribute("android:fullBackupContent")).isEqualTo("@xml/backup_rules")
        assertThat(application.getAttribute("android:dataExtractionRules")).isEqualTo("@xml/data_extraction_rules")
    }

    @Test
    fun androidNineToElevenBackUpNothing() {
        val rules = parse(File(XML, "backup_rules.xml"))

        assertThat(rules.tagName).isEqualTo("full-backup-content")
        assertExcludesEverything(rules)
    }

    @Test
    fun cloudBackupGetsNothing() {
        val cloud = section(parse(File(XML, "data_extraction_rules.xml")), "cloud-backup")

        assertExcludesEverything(cloud)
    }

    @Test
    fun aNewDeviceGetsTheSettingsOnly() {
        val transfer = section(parse(File(XML, "data_extraction_rules.xml")), "device-transfer")

        val included = transfer.children("include").map { it.getAttribute("domain") to it.getAttribute("path") }
        // The file the settings are stored in (SettingsRepository.file); nothing else is carried over.
        assertThat(included).containsExactly("file" to "datastore/settings.pb")
        assertThat(transfer.children("exclude")).isEmpty()
    }

    /** That [rules] include nothing, and exclude all of every domain. */
    private fun assertExcludesEverything(rules: Element) {
        assertWithMessage("Included").that(rules.children("include")).isEmpty()
        val excluded = rules.children("exclude").filter { it.getAttribute("path") == "." }.map { it.getAttribute("domain") }
        assertThat(excluded).containsExactlyElementsIn(DOMAINS)
    }

    private fun section(rules: Element, name: String): Element {
        assertThat(rules.tagName).isEqualTo("data-extraction-rules")
        return rules.children(name).single()
    }

    private fun Element.children(name: String): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>().filter { it.tagName == name }

    private fun parse(file: File): Element = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement

    private companion object {
        /** Unit tests run in the module's folder. */
        val MANIFEST = File("src/main/AndroidManifest.xml")
        val XML = File("src/main/res/xml")

        /** Every domain the rules know (developer.android.com/identity/data/autobackup). */
        val DOMAINS = listOf(
            "root",
            "file",
            "database",
            "sharedpref",
            "external",
            "device_root",
            "device_file",
            "device_database",
            "device_sharedpref",
        )
    }
}
