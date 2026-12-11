// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/**
 * Going to page 900 of the 1,000-page text document with "Go to page" (docs/adr/0014-page-navigation.md): it must
 * show the page within the open-to-page target for 1,000-page files, `PLAN.md` section 7, under 1 s.
 *
 * Each iteration opens the document (not measured), then asks for page 900 through the bar's menu and the dialog,
 * as a reader would. The measure is the app's trace section from the request to the view with page 900 drawn
 * ("Papricot.goToPage"): the page's layout, its render in the engine and its first frame, without the dialog.
 */
@RunWith(AndroidJUnit4::class)
class GoToPageBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @OptIn(ExperimentalMetricApi::class)
    @Test
    fun goToPage900() = rule.measureRepeated(
        packageName = TARGET_PACKAGE,
        metrics = listOf(TraceSectionMetric(SECTION, TraceSectionMetric.Mode.First, label = "goToPage", targetPackageOnly = true)),
        compilationMode = USER_COMPILATION,
        startupMode = StartupMode.WARM,
        iterations = ITERATIONS,
        setupBlock = {
            pressHome()
            openDocument(BenchmarkDocument.Text)
        },
    ) {
        device.goToPage(TARGET)
    }

    private companion object {
        const val SECTION = "Papricot.goToPage"
        const val TARGET = 900
    }
}

/** Goes to [page] through the bar's menu and the dialog, as a reader would, and waits until it is shown. */
internal fun UiDevice.goToPage(page: Int) {
    waitFor(By.desc("More options")).click()
    waitFor(By.text("Go to page…")).click()
    waitFor(By.clazz("android.widget.EditText")).text = page.toString()
    waitFor(By.text("Go").enabled(true)).click()
    check(wait(Until.hasObject(By.pkg(TARGET_PACKAGE).desc(Pattern.compile("Page $page of \\d+"))), TIMEOUT_MS)) {
        "Page $page was not shown within $TIMEOUT_MS ms"
    }
}
