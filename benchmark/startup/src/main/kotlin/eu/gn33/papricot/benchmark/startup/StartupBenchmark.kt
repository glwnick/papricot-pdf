// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Starting the app from the launcher with no document: `PLAN.md` section 7, cold start under 500 ms, with no recent
 * documents (the welcome) and with the most the app keeps, 200 (docs/adr/0017-recents.md).
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    @Test
    fun coldStart() {
        seedRecents(0)
        rule.measureStartup(StartupMode.COLD) {
            startActivityAndWait()
            check(device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).text("Open PDF")), SHOWN_TIMEOUT_MS)) { "Home is not shown" }
        }
    }

    @Test
    fun coldStartWith200Recents() {
        seedRecents(MAX_RECENTS)
        rule.measureStartup(StartupMode.COLD) {
            startActivityAndWait()
            check(device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).text("Benchmark document $MAX_RECENTS.pdf")), SHOWN_TIMEOUT_MS)) {
                "The recent documents are not shown"
            }
        }
    }

    /** Replaces the app's recent documents with [count] made-up ones, through its benchmark build's seeding screen. */
    private fun seedRecents(count: Int) {
        device.executeShellCommand("am start -W -n $TARGET_PACKAGE/.SeedRecentsActivity --ei count $count")
        check(
            device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).text("Seeded $count")), SEED_TIMEOUT_MS)
        ) { "Seeding $count recents failed" }
        device.executeShellCommand("am force-stop $TARGET_PACKAGE")
    }

    private companion object {
        const val MAX_RECENTS = 200
        const val SEED_TIMEOUT_MS = 60_000L
        const val SHOWN_TIMEOUT_MS = 5_000L
    }
}
