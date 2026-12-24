// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Opening a PDF from another app until page 1 is drawn: `PLAN.md` section 7, open to first page under 300 ms for
 * typical files and under 1 s for 1,000-page files. Time to full display is the measure.
 *
 * - Cold: the app was not running, so the time includes starting the app and the engine process (tapping a PDF in
 *   a file manager).
 * - Warm: the app and its engine process are running and a new screen opens the document (opening the next file).
 */
@RunWith(Parameterized::class)
class OpenDocumentBenchmark(private val document: BenchmarkDocument, private val startupMode: StartupMode) {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun openToFirstPage() = rule.measureStartup(startupMode, OPEN_STEPS) { openDocument(document) }

    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> = listOf(
            arrayOf(BenchmarkDocument.Text, StartupMode.COLD),
            arrayOf(BenchmarkDocument.Text, StartupMode.WARM),
            arrayOf(BenchmarkDocument.Scan, StartupMode.WARM),
            arrayOf(BenchmarkDocument.Vector, StartupMode.WARM),
            arrayOf(BenchmarkDocument.LargeForm, StartupMode.WARM),
        )
    }
}
