// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A document saved into private storage on its way to the reader's file (docs/adr/0036-saving.md) does not outlive the
 * process that saved it: one left there when Android stopped the app, as it does in the background, is gone once the app
 * starts again, so no copy of a document stays on the device, incognito or not.
 */
@RunWith(AndroidJUnit4::class)
class LeftoverSavesEndToEndTest {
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
    fun aSaveLeftByAStoppedProcessIsGoneOnceTheAppStartsAgain() {
        // As a stopped process leaves one: the document written, its way to the reader's file cut short.
        val _ = app.shell("run-as $PACKAGE mkdir -p no_backup/saving")
        val _ = app.shell("run-as $PACKAGE touch no_backup/saving/$LEFT")
        check(LEFT in saves()) { "The leftover save could not be made" }

        app.start()
        app.find(By.text(app.string("home_open_pdf")))
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        while (LEFT in saves()) {
            check(SystemClock.uptimeMillis() < deadline) { "The leftover save is still there: ${saves()}" }
            SystemClock.sleep(POLL_MS)
        }
    }

    private fun saves(): List<String> = app.shell("run-as $PACKAGE ls no_backup/saving").lines().filter { it.isNotBlank() }

    private companion object {
        const val PACKAGE = "eu.gn33.papricot"
        const val LEFT = "left-by-a-stopped-process.pdf"
        const val TIMEOUT_MS = 10_000L
        const val POLL_MS = 200L
    }
}
