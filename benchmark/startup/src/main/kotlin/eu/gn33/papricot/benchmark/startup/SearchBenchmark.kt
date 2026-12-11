// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * Searching the 1,000-page text document (docs/adr/0022-search.md): the first results must be there within 500 ms,
 * `PLAN.md` section 7.
 *
 * Each iteration opens the document and its search (not measured), then enters a word that is on most pages. The measure is
 * the app's trace section from the change of the text to the first results ("Papricot.search"), with the moment it waits for
 * more letters.
 */
@RunWith(AndroidJUnit4::class)
class SearchBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @OptIn(ExperimentalMetricApi::class)
    @Test
    fun firstResults() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(TraceSectionMetric(SECTION, TraceSectionMetric.Mode.First, label = "search", targetPackageOnly = true)),
        compilationMode = USER_COMPILATION,
        startupMode = StartupMode.WARM,
        iterations = ITERATIONS,
        setupBlock = {
            pressHome()
            openDocument(BenchmarkDocument.Text)
            device.waitFor(By.desc("Search")).click()
            device.waitFor(By.clazz("android.widget.EditText"))
        },
    ) {
        device.waitFor(By.clazz("android.widget.EditText")).text = "image"
        check(device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).desc(Pattern.compile("Match .*"))), TIMEOUT_MS)) {
            "Nothing was found within $TIMEOUT_MS ms"
        }
    }

    private companion object {
        const val SECTION = "Papricot.search"
    }
}
