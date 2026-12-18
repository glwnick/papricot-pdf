// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.graphics.createBitmap
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.collect.Range
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.StressDocuments
import eu.gn33.papricot.feature.viewer.ViewerUiState
import eu.gn33.papricot.feature.viewer.ViewerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random
import eu.gn33.papricot.feature.home.R as HomeR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * Saving the large files of `PLAN.md` section 7 (docs/adr/0048-editing-performance.md): a 1,000-page text document and
 * a 1 GB scan, each opened from Downloads through the system picker, given a square and saved from the menu, as a reader
 * would. Saved incrementally (the original's bytes, then the change) and in full (a file with a line before its header,
 * which cannot be appended to, ADR 0036). Throughout, the engine that opened the document is the one that saves it, the
 * app's Java heap holds nothing that grows with the document, and the file has the change; nothing is left behind in
 * private storage.
 */
@RunWith(AndroidJUnit4::class)
class LargeDocumentSaveStressTest {
    @get:Rule(order = 0)
    val freshInstall = FreshInstallRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    /** Where the document is written first: the shell reads it there to copy it on Android 9. */
    private val written = File(checkNotNull(context.externalCacheDir), "stress-save.pdf")
    private var file: DownloadsTestFile? = null

    @After
    fun deleteTheDocuments() {
        written.delete()
        file?.delete()
    }

    @Test
    fun aThousandPagesAreSavedIncrementally() = save(Saving.Incremental) { text(it, NO_PREFIX) }

    @Test
    fun aThousandPagesAreSavedInFull() = save(Saving.InFull) { text(it, StressDocuments.GATEWAY_LINE) }

    @Test
    fun aOneGigabyteScanIsSavedIncrementally() = save(Saving.Incremental) { scan(it, NO_PREFIX) }

    @Test
    fun aOneGigabyteScanIsSavedInFull() = save(Saving.InFull) { scan(it, StressDocuments.GATEWAY_LINE) }

    private enum class Saving { Incremental, InFull }

    /** Writes the document with [write], which says how many pages it has, puts it in Downloads, then edits and saves it. */
    private fun save(saving: Saving, write: (File) -> Int) {
        val pages = write(written)
        val downloaded = DownloadsTestFile(instrumentation, written).also { file = it }
        // The copy in Downloads is all the test needs: the space goes to the saved file.
        check(written.delete()) { "Could not delete $written" }
        val originalSize = downloaded.size()
        val originalHead = downloaded.head(HEAD_BYTES)

        openFromPicker(downloaded, pages)
        val engine = enginePid()
        assertWithMessage("engine process").that(engine).isNotEmpty()
        val heapBefore = usedHeap()
        runBlocking(Dispatchers.Main) { shownFile().edit(DocumentEdit.AddAnnotation(PageIndex(0), SQUARE)) }

        menu(ViewerR.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasText(context.getString(ViewerR.string.viewer_saved)), timeoutMillis = SAVE_TIMEOUT_MS)

        assertWithMessage("engine process, unchanged").that(enginePid()).isEqualTo(engine)
        val heapGrowth = usedHeap() - heapBefore
        report("$saving: heap growth kB", heapGrowth / KB)
        report("$saving: app PSS kB", pss(android.os.Process.myPid().toString()))
        report("$saving: engine PSS kB", pss(engine))
        assertWithMessage("Java heap growth while saving, bytes").that(heapGrowth).isAtMost(MAX_HEAP_GROWTH)

        val savedSize = downloaded.size()
        report("$saving: original bytes", originalSize)
        report("$saving: saved bytes", savedSize)
        val head = downloaded.head(HEAD_BYTES)
        when (saving) {
            // The original's bytes, then the change, which is small.
            Saving.Incremental -> {
                assertThat(head).isEqualTo(originalHead)
                assertThat(savedSize).isIn(Range.open(originalSize, originalSize + MAX_CHANGE_BYTES))
            }
            // Written anew from the header, without the line before it.
            Saving.InFull -> {
                assertThat(head.copyOf(PDF_HEADER.size)).isEqualTo(PDF_HEADER)
                assertThat(savedSize).isIn(Range.open(originalSize / 2, originalSize + MAX_CHANGE_BYTES))
            }
        }
        // MuPDF writes the new annotation last, before the cross-reference.
        assertWithMessage("the square in the end of the file").that(downloaded.tail(TAIL_BYTES).decodeToString()).contains("/Square")
        // Nothing is left in private storage once the file has the change.
        assertThat(File(context.noBackupFilesDir, "saving").list().orEmpty()).isEmpty()
    }

