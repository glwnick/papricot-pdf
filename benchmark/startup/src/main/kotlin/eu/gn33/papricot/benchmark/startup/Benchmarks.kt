// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import android.content.Intent
import android.graphics.Point
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.ExperimentalMetricApi
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.Metric
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.TraceSectionMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import java.util.UUID
import java.util.regex.Pattern

/** The app under test: the `benchmark` build of `:app`, which is the release build signed with the debug key. */
internal const val TARGET_PACKAGE = "eu.gn33.papricot"

/**
 * Single iterations on an emulator are sometimes several times slower when the host is busy (the two test emulators
 * share its CPU); 20 iterations keep the median steady (docs/adr/0007-benchmarks.md).
 */
internal const val ITERATIONS = 20

/**
 * Measures with the compilation the app gets on a user's phone: Android compiles the code named in the app's
 * Baseline Profile at install time, the rest runs interpreted or JIT-compiled until the device compiles it later.
 */
internal val USER_COMPILATION = CompilationMode.Partial()

/**
 * Runs [block] [ITERATIONS] times in [startupMode], measuring the time to the first frame (time to initial display)
 * and to the moment the screen reports itself complete (time to full display: the start screen, or the pages drawn).
 * [setup] runs before each, not measured.
 */
internal fun MacrobenchmarkRule.measureStartup(
    startupMode: StartupMode,
    extraMetrics: List<Metric> = emptyList(),
    setup: MacrobenchmarkScope.() -> Unit = {},
    block: MacrobenchmarkScope.() -> Unit,
) = measureRepeated(
    packageName = TARGET_PACKAGE,
    metrics = listOf(StartupTimingMetric()) + extraMetrics,
    compilationMode = USER_COMPILATION,
    startupMode = startupMode,
    iterations = ITERATIONS,
    setupBlock = {
        pressHome()
        setup()
    },
    measureBlock = block,
)

/**
 * Opens [document] in the app as another app would: a view intent with a content URI the app has been granted
 * access to. Waits until [page] is on screen, so an iteration never ends before the work it measures.
 * Every call opens a [copy] the app has not seen, unless one is given, which opens where it was left.
 */
internal fun MacrobenchmarkScope.openDocument(document: BenchmarkDocument, copy: String = UUID.randomUUID().toString(), page: Int = 1) {
    val uri = BenchmarkDocumentsProvider.documentUri(document, copy)
    // Macrobenchmark starts activities from the shell, which cannot pass this app's URI grants along, so the
    // grant is made directly, as a file manager's view intent would.
    InstrumentationRegistry.getInstrumentation().context.grantUriPermission(TARGET_PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    startActivityAndWait(
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, BenchmarkDocumentsProvider.PDF_MIME_TYPE)
            .setPackage(TARGET_PACKAGE),
    )
    check(device.wait(Until.hasObject(By.pkg(TARGET_PACKAGE).desc(Pattern.compile("Page $page of \\d+"))), PAGE_TIMEOUT_MS)) {
        "Page $page of ${document.fileName} was not shown within $PAGE_TIMEOUT_MS ms"
    }
}

/**
 * The steps of opening a document, as the app names them in system traces (docs/adr/0010-startup.md): reported with
 * each open, so a slower open shows which step grew. Only the times to display are gated.
 */
@OptIn(ExperimentalMetricApi::class)
internal val OPEN_STEPS: List<Metric> = listOf(
    "Papricot.engineBind",
    "Papricot.readSource",
    "Papricot.loadMuPdf",
    "Papricot.openInEngine",
    "Papricot.engineOpen",
    "Papricot.pageSizes",
    "Papricot.firstView",
).map { section ->
    TraceSectionMetric(section, TraceSectionMetric.Mode.First, label = section.removePrefix("Papricot."), targetPackageOnly = true)
}

/** What [selector] matches, once it is on screen. */
/**
 * Draws a stroke with a finger in annotate mode, [fromTop] (a share of the screen's height) down: from a fifth of the
 * screen's width to four fifths, dipping a little in the middle.
 */
internal fun UiDevice.drawStroke(fromTop: Float) {
    val width = displayWidth
    val y = (displayHeight * fromTop).toInt()
    val ends = width / STROKE_MARGIN
    swipe(arrayOf(Point(ends, y), Point(width / 2, y + displayHeight / STROKE_DIP), Point(width - ends, y)), STROKE_STEPS)
}

private const val STROKE_MARGIN = 5
private const val STROKE_DIP = 20
private const val STROKE_STEPS = 30

internal fun UiDevice.waitFor(selector: BySelector): UiObject2 =
    checkNotNull(wait(Until.findObject(selector), TIMEOUT_MS)) { "Nothing on screen matches $selector" }

/** How long something the app shows at once may take on a busy emulator. */
internal const val TIMEOUT_MS = 10_000L
private const val PAGE_TIMEOUT_MS = 30_000L
