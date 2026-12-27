// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.Tool
import eu.gn33.papricot.feature.viewer.ToolBench.Companion.COPY
import eu.gn33.papricot.feature.viewer.ToolBench.Companion.FILE
import eu.gn33.papricot.feature.viewer.ToolBench.Companion.TIMEOUT_MS
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What goes wrong while a tool writes the document anew, and documents that are not as most are (docs/adr/0077-tools-together.md):
 * the reader's file is never damaged, unsaved edits are not lost, and the same can be tried again.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ToolFaultsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val bench = ToolBench(composeRule, "tool-faults-test")
    private val files = bench.files
    private val changes get() = bench.shown.changes

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
        bench.engine.compressedSize = { SMALL }
    }

    @After
    fun release() = bench.release()

    /** What the file holds before. */
    private val original by lazy { bench.fileOf(DOCUMENT, SIZE) }

    private fun open() = bench.open(original)

    private fun openCompressing() = bench.openTool(Tool.Compress, hasTestTag(COMPRESSION_DIALOG_TAG))

    /** Leaves a square on the first page, unsaved. */
    private fun edit() {
        val square = AnnotationContent(AnnotationKind.Square, Rect(20f, 20f, 60f, 60f))
        val edit = composeRule.runOnIdle { bench.shown.file.startEdit(DocumentEdit.AddAnnotation(PageIndex(0), square)) }
        composeRule.waitUntil(TIMEOUT_MS) { edit.isCompleted }
        assertThat(changes.hasUnsavedChanges).isTrue()
    }

    private fun awaitSmaller() = composeRule.waitUntil(TIMEOUT_MS) {
        val sizes = files.documents.values.map { it.size.toLong() }
        SMALL in sizes && bench.viewModel.state.value is ViewerUiState.Showing
    }

    /** How many annotations the first page of the file at [uri] has, opened with [password]. */
    private fun annotationsIn(uri: String, password: String? = null): Int = runBlocking {
        val opened = bench.engine.open(ByteArraySource("report.pdf", files.documents.getValue(uri)), password?.let(::DocumentPassword))
        (opened as OpenResult.Opened).session.use { it.annotations(PageIndex(0)).size }
    }

    @Test
    fun theEngineThatStopsWhileItWritesLeavesTheFileAsItWas() {
        val writing = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        open()
        openCompressing()
        composeRule.waitUntil(TIMEOUT_MS) { bench.shown.file.compression.estimates.size == 3 }
        bench.engine.compressedSize = {
            writing.complete(Unit)
            stopped.await()
            SMALL
        }
        bench.click(R.string.viewer_save)
        composeRule.waitUntil(TIMEOUT_MS) { writing.isCompleted }
        bench.engine.simulateEngineDeath()
        stopped.complete(Unit)
        bench.awaitText(R.string.viewer_error_engine)
        assertThat(files.documents).containsExactly(FILE, original)
    }

    @Test
    fun leavingTheDocumentWhileItIsWrittenLeavesTheFileAsItWas() {
        val writing = CompletableDeferred<Unit>()
        open()
        openCompressing()
        composeRule.waitUntil(TIMEOUT_MS) { bench.shown.file.compression.estimates.size == 3 }
        bench.engine.compressedSize = {
            writing.complete(Unit)
            CompletableDeferred<Unit>().await()
            SMALL
        }
        bench.click(R.string.viewer_save)
        composeRule.waitUntil(TIMEOUT_MS) { writing.isCompleted }
        composeRule.runOnIdle { bench.viewModel.closeDocument() }
        assertThat(files.documents).containsExactly(FILE, original)
    }

    @Test
    fun unsavedEditsGoIntoTheSmallerFile() {
        open()
        edit()
        openCompressing()
        bench.click(R.string.viewer_save)
        awaitSmaller()
        bench.awaitWritable()
        assertThat(annotationsIn(FILE)).isEqualTo(1)
        assertThat(changes.hasUnsavedChanges).isFalse()
    }

    @Test
    fun unsavedEditsStayWhenTheFileTakesNoWrites() {
        open()
        edit()
        files.failWrites = true
        openCompressing()
        bench.click(R.string.viewer_save)
        bench.awaitText(R.string.viewer_protect_not_written)
        assertThat(changes.hasUnsavedChanges).isTrue()
        assertThat(files.documents.getValue(FILE)).isEqualTo(original)

        // The same dialog does it once the file can be written.
        files.failWrites = false
        bench.click(R.string.viewer_save)
        awaitSmaller()
        bench.awaitWritable()
        assertThat(annotationsIn(FILE)).isEqualTo(1)
    }

    @Test
    fun withoutRoomNothingIsWrittenAndItWorksOnceThereIsSome() {
        open()
        edit()
        files.failNewFiles = true
        openCompressing()
        bench.awaitText(R.string.viewer_compress_not_made)
        bench.click(R.string.viewer_cancel)
        assertThat(files.documents.getValue(FILE)).isEqualTo(original)
        assertThat(changes.hasUnsavedChanges).isTrue()

        files.failNewFiles = false
        openCompressing()
        bench.click(R.string.viewer_save)
        awaitSmaller()
        bench.awaitWritable()
        assertThat(annotationsIn(FILE)).isEqualTo(1)
    }

    @Test
    fun aFileThatCannotBeWrittenBecomesASmallerCopy() {
        files.readOnly = true
        open()
        openCompressing()
        composeRule.onNode(hasText(bench.string(R.string.viewer_save))).assertDoesNotExist()
        bench.click(R.string.viewer_save_copy)
        awaitSmaller()
        assertThat(files.documents.getValue(FILE)).isEqualTo(original)
        assertThat(files.documents.getValue(COPY)).hasLength(SMALL.toInt())
    }

    /** Written anew it loses its signature, which the reader must want: until then neither tool even opens. */
    @Test
    fun aSignedDocumentAsksFirst() {
        bench.open(original) { DOCUMENT.copy(signatureCount = 1, signedCount = 1).asSource("report.pdf") }
        val asks = hasText(bench.string(R.string.viewer_signatures_text))
        bench.openTool(Tool.Compress, asks)
        bench.click(R.string.viewer_cancel)
        composeRule.onNode(hasTestTag(COMPRESSION_DIALOG_TAG)).assertDoesNotExist()

        bench.openTool(Tool.Protect, asks)
        bench.click(R.string.viewer_signatures_save)
        bench.awaitText(R.string.viewer_protect_title)
        assertThat(files.documents).containsExactly(FILE, original)
        bench.click(R.string.viewer_cancel)
    }

    /** Made smaller first, then protected: each tool works on what the one before wrote. */
    @Test
    fun aDocumentIsMadeSmallerThenProtected() {
        open()
        edit()
        openCompressing()
        bench.click(R.string.viewer_save)
        awaitSmaller()
        bench.awaitWritable()

        bench.openTool(Tool.Protect, hasText(bench.string(R.string.viewer_protect_title)))
        for (tag in listOf(PROTECT_PASSWORD_TAG, PROTECT_REPEAT_TAG)) {
            composeRule.onNodeWithTag(tag).performScrollTo().performTextReplacement(PASSWORD)
        }
        bench.click(R.string.viewer_save)
        bench.awaitText(R.string.viewer_protect_done)
        bench.awaitWritable()
        assertThat(annotationsIn(FILE, PASSWORD)).isEqualTo(1)
    }

    private companion object {
        const val SIZE = 20_000L
        const val SMALL = 5_000L
        const val PASSWORD = "one, two"
        val DOCUMENT = FakeDocument(List(2) { FakePage(size = PageSize(612f, 792f)) })
    }
}
