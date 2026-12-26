// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.DocumentPermission
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.Tool
import eu.gn33.papricot.feature.viewer.ToolBench.Companion.COPY
import eu.gn33.papricot.feature.viewer.ToolBench.Companion.FILE
import eu.gn33.papricot.feature.viewer.ToolBench.Companion.TIMEOUT_MS
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.core.ui.R as UiR

/** Protecting a document from the viewer, changing that and removing it (docs/adr/0074-password-protection.md). */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ProtectDocumentTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val bench = ToolBench(composeRule, "protect-document-test")
    private val engine = bench.engine
    private val files = bench.files

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @After
    fun release() = bench.release()

    private fun open() = bench.open(byteArrayOf(1)) { DOCUMENT.asSource("report.pdf") }

    private fun openDialog() = bench.openTool(Tool.Protect, hasText(bench.string(R.string.viewer_protect_title)))

    private fun type(tag: String, text: String) {
        composeRule.onNodeWithTag(tag).performScrollTo().performTextReplacement(text)
    }

    private fun typeNew(password: String) {
        type(PROTECT_PASSWORD_TAG, password)
        type(PROTECT_REPEAT_TAG, password)
    }

    private fun save() = composeRule.onNode(hasText(bench.string(R.string.viewer_save)))

    /** Saves, waits for [news] over the document opened again, and for what can be done with it. */
    private fun saveAndAwait(news: Int, button: Int = R.string.viewer_save) {
        bench.click(button)
        composeRule.waitUntilExactlyOneExists(hasText(bench.string(news)), TIMEOUT_MS)
        bench.awaitWritable()
    }

    /** What a reader with [password] finds in the document at [uri]; null if it does not open. */
    private fun securityOf(uri: String, password: String?): DocumentSecurity? = runBlocking {
        val opened = engine.open(ByteArraySource("report.pdf", files.documents.getValue(uri)), password?.let(::DocumentPassword))
        (opened as? OpenResult.Opened)?.session?.use { it.info.security }
    }

    @Test
    fun aDocumentIsProtectedChangedAndFreedWhileItStaysOpen() {
        open()
        openDialog()
        composeRule.onNode(hasText(bench.string(R.string.viewer_protect_lost))).performScrollTo()
        save().assertIsNotEnabled()
        type(PROTECT_PASSWORD_TAG, PASSWORD)
        type(PROTECT_REPEAT_TAG, "$PASSWORD ")
        composeRule.onNode(hasText(bench.string(R.string.viewer_protect_mistyped))).assertExists()
        save().assertIsNotEnabled()
        type(PROTECT_REPEAT_TAG, PASSWORD)
        save().assertIsEnabled()
        saveAndAwait(R.string.viewer_protect_done)
        assertThat(bench.shown.properties.info.security.encryption?.keyBits).isEqualTo(256)
        assertThat(securityOf(FILE, null)).isNull()
        assertThat(securityOf(FILE, PASSWORD)).isNotNull()

        openDialog()
        typeNew("$PASSWORD 2")
        saveAndAwait(R.string.viewer_protect_done)
        assertThat(securityOf(FILE, PASSWORD)).isNull()
        assertThat(securityOf(FILE, "$PASSWORD 2")).isNotNull()

        openDialog()
        bench.click(R.string.viewer_protect_remove)
        composeRule.onNode(hasText(bench.string(R.string.viewer_protect_lost))).assertDoesNotExist()
        saveAndAwait(R.string.viewer_protect_removed)
        assertThat(securityOf(FILE, null)).isEqualTo(DocumentSecurity())
    }

    @Test
    fun limitsAreLiftedOnlyWithTheOwnersPassword() {
        open()
        openDialog()
        bench.click(R.string.viewer_protect_limit)
        composeRule.onNode(hasText(bench.string(R.string.viewer_protect_lost_owner))).performScrollTo()
        type(PROTECT_OWNER_TAG, OWNER)
        bench.click(R.string.viewer_protect_print)
        bench.click(R.string.viewer_protect_comment)
        saveAndAwait(R.string.viewer_protect_done)
        // It opens without a password, so it is shown as everybody sees it.
        val denied = setOf(DocumentPermission.Copy, DocumentPermission.Edit, DocumentPermission.Assemble)
        assertThat(bench.shown.properties.info.security.denied).isEqualTo(denied)

        openDialog()
        type(PROTECT_CURRENT_OWNER_TAG, "not $OWNER")
        bench.click(R.string.viewer_protect_remove)
        bench.click(R.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasText(bench.string(UiR.string.ui_password_wrong)), TIMEOUT_MS)
        assertThat(securityOf(FILE, null)?.denied).isEqualTo(denied)

        type(PROTECT_CURRENT_OWNER_TAG, OWNER)
        saveAndAwait(R.string.viewer_protect_removed)
        assertThat(securityOf(FILE, null)).isEqualTo(DocumentSecurity())
    }

    @Test
    fun aNewPasswordKeepsTheLimitsAsTheyWere() {
        open()
        openDialog()
        typeNew(PASSWORD)
        bench.click(R.string.viewer_protect_limit)
        type(PROTECT_OWNER_TAG, OWNER)
        bench.click(R.string.viewer_protect_copy)
        saveAndAwait(R.string.viewer_protect_done)
        // Its owner has it open, whom it denies nothing.
        assertThat(bench.shown.properties.info.security.denied).isEmpty()

        openDialog()
        typeNew("$PASSWORD 2")
        save().assertIsNotEnabled()
        type(PROTECT_OWNER_TAG, OWNER)
        saveAndAwait(R.string.viewer_protect_done)
        val denied = DocumentPermission.entries.toSet() - DocumentPermission.Copy - DocumentPermission.Accessibility
        assertThat(securityOf(FILE, "$PASSWORD 2")?.denied).isEqualTo(denied)
    }

    @Test
    fun aProtectedCopyIsShownAndTheDocumentStaysAsItWas() {
        open()
        openDialog()
        typeNew(PASSWORD)
        saveAndAwait(R.string.viewer_protect_done, button = R.string.viewer_save_copy)
        assertThat(files.documents.getValue(FILE)).isEqualTo(byteArrayOf(1))
        assertThat(securityOf(COPY, PASSWORD)).isNotNull()
        assertThat(bench.viewModel.copies.whereIs(FILE.toUri())).isEqualTo(COPY.toUri())
    }

    @Test
    fun aFileAnotherAppChangedOrThatFailsIsLeftAlone() {
        open()
        files.documents[FILE] = byteArrayOf(2, 2)
        openDialog()
        typeNew(PASSWORD)
        bench.click(R.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasText(bench.string(R.string.viewer_protect_file_changed)), TIMEOUT_MS)
        assertThat(files.documents.getValue(FILE)).isEqualTo(byteArrayOf(2, 2))

        files.documents[FILE] = byteArrayOf(1)
        files.failWrites = true
        bench.click(R.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasText(bench.string(R.string.viewer_protect_not_written)), TIMEOUT_MS)
        assertThat(files.documents.getValue(FILE)).isEqualTo(byteArrayOf(1))
    }

    private companion object {
        const val PASSWORD = "one, two % \u05E9"
        const val OWNER = "the maker's"
        val DOCUMENT = FakeDocument(List(2) { FakePage(size = PageSize(612f, 792f)) })
    }
}
