// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.annotation.SuppressLint
import android.content.pm.PackageManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * A crash leaves a report on the device (docs/adr/0030-settings-about-licenses.md, PLAN.md section 4.1): written when
 * the app crashes, kept where backups do not reach, read in Settings, and sent nowhere unless the user shares it
 * through Android's share sheet.
 */
@RunWith(AndroidJUnit4::class)
class CrashReportsEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)

    @Before
    fun startFresh() = app.clear()

    @After
    fun cleanUp() {
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aCrashLeavesAReportThatStaysOnTheDeviceUntilShared() {
        app.start()
        app.find(By.desc(app.string("home_more_options")))
        assertThat(reports()).isEmpty()

        app.crash()

        val written = reports()
        assertWithMessage("A report should be written, outside what backups take").that(written).hasSize(1)
        // The app cannot send it anywhere itself: it has no access to the network.
        assertThat(instrumentation.context.packageManager.checkPermission("android.permission.INTERNET", PACKAGE))
            .isEqualTo(PackageManager.PERMISSION_DENIED)

        app.start()
        app.find(By.desc(app.string("home_more_options"))).click()
        app.find(By.text(app.string("home_settings"))).click()
        app.scrolledTo(By.text(oneReport()))
        app.find(By.text(app.string("settings_crash_reports"))).click()
        app.find(By.textContains("shell-induced crash")).click()

        app.find(By.textContains("Thread: main"))
        app.find(By.text(app.string("crash_share"))).click()
        // Android's share sheet, in a package of its own, offers the report to the apps the user picks from.
        val sheet = app.device.wait(Until.findObject(By.pkg(Pattern.compile("android|com\\.android\\.intentresolver"))), TIMEOUT_MS)
        assertWithMessage("Share should open Android's share sheet").that(sheet).isNotNull()
        app.device.pressBack()

        app.find(By.text(app.string("crash_delete"))).click()
        app.find(By.text(app.string("crash_undo")))
        app.find(By.text(app.string("crash_empty_title")))
    }

    /** The crash report files in the app's private storage, where backups do not reach (debug builds only). */
    private fun reports(): List<String> = app.shell("run-as $PACKAGE ls no_backup/crashes").lines().filter { it.startsWith("crash-") }

    /** The settings' words for one crash report. */
    @SuppressLint("DiscouragedApi")
    private fun oneReport(): String {
        val resources = instrumentation.context.packageManager.getResourcesForApplication(PACKAGE)
        return resources.getQuantityString(resources.getIdentifier("settings_crash_reports_count", "plurals", PACKAGE), 1, 1)
    }

    private companion object {
        const val PACKAGE = "eu.gn33.papricot"
        const val TIMEOUT_MS = 20_000L
    }
}
