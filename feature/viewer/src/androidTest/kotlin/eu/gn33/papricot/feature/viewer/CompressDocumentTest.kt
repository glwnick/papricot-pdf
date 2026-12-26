// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.text.format.Formatter
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import androidx.compose.ui.test.waitUntilDoesNotExist
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.Tool
import eu.gn33.papricot.feature.viewer.ToolBench.Companion.COPY
import eu.gn33.papricot.feature.viewer.ToolBench.Companion.FILE
import eu.gn33.papricot.feature.viewer.ToolBench.Companion.TIMEOUT_MS
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

/** Making a document smaller from the viewer (docs/adr/0076-compressing.md). */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CompressDocumentTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val bench = ToolBench(composeRule, "compress-document-test")
    private val engine = bench.engine
    private val files = bench.files

    init {
        engine.compressedSize = ::sizeOf
    }

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @After
    fun release() = bench.release()

    private fun sizeOf(level: CompressionLevel): Long = when (level) {
        CompressionLevel.Lossless -> SIZE
        CompressionLevel.Balanced -> MIDDLE
        CompressionLevel.Smallest -> SMALL
    }

    private fun open() = bench.open(bench.fileOf(DOCUMENT, SIZE))

    private fun openDialog() = bench.openTool(Tool.Compress, hasTestTag(COMPRESSION_DIALOG_TAG))

    private fun hasSizes(id: Int, vararg sizes: Long) =
        hasText(bench.string(id, *sizes.map { Formatter.formatShortFileSize(bench.context, it) }.toTypedArray()))

    private fun awaitEstimates() = composeRule.waitUntilAtLeastOneExists(
        hasText(bench.string(R.string.viewer_compress_smallest_hint) + "\n", substring = true),
        TIMEOUT_MS,
    )

    @Test
    fun theEstimatesAreShownAndTheChosenLevelIsSaved() {
        open()
        openDialog()
        awaitEstimates()
        composeRule.onNodeWithTag(COMPRESSION_DIALOG_TAG).assertExists()
        val estimate = bench.string(R.string.viewer_compress_estimate, Formatter.formatShortFileSize(bench.context, SMALL), 75)
        composeRule.onNode(hasText(estimate, substring = true)).performScrollTo().assertExists()
        bench.click(R.string.viewer_compress_smallest)
        bench.click(R.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasSizes(R.string.viewer_compress_done, SIZE, SMALL), TIMEOUT_MS)
        bench.awaitWritable()
        assertThat(files.documents.getValue(FILE).size.toLong()).isEqualTo(SMALL)
        assertThat(bench.shown.properties.fileSize).isEqualTo(SMALL)
    }

    @Test
    fun aSmallerCopyIsShownAndTheDocumentStaysAsItWas() {
        open()
        openDialog()
        awaitEstimates()
        bench.click(R.string.viewer_save_copy)
        composeRule.waitUntilExactlyOneExists(hasSizes(R.string.viewer_compress_done, SIZE, MIDDLE), TIMEOUT_MS)
        bench.awaitWritable()
        assertThat(files.documents.getValue(FILE)).hasLength(SIZE.toInt())
        assertThat(files.documents.getValue(COPY)).hasLength(MIDDLE.toInt())
        assertThat(bench.viewModel.copies.whereIs(FILE.toUri())).isEqualTo(COPY.toUri())
    }

    @Test
    fun aDocumentThatGetsNoSmallerIsNotSavedAndAnotherLevelCanBeTried() {
        open()
        openDialog()
        awaitEstimates()
        bench.click(R.string.viewer_compress_lossless)
        bench.click(R.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasText(bench.string(R.string.viewer_compress_not_smaller)), TIMEOUT_MS)
        assertThat(files.documents.getValue(FILE)).hasLength(SIZE.toInt())
        bench.click(R.string.viewer_compress_balanced)
        composeRule.onNode(hasText(bench.string(R.string.viewer_compress_not_smaller))).assertDoesNotExist()
        bench.click(R.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasSizes(R.string.viewer_compress_done, SIZE, MIDDLE), TIMEOUT_MS)
        bench.awaitWritable()
    }

    @Test
    fun aLevelCanBeSavedBeforeItsSizeIsKnownAndStopped() {
        engine.compressedSize = { awaitCancellation() }
        open()
        openDialog()
        bench.click(R.string.viewer_save)
        composeRule.onNode(hasText(bench.string(R.string.viewer_cancel))).assertIsEnabled()
        bench.click(R.string.viewer_cancel)
        composeRule.waitUntilDoesNotExist(hasTestTag(COMPRESSION_DIALOG_TAG), TIMEOUT_MS)
        assertThat(files.documents.getValue(FILE)).hasLength(SIZE.toInt())

        engine.compressedSize = ::sizeOf
        openDialog()
        bench.click(R.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasSizes(R.string.viewer_compress_done, SIZE, MIDDLE), TIMEOUT_MS)
        bench.awaitWritable()
    }

    /** The engine ends what it is doing first, which may take longer than the reader does to come back. */
    @Test
    fun aSaveStoppedLateLeavesTheNextOneAlone() {
        val gate = CompletableDeferred<Unit>()
        val writing = CompletableDeferred<Unit>()
        open()
        openDialog()
        awaitEstimates()
        engine.compressedSize = {
            writing.complete(Unit)
            withContext(NonCancellable) { gate.await() }
            SMALL
        }
        bench.click(R.string.viewer_save)
        composeRule.waitUntil(TIMEOUT_MS) { writing.isCompleted }
        bench.click(R.string.viewer_cancel)
        composeRule.waitUntilDoesNotExist(hasTestTag(COMPRESSION_DIALOG_TAG), TIMEOUT_MS)
        engine.compressedSize = ::sizeOf
        openDialog()
        gate.complete(Unit)
        awaitEstimates()
        bench.click(R.string.viewer_compress_smallest)
        composeRule.waitUntil(TIMEOUT_MS) { !bench.shown.file.compression.rewrite.isWorking }
        bench.click(R.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasSizes(R.string.viewer_compress_done, SIZE, SMALL), TIMEOUT_MS)
        bench.awaitWritable()
    }

    @Test
    fun aDocumentTheEngineCannotWriteIsTold() {
        engine.compressedSize = { error("Not a document it writes") }
        open()
        openDialog()
        composeRule.waitUntilExactlyOneExists(hasText(bench.string(R.string.viewer_compress_not_made)), TIMEOUT_MS)
        bench.click(R.string.viewer_cancel)
    }

    @Test
    fun aFullDeviceIsToldAndNothingIsSaved() {
        engine.compressedSize = { throw IOException("No space") }
        open()
        openDialog()
        composeRule.waitUntilExactlyOneExists(hasText(bench.string(R.string.viewer_compress_not_made)), TIMEOUT_MS)
        composeRule.onNode(hasText(bench.string(R.string.viewer_save))).assertIsNotEnabled()
        bench.click(R.string.viewer_cancel)
        assertThat(files.documents.getValue(FILE)).hasLength(SIZE.toInt())
    }

    private companion object {
        const val SIZE = 40_000L
        const val MIDDLE = 25_000L
        const val SMALL = 10_000L
        val DOCUMENT = FakeDocument(List(2) { FakePage(size = PageSize(612f, 792f)) })
    }
}
