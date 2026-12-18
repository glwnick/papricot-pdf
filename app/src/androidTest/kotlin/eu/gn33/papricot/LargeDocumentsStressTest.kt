// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.engine.StressDocuments
import eu.gn33.papricot.feature.viewer.ViewerUiState
import eu.gn33.papricot.feature.viewer.ViewerViewModel
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * The large files of `PLAN.md` section 7 in the real app and the real engine: a 5,000-page document and a 1 GB scan open,
 * scroll and jump from end to end without running out of memory. At every step the document is still shown (not failed,
 * not reopened after the engine died), the engine process is the one that opened it, and the page images stay within
 * their budget; at the end, the app's Java heap holds nothing that grows with the document.
 *
 * Under pressure, the app keeps only the pages on screen, and nothing once it is in the background (ADR 0009).
 * The documents are written on the device for each test (`StressDocuments`) and deleted afterwards.
 */
@RunWith(AndroidJUnit4::class)
class LargeDocumentsStressTest {
    @get:Rule
    val freshInstall = FreshInstallRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val file = File(context.cacheDir, "stress.pdf")

    @After
    fun deleteTheDocument() {
        file.delete()
    }

    @Test
    fun fiveThousandPagesOpenScrollAndJumpWithinMemory() {
        StressDocuments.text(file, TEXT_PAGES)
        read(TEXT_PAGES) { scroll(TEXT_PAGES) }
    }

    @Test
    fun aOneGigabyteScanOpensScrollsAndJumpsWithinMemory() {
        val random = Random(SEED)
        val jpegs = List(DISTINCT_IMAGES) { scannedPage(random) }
        val pages = StressDocuments.scan(file, GIGABYTE, StressDocuments.Scans(jpegs, SCAN_WIDTH, SCAN_HEIGHT))
        read(pages) { scroll(pages) }
    }

    @Test
    fun underPressureOnlyThePagesOnScreenAreKeptAndInTheBackgroundNothing() {
        StressDocuments.text(file, TEXT_PAGES)
        read(TEXT_PAGES) {
            repeat(FLINGS) { fling() }
            val kept = images()
            assertWithMessage("images kept ahead of the pages on screen").that(kept.count).isGreaterThan(kept.onScreen)

            // Sent by Android as memory runs out; it arrives a moment after the command returns.
            val reply = device.executeShellCommand("am send-trim-memory ${appPid()} RUNNING_CRITICAL").trim()
            assertWithMessage("am send-trim-memory").that(reply).isEmpty()
            awaitImages("only the images on screen kept under pressure") { it.count == it.onScreen }
            assertThat(images().bytes).isLessThan(kept.bytes)
            // The memory given back is not taken back while the reader stays where they are.
            Thread.sleep(SETTLE_MS)
            assertWithMessage("images kept a moment later").that(images().let { it.count == it.onScreen }).isTrue()

            device.pressHome()
            awaitStopped()
            trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            awaitImages("nothing kept in the background") { it.bytes == 0L }
            // Nor is anything rendered while the app is away.
            Thread.sleep(SETTLE_MS)
            assertWithMessage("bytes of images a moment later").that(images().bytes).isEqualTo(0)

            // Back in front, as Recents brings it, the page on screen is drawn again.
            val tasks = context.getSystemService(ActivityManager::class.java).appTasks
            checkNotNull(tasks.firstOrNull { it.taskInfo?.topActivity?.className == MainActivity::class.java.name }).moveToFront()
            awaitViewDrawn()
            assertThat(images().count).isAtLeast(1)
        }
    }

    /** One step of reading checked: shown, same engine, images within their budget. */
    private class Reading(val scenario: ActivityScenario<MainActivity>, val enginePid: String)

