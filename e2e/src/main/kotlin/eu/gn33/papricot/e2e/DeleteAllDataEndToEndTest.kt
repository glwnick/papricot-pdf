// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * "Delete all app data" in Settings (docs/adr/0031-privacy-controls.md, PLAN.md section 4.1): with a recent file, a
 * setting changed and a crash report kept, it asks first, then the app closes and holds nothing: no file in its private
 * storage, no access to the user's files, and it starts again as just installed.
 */
@RunWith(AndroidJUnit4::class)
class DeleteAllDataEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        app.clear()
        file = DownloadsTestFile(instrumentation)
    }

    @After
    fun cleanUp() {
        file.delete()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun deletingAllDataLeavesTheAppAsJustInstalled() {
        app.crash()
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)
        app.find(By.desc(app.string("viewer_page_of", 1, SmokeDocument.PAGE_COUNT)))
        app.device.pressBack()
        app.find(By.text(file.name))
        app.find(By.desc(app.string("home_more_options"))).click()
        app.find(By.text(app.string("home_incognito"))).click()
        app.find(By.desc(app.string("ui_incognito_on")))
        assertWithMessage("The app should hold data to delete").that(storedFiles()).isNotEmpty()
        assertThat(heldPermissions()).isNotEmpty()

        app.find(By.desc(app.string("home_more_options"))).click()
        app.find(By.text(app.string("home_settings"))).click()
        val deleteAll = By.text(app.string("settings_delete_all_data"))
        app.find(By.scrollable(true)).scrollUntil(Direction.DOWN, Until.findObject(deleteAll)).click()
        // Asked first; cancelled, nothing happens.
        app.find(By.text(app.string("settings_delete_all_title")))
        app.find(By.text(app.string("settings_cancel"))).click()
        app.find(deleteAll).click()
        app.find(By.text(app.string("settings_delete_all_title")))
        assertThat(storedFiles()).isNotEmpty()
        // A full cache of page images, as a reader of many documents has: Android takes a while to delete it.
        keepManyFiles()
        app.find(By.text(app.string("settings_delete_all"))).click()

        // Android ends the app first and then deletes its data and permissions, which takes a while for many files.
        app.waitUntilEnded()
        assertWithMessage("Files the app still keeps").that(afterDeleting { storedFiles() }).isEmpty()
        assertWithMessage("Files the app can still read").that(afterDeleting { heldPermissions() }).isEmpty()

        // Started again, it is as just installed: no recent files, no incognito, no crash reports.
        app.start()
        app.find(By.text(app.string("home_open_pdf")))
        assertThat(app.shows(By.text(file.name))).isFalse()
        assertThat(app.shows(By.desc(app.string("ui_incognito_on")))).isFalse()
        app.find(By.desc(app.string("home_more_options"))).click()
        app.find(By.text(app.string("home_settings"))).click()
        app.find(By.text(app.string("settings_crash_reports_none")))
    }

    /** What [left] finds once it finds nothing, or after [DELETING_TIMEOUT_MS] if it still finds something. */
    private fun afterDeleting(left: () -> List<String>): List<String> {
        val deadline = System.nanoTime() + DELETING_TIMEOUT_MS * NANOS_PER_MS
        var found = left()
        while (found.isNotEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(POLL_MS)
            found = left()
        }
        return found
    }

    /** Puts [MANY_FILES] small files in the app's cache, as its own (run-as), in a few shell commands. */
    private fun keepManyFiles() {
        val _ = app.shell("run-as $PACKAGE mkdir -p cache/many")
        for (first in 0 until MANY_FILES step FILES_PER_COMMAND) {
            val names = (first until minOf(first + FILES_PER_COMMAND, MANY_FILES)).joinToString(" ") { "cache/many/$it" }
            val _ = app.shell("run-as $PACKAGE touch $names")
        }
        assertThat(storedFiles().size).isGreaterThan(MANY_FILES)
    }

    /** Every file in the app's private storage but its compiled code, which Android keeps (debug builds only). */
    private fun storedFiles(): List<String> = app.shell("run-as $PACKAGE find . -type f")
        .lines()
        .filter { it.isNotBlank() && !it.startsWith("./code_cache/") }

    /** The user's files the app holds a lasting permission to read, from Android's list of every permission it granted. */
    private fun heldPermissions(): List<String> = app.shell("dumpsys activity permissions")
        .split("UriPermission{")
        .filter { it.contains("targetPkg=$PACKAGE") && !it.contains("persisted=0x0") }

    private companion object {
        const val PACKAGE = "eu.gn33.papricot"
        const val MANY_FILES = 20_000
        const val FILES_PER_COMMAND = 2_000
        const val DELETING_TIMEOUT_MS = 30_000L
        const val NANOS_PER_MS = 1_000_000L
        const val POLL_MS = 100L
    }
}