    private fun openFromPicker(downloaded: DownloadsTestFile, pages: Int) {
        composeRule.onNodeWithText(context.getString(HomeR.string.home_open_pdf)).performClick()
        SystemPicker(device).pick(downloaded.name)
        val pageLabel = context.getString(ViewerR.string.viewer_page_of, 1, pages)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(pageLabel), timeoutMillis = OPEN_TIMEOUT_MS)
        // Whether the file can be written is known shortly after it shows.
        composeRule.waitUntil(OPEN_TIMEOUT_MS) { composeRule.runOnUiThread<Boolean> { shownFile().canSave } }
    }

    private fun shownFile() =
        (ViewModelProvider(composeRule.activity)[ViewerViewModel::class.java].state.value as ViewerUiState.Showing).document.file

    private fun menu(item: Int) {
        composeRule.onNodeWithContentDescription(context.getString(ViewerR.string.viewer_more_options)).performClick()
        composeRule.onNodeWithText(context.getString(item)).performClick()
    }

    private fun text(target: File, prefix: ByteArray): Int {
        StressDocuments.text(target, TEXT_PAGES, prefix)
        return TEXT_PAGES
    }

    /** A 1 GB scan of grainy paper, as `LargeDocumentsStressTest` writes it, with [prefix] before its header. */
    private fun scan(target: File, prefix: ByteArray): Int {
        val random = Random(SEED)
        val jpegs = List(DISTINCT_IMAGES) { scannedPage(random) }
        return StressDocuments.scan(target, GIGABYTE, StressDocuments.Scans(jpegs, SCAN_WIDTH, SCAN_HEIGHT), prefix)
    }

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

    private fun usedHeap(): Long {
        val runtime = Runtime.getRuntime()
        repeat(2) {
            runtime.gc()
            System.runFinalization()
        }
        return runtime.totalMemory() - runtime.freeMemory()
    }

    /** The engine's process, named after its service as an isolated process is; empty if there is none. */
    private fun enginePid(): String = device.executeShellCommand("ps -A -o PID,NAME").lines()
        .map { it.trim().split(Regex("\\s+"), limit = 2) }
        .filter { it.size == 2 && it[1].startsWith("${context.packageName}:engine") }
        .joinToString(" ") { it[0] }

    private fun pss(pid: String): Long {
        val meminfo = device.executeShellCommand("dumpsys meminfo $pid")
        val total = Regex("""TOTAL(?: PSS:)?\s+(\d+)""").find(meminfo)
        return checkNotNull(total) { "No total in: $meminfo" }.groupValues[1].toLong()
    }

    private fun report(name: String, value: Long) {
        Log.i(TAG, "$name: $value")
        instrumentation.sendStatus(0, Bundle().apply { putString("stress", "$name: $value") })
    }

    private companion object {
        const val TAG = "PapricotStress"
        const val TEXT_PAGES = 1_000
        const val GIGABYTE = 1L shl 30
        const val SEED = 48
        const val DISTINCT_IMAGES = 4
        const val SCAN_WIDTH = 1654
        const val SCAN_HEIGHT = 2339
        const val PAPER = 250
        const val GRAIN = 40
        const val JPEG_QUALITY = 90
        const val HEAD_BYTES = 4096
        const val TAIL_BYTES = 1 shl 20
        const val KB = 1024L

        /** What one square adds to a file, its appearance and the new cross-reference included: far less than this. */
        const val MAX_CHANGE_BYTES = 1L shl 20

        /** What may stay on the heap after saving: far less than anything that grows with the document would take. */
        const val MAX_HEAP_GROWTH = 16L * 1024 * 1024
        const val OPEN_TIMEOUT_MS = 60_000L

        /** Writing a gigabyte twice (into private storage, then into the file) on a slow emulator. */
        const val SAVE_TIMEOUT_MS = 300_000L
        val PDF_HEADER = "%PDF-".toByteArray(Charsets.ISO_8859_1)
        val NO_PREFIX = ByteArray(0)

        val SQUARE = AnnotationContent(
            kind = AnnotationKind.Square,
            bounds = Rect(100f, 100f, 300f, 200f),
            color = 0xFF0000,
            borderWidth = 2f,
        )
    }
}