    private fun read(pages: Int, block: Reading.() -> Unit) {
        val request = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(file), "application/pdf")
        ActivityScenario.launch<MainActivity>(request.setClass(context, MainActivity::class.java)).use { scenario ->
            waitFor(By.desc(context.getString(ViewerR.string.viewer_page_of, 1, pages)), OPEN_TIMEOUT_MS)
            val engine = enginePid()
            assertWithMessage("engine process").that(engine).isNotEmpty()
            val reading = Reading(scenario, engine)
            reading.awaitViewDrawn()
            val heapBefore = usedHeap()
            reading.block()
            reading.check()
            report("heap growth kB", (usedHeap() - heapBefore) / KB)
            report("app PSS kB", pss(appPid()))
            report("engine PSS kB", pss(engine))
            assertWithMessage("Java heap growth while reading, bytes").that(usedHeap() - heapBefore).isAtMost(MAX_HEAP_GROWTH)
        }
        // With no document left for a few seconds, the engine keeps nothing for reuse: its live native memory is little
        // more than MuPDF's own.
        val engine = enginePid()
        val deadline = System.currentTimeMillis() + IDLE_TIMEOUT_MS
        while (nativeAllocated(engine) > MAX_IDLE_ENGINE_KB && System.currentTimeMillis() < deadline) Thread.sleep(POLL_MS)
        report("engine native kB allocated, no document open", nativeAllocated(engine))
        assertWithMessage("engine native kB allocated, no document open").that(nativeAllocated(engine)).isAtMost(MAX_IDLE_ENGINE_KB)
    }

    private fun Reading.scroll(pages: Int) {
        repeat(FLINGS) { fling() }
        for (page in listOf(pages / 2, pages, pages - 1, 1, pages * 3 / 4)) {
            goToPage(page)
            awaitViewDrawn()
            check()
            fling()
        }
    }

    private fun Reading.fling() {
        val height = device.displayHeight
        val x = device.displayWidth / 2
        device.swipe(x, height * 3 / 4, x, height / 4, FLING_STEPS)
        awaitSettled()
        awaitViewDrawn()
        check()
    }

    /** Waits until the fling has come to rest, so a tap afterwards is a tap, not what stops it. */
    private fun Reading.awaitSettled() {
        var last: Any? = null
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            var place: Any? = null
            scenario.onActivity { place = showing().document.place }
            if (place == last) return
            last = place
            Thread.sleep(SETTLE_MS)
        }
        error("Still moving after $TIMEOUT_MS ms")
    }

    private fun Reading.awaitStopped() {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (scenario.state != Lifecycle.State.CREATED) {
            assertWithMessage("stopped within $TIMEOUT_MS ms").that(System.currentTimeMillis()).isLessThan(deadline)
            Thread.sleep(POLL_MS)
        }
    }

    /** Goes to [page] through the bar's menu and the dialog, as a reader would. */
    private fun goToPage(page: Int) {
        if (!device.hasObject(By.desc(context.getString(ViewerR.string.viewer_more_options)))) {
            // The bars hide while reading; a tap in the middle shows them.
            device.click(device.displayWidth / 2, device.displayHeight / 2)
        }
        waitFor(By.desc(context.getString(ViewerR.string.viewer_more_options))).click()
        waitFor(By.text(context.getString(ViewerR.string.viewer_go_to_page_menu))).click()
        waitFor(By.clazz("android.widget.EditText")).text = page.toString()
        waitFor(By.text(context.getString(ViewerR.string.viewer_go)).enabled(true)).click()
        waitFor(By.descStartsWith(context.getString(ViewerR.string.viewer_page_of, page, 0).substringBefore(" 0")), OPEN_TIMEOUT_MS)
    }

    private fun Reading.viewer(): ViewerViewModel {
        var viewer: ViewerViewModel? = null
        scenario.onActivity { viewer = ViewModelProvider(it)[ViewerViewModel::class.java] }
        return checkNotNull(viewer)
    }

    private fun Reading.showing(): ViewerUiState.Showing {
        val state = viewer().state.value
        assertWithMessage("viewer state").that(state).isInstanceOf(ViewerUiState.Showing::class.java)
        return state as ViewerUiState.Showing
    }

    /** Waits until every image the view needs is drawn. */
    private fun Reading.awaitViewDrawn() {
        val deadline = System.currentTimeMillis() + OPEN_TIMEOUT_MS
        while (true) {
            var complete = false
            scenario.onActivity { complete = showing().document.renderer.isViewComplete }
            if (complete) return
            assertWithMessage("view drawn within $OPEN_TIMEOUT_MS ms").that(System.currentTimeMillis()).isLessThan(deadline)
            Thread.sleep(POLL_MS)
        }
    }

    private fun Reading.check() {
        assertWithMessage("engine process, unchanged").that(enginePid()).isEqualTo(enginePid)
        val images = images()
        assertWithMessage("bytes of page images").that(images.bytes).isAtMost(images.budget)
    }

    private class Images(val count: Int, val onScreen: Int, val bytes: Long, val budget: Long)

    private fun Reading.images(): Images {
        var images: Images? = null
        scenario.onActivity {
            val renderer = showing().document.renderer
            images = Images(renderer.cache.size, renderer.requiredCount, renderer.cache.bytes, renderer.cache.budgetBytes)
        }
        return checkNotNull(images)
    }

    private fun Reading.awaitImages(what: String, condition: (Images) -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (!condition(images())) {
            assertWithMessage("$what within $TIMEOUT_MS ms").that(System.currentTimeMillis()).isLessThan(deadline)
            Thread.sleep(POLL_MS)
        }
    }

    /**
     * Hands the app the memory trim [level] as Android does, to the application and to its activity. Android sends
     * levels from [ComponentCallbacks2.TRIM_MEMORY_BACKGROUND] up only to a process in the background, which one running
     * tests never is (`am send-trim-memory` refuses), so the test hands them over itself.
     */
    private fun Reading.trimMemory(level: Int) {
        scenario.onActivity { activity ->
            activity.application.onTrimMemory(level)
            activity.onTrimMemory(level)
        }
    }

    private fun usedHeap(): Long {
        val runtime = Runtime.getRuntime()
        repeat(2) {
            runtime.gc()
            System.runFinalization()
        }
        return runtime.totalMemory() - runtime.freeMemory()
    }

    private fun appPid() = android.os.Process.myPid().toString()

    /** The engine's process, named after its service as an isolated process is; empty if there is none. */
    private fun enginePid(): String = device.executeShellCommand("ps -A -o PID,NAME").lines()
        .map { it.trim().split(Regex("\\s+"), limit = 2) }
        .filter { it.size == 2 && it[1].startsWith("${context.packageName}:engine") }
        .joinToString(" ") { it[0] }

    /** The proportional set size of the process [pid] in kB: its own memory and its share of what it shares. */
    private fun pss(pid: String): Long {
        val meminfo = device.executeShellCommand("dumpsys meminfo $pid")
        val total = Regex("""TOTAL(?: PSS:)?\s+(\d+)""").find(meminfo)
        return checkNotNull(total) { "No total in: $meminfo" }.groupValues[1].toLong()
    }

    /** The native memory the process [pid] has allocated and not freed, in kB, whatever its allocator still holds. */
    private fun nativeAllocated(pid: String): Long {
        val meminfo = device.executeShellCommand("dumpsys meminfo $pid")
        // The columns differ between versions; the last two are always Heap Alloc and Heap Free.
        val line = checkNotNull(meminfo.lines().firstOrNull { it.trim().startsWith("Native Heap ") }) { "No native heap in: $meminfo" }
        val numbers = line.trim().removePrefix("Native Heap").trim().split(Regex("\\s+"))
        return numbers[numbers.size - 2].toLong()
    }

    private fun report(name: String, value: Long) {
        Log.i(TAG, "$name: $value")
        instrumentation.sendStatus(0, Bundle().apply { putString("stress", "$name: $value") })
    }

    private fun waitFor(selector: androidx.test.uiautomator.BySelector, timeout: Long = TIMEOUT_MS): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector), timeout)) { "Not found within $timeout ms: $selector" }

    /** A page as a scanner makes it: paper grain everywhere, which JPEG keeps poorly, so the file is large. */
    private fun scannedPage(random: Random): ByteArray {
        val pixels = IntArray(SCAN_WIDTH * SCAN_HEIGHT) {
            val grain = PAPER - random.nextInt(GRAIN)
            Color.rgb(grain, grain, grain - random.nextInt(GRAIN))
        }
        val bitmap = createBitmap(SCAN_WIDTH, SCAN_HEIGHT)
        try {
            bitmap.setPixels(pixels, 0, SCAN_WIDTH, 0, 0, SCAN_WIDTH, SCAN_HEIGHT)
            return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val TAG = "PapricotStress"
        const val TEXT_PAGES = 5_000
        const val GIGABYTE = 1L shl 30
        const val SEED = 26
        const val DISTINCT_IMAGES = 4

        /** A4 at 200 dpi. */
        const val SCAN_WIDTH = 1654
        const val SCAN_HEIGHT = 2339
        const val PAPER = 250
        const val GRAIN = 40
        const val JPEG_QUALITY = 90
        const val FLINGS = 10
        const val FLING_STEPS = 4
        const val TIMEOUT_MS = 10_000L
        const val OPEN_TIMEOUT_MS = 30_000L
        const val POLL_MS = 50L
        const val SETTLE_MS = 300L

        /** The engine gives its caches back 5 s after its last document closes (`MuPdfSession.IDLE_MS`). */
        const val IDLE_TIMEOUT_MS = 30_000L

        /**
         * Live native memory of an engine with no document: MuPDF's own tables and fonts, measured at 7 to 11 MB. The
         * render bitmaps it keeps while reading take 16 MB alone, so this passes only once they are freed.
         */
        const val MAX_IDLE_ENGINE_KB = 16L * 1024
        const val KB = 1024L

        /** What may stay on the heap after reading a whole document: far less than anything kept per page would take. */
        const val MAX_HEAP_GROWTH = 16L * 1024 * 1024
    }
}
