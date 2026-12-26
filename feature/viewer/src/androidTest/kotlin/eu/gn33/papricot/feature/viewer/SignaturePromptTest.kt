// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.Certification
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** What the reader is asked before an edit or a save breaks a document's signatures (docs/adr/0036-saving.md). */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SignaturePromptTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private val files = MemoryFiles(File(context.cacheDir, "signature-prompt-test"))
    private val scope = MainScope()
    private val opened = mutableListOf<DocumentSession>()
    private var changes: DocumentChanges? = null

    @After
    fun close() {
        composeRule.runOnIdle { changes?.close() }
        scope.cancel()
        opened.forEach(DocumentSession::close)
        files.directory.deleteRecursively()
        engine.assertNoLeaks()
    }

    @Test
    fun aSaveThatBreaksSignaturesAsksAndIsMadeOnceAccepted() {
        val file = shown(open(FakeDocument(listOf(FakePage()), signatureCount = 1)).repairedLater())
        composeRule.runOnIdle { file.save() }
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_signatures_save_title)), TIMEOUT_MS)
        composeRule.onNodeWithText(string(R.string.viewer_signatures_text)).assertExists()
        assertThat(files.documents.getValue(REPORT)).isEqualTo(ORIGINAL)

        composeRule.onNodeWithText(string(R.string.viewer_signatures_save)).performClick()
        composeRule.waitUntilDoesNotExist(hasText(string(R.string.viewer_signatures_save_title)), TIMEOUT_MS)
        composeRule.waitUntil(TIMEOUT_MS) { !files.documents.getValue(REPORT).contentEquals(ORIGINAL) }
        composeRule.runOnIdle { assertThat(file.changes.hasUnsavedChanges).isFalse() }
    }

    @Test
    fun cancellingTheQuestionSavesNothing() {
        val file = shown(open(FakeDocument(listOf(FakePage()), signatureCount = 1)).repairedLater())
        composeRule.runOnIdle { file.save() }
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_signatures_save_title)), TIMEOUT_MS)

        composeRule.onNodeWithText(string(R.string.viewer_cancel)).performClick()
        composeRule.waitUntilDoesNotExist(hasText(string(R.string.viewer_signatures_save_title)), TIMEOUT_MS)
        composeRule.runOnIdle {
            assertThat(files.documents.getValue(REPORT)).isEqualTo(ORIGINAL)
            assertThat(file.changes.hasUnsavedChanges).isTrue()
        }
    }

    @Test
    fun editingADocumentSavedInFullAsksFirst() {
        val file = shown(open(FakeDocument(listOf(FakePage()), repaired = true, signatureCount = 1)), edit = false)
        var started = false
        composeRule.runOnIdle { file.changes.consent.startEditing { started = true } }
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_signatures_edit_title)), TIMEOUT_MS)
        assertThat(started).isFalse()

        composeRule.onNodeWithText(string(R.string.viewer_signatures_edit)).performClick()
        composeRule.waitUntilDoesNotExist(hasText(string(R.string.viewer_signatures_edit_title)), TIMEOUT_MS)
        composeRule.runOnIdle { assertThat(started).isTrue() }
    }

    @Test
    fun changingThePagesOfASignedDocumentAsksFirst() {
        val file = shown(open(FakeDocument(listOf(FakePage(), FakePage()), signatureCount = 1)))
        var started = 0
        composeRule.runOnIdle { file.changes.consent.startChangingPages { started++ } }
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_signatures_pages_title)), TIMEOUT_MS)
        val turn = DocumentEdit.RotatePages(listOf(PageIndex(0)), quarterTurns = 1)
        assertThrows(IllegalStateException::class.java) { runBlocking { file.changes.edit(turn) } }

        composeRule.onNodeWithText(string(R.string.viewer_signatures_pages)).performClick()
        composeRule.waitUntilDoesNotExist(hasText(string(R.string.viewer_signatures_pages_title)), TIMEOUT_MS)
        composeRule.runOnIdle {
            file.changes.consent.startChangingPages { started++ }
            assertThat(started).isEqualTo(2)
        }
        runBlocking { assertThat(file.changes.edit(turn).pages?.turned).containsExactly(PageIndex(0)) }
    }

    @Test
    fun thePagesOfACertifiedDocumentAreNotChanged() {
        val session = open(FakeDocument(listOf(FakePage()), signatureCount = 1))
        val certified = object : DocumentSession by session {
            override val info = session.info.copy(certification = Certification.Forms)
        }
        val file = shown(certified, edit = false)
        composeRule.runOnIdle { file.changes.consent.startChangingPages { error("Not allowed") } }
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_signatures_pages_forbidden_title)), TIMEOUT_MS)
        composeRule.onNodeWithText(string(R.string.viewer_signatures_pages)).assertDoesNotExist()
        composeRule.onNodeWithText(string(eu.gn33.papricot.core.ui.R.string.ui_ok)).performClick()
        composeRule.waitUntilDoesNotExist(hasText(string(R.string.viewer_signatures_pages_forbidden_title)), TIMEOUT_MS)
    }

    private fun open(document: FakeDocument): DocumentSession = runBlocking {
        (engine.open(document.asSource("signed.pdf")) as OpenResult.Opened).session.also { opened += it }
    }

    /** As if the engine repaired the document while reading it, after it opened, so it now saves in full. */
    private fun DocumentSession.repairedLater(): DocumentSession = object : DocumentSession by this {
        override suspend fun editState() = this@repairedLater.editState().copy(savesInFull = true)
    }

    /** Shows the prompts for [session]'s changes, after one edit if [edit]. */
    private fun shown(session: DocumentSession, edit: Boolean = true): ShownFile {
        files.documents[REPORT] = ORIGINAL
        val documentChanges = DocumentChanges(session, {}, files, REPORT, Dispatchers.IO).also { changes = it }
        runBlocking {
            documentChanges.learnFile()
            if (edit) documentChanges.edit(DocumentEdit.AddAnnotation(PageIndex(0), SQUARE))
        }
        val properties = DocumentProperties("signed.pdf", ORIGINAL.size.toLong(), session.info)
        val file = ShownFile(properties, documentChanges, scope, toolsOf(files), engineStopped = {}, becameCopy = { _, _ -> })
        composeRule.setContent {
            PapricotTheme {
                SavePrompts(file.properties.name, file.changes, file.actions, saveCopy = {}, remember { SnackbarHostState() })
            }
        }
        return file
    }

    private fun string(id: Int) = context.getString(id)

    private companion object {
        const val REPORT = "content://documents/signed.pdf"
        val ORIGINAL = byteArrayOf(1, 2, 3)
        val SQUARE = AnnotationContent(kind = AnnotationKind.Square, bounds = Rect(10f, 10f, 30f, 30f))
        const val TIMEOUT_MS = 5_000L
    }
}
