// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.StressDocuments
import eu.gn33.papricot.feature.viewer.ShownDocument
import eu.gn33.papricot.feature.viewer.ViewerUiState
import eu.gn33.papricot.feature.viewer.ViewerViewModel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import eu.gn33.papricot.core.ui.R as UiR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * 5,000 pages, and a 1 GB scan, organized and split in the real app with the real engine (docs/adr/0082-tool-performance.md): their
 * thumbnails are flung through, every page is turned, all but one deleted, both undone, and the whole is split into four files.
 * The engine is the same throughout, and the app's Java heap holds nothing that grows with the document.
 */
@RunWith(AndroidJUnit4::class)
class OrganizeStressTest {
    @get:Rule
    val freshInstall = FreshInstallRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val probe = StressProbe(instrumentation)
    private val file = File(context.cacheDir, "stress.pdf")
    private val folder = "stress-${System.currentTimeMillis()}"
    private val idle = Configurator.getInstance().waitForIdleTimeout

    @Before
    fun makeTheFolder() {
        val _ = device.executeShellCommand("mkdir -p $DOWNLOADS/$folder")
    }

    @After
    fun deleteTheDocuments() {
        Configurator.getInstance().waitForIdleTimeout = idle
        file.delete()
        val _ = device.executeShellCommand("rm -rf $DOWNLOADS/$folder")
    }

    @Test
    fun fiveThousandPagesAreOrganizedAndSplit() {
        StressDocuments.text(file, TEXT_PAGES)
        organizeAndSplit(TEXT_PAGES)
    }

    @Test
    fun aOneGigabyteScanIsOrganizedAndSplit() {
        organizeAndSplit(StressDocuments.scan(file, GrainyScans.GIGABYTE, GrainyScans.make()))
    }

    private fun organizeAndSplit(pages: Int) {
        val request = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(file), "application/pdf")
        ActivityScenario.launch<MainActivity>(request.setClass(context, MainActivity::class.java)).use { scenario ->
            find(By.desc(pageOf(1, pages)))
            val engine = probe.enginePid()
            val heapBefore = probe.usedHeap()

            scenario.organize(pages)
            probe.report("$pages pages organized: engine PSS kB", probe.pss(engine))
            split(pages)
            probe.report("$pages pages split: engine PSS kB", probe.pss(engine))

            assertWithMessage("engine process, unchanged").that(probe.enginePid()).isEqualTo(engine)
            val heapGrowth = probe.usedHeap() - heapBefore
            probe.report("$pages pages: heap growth kB", heapGrowth / KB)
            assertWithMessage("Java heap growth, bytes").that(heapGrowth).isAtMost(MAX_HEAP_GROWTH)
            assertThat(File(context.noBackupFilesDir, "saving").list().orEmpty()).isEmpty()
        }
    }

    private fun ActivityScenario<MainActivity>.organize(pages: Int) {
        click(ViewerR.string.viewer_organize)
        find(By.desc(string(ViewerR.string.viewer_organize_done)))
        val middle = device.displayWidth / 2
        repeat(FLINGS) { device.swipe(middle, device.displayHeight * 3 / 4, middle, device.displayHeight / 4, FLING_STEPS) }
        repeat(FLINGS) { device.swipe(middle, device.displayHeight / 4, middle, device.displayHeight * 3 / 4, FLING_STEPS) }
        val first = find(By.desc(pageOf(1, pages)))
        val upright = shown { it.pageSizes.last() }

        click(ViewerR.string.viewer_pages_select_all)
        val turned = timed("$pages pages turned") {
            click(ViewerR.string.viewer_pages_rotate)
            await("every page turned") { document -> document.pageSizes.all { it == PageSize(upright.height, upright.width) } }
        }
        val turnedBack = timed("$pages pages turned back") {
            click(ViewerR.string.viewer_undo)
            await("every page turned back") { document -> document.pageSizes.all { it == upright } }
        }

        first.click()
        val deleted = timed("all but one of $pages pages deleted") {
            click(ViewerR.string.viewer_pages_delete)
            await("one page left") { it.pageCount == 1 }
        }
        val back = timed("$pages pages back") {
            click(ViewerR.string.viewer_undo)
            await("every page back") { it.pageCount == pages }
        }
        for (took in listOf(turned, turnedBack, deleted, back)) assertThat(took).isAtMost(MAX_EDIT_MS)
        click(ViewerR.string.viewer_organize_done)
    }

    private fun split(pages: Int) {
        click(ViewerR.string.viewer_more_options)
        find(By.text(string(UiR.string.ui_tools))).click()
        find(By.text(string(UiR.string.ui_tool_split))).click()
        find(By.clazz("android.widget.EditText")).text = "${(pages + PARTS - 1) / PARTS}"
        find(By.text(string(ViewerR.string.viewer_split_choose_folder)).enabled(true)).click()
        SystemPicker(device).chooseFolder(folder)
        // Progress never lets the screen be idle.
        Configurator.getInstance().waitForIdleTimeout = 0
        val _ = timed("$pages pages split") {
            find(By.text(context.resources.getQuantityString(ViewerR.plurals.viewer_export_done, PARTS, PARTS)), SPLIT_TIMEOUT_MS)
        }
        Configurator.getInstance().waitForIdleTimeout = idle
        // No shell runs the command, so nothing puts names in place of a star.
        val sizes = device.executeShellCommand("find $DOWNLOADS/$folder -type f -exec stat -c %s {} +").lines()
            .filter(String::isNotBlank).map(String::toLong)
        assertThat(sizes).hasSize(PARTS)
        // The pages, and nothing twice.
        val whole = file.length()
        assertWithMessage("bytes of the parts").that(sizes.sum()).isIn(Range.closed(whole / 2, whole + whole / 10))
    }

    private fun timed(what: String, block: () -> Unit): Long {
        val start = SystemClock.elapsedRealtime()
        block()
        return (SystemClock.elapsedRealtime() - start).also { probe.report("$what, ms", it) }
    }

    private fun <T : Any> ActivityScenario<MainActivity>.shown(read: (ShownDocument) -> T): T {
        lateinit var result: T
        onActivity { activity ->
            val state = ViewModelProvider(activity)[ViewerViewModel::class.java].state.value
            result = read((state as ViewerUiState.Showing).document)
        }
        return result
    }

    private fun ActivityScenario<MainActivity>.await(what: String, condition: (ShownDocument) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        while (!shown(condition)) {
            assertWithMessage("$what within $TIMEOUT_MS ms").that(SystemClock.elapsedRealtime()).isLessThan(deadline)
            Thread.sleep(POLL_MS)
        }
    }

    private fun string(id: Int) = context.getString(id)

    private fun pageOf(page: Int, pages: Int) = context.getString(ViewerR.string.viewer_page_of, page, pages)

    private fun click(label: Int) = find(By.desc(string(label)).enabled(true)).click()

    private fun find(selector: BySelector, timeout: Long = TIMEOUT_MS): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector), timeout)) { "Not shown: $selector" }

    private companion object {
        const val TEXT_PAGES = 5_000
        const val PARTS = 4
        const val FLINGS = 10
        const val FLING_STEPS = 4
        const val DOWNLOADS = "/storage/emulated/0/Download"
        const val KB = 1024L
        const val POLL_MS = 20L
        const val TIMEOUT_MS = 60_000L
        const val SPLIT_TIMEOUT_MS = 300_000L

        /** A change of every page at once, from the tap to the pages in their new places, on a slow emulator. */
        const val MAX_EDIT_MS = 5_000L
        const val MAX_HEAP_GROWTH = 32L * 1024 * 1024
    }
}
