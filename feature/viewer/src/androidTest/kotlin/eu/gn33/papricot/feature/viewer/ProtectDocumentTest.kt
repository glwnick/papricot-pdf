// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.core.app.ActivityOptionsCompat
import androidx.core.net.toUri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.DocumentPermission
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import eu.gn33.papricot.core.ui.Tool
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import eu.gn33.papricot.core.ui.R as UiR

/** Protecting a document from the viewer, changing that and removing it (docs/adr/0074-password-protection.md). */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ProtectDocumentTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private val files = MemoryFiles(File(context.cacheDir, "protect-document-test"))

    /** The system's picker, which answers with [COPY] at once. */
    private val picker = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            val answer = Intent().setData(COPY.toUri())
            Handler(Looper.getMainLooper()).post { val _ = dispatchResult(requestCode, Activity.RESULT_OK, answer) }
        }
    }
    private val viewModel = ViewerViewModel(
        engine,
        // What was written, opened again as from its file.
        DocumentSources { uri: Uri -> ByteArraySource("report.pdf", files.documents.getValue(uri.toString())) },
        files,
        DocumentHistory.None,
        BitmapPageImageFactory,
        ViewerSettings(BUDGET_BYTES),
    )

    private val showing get() = viewModel.state.value as? ViewerUiState.Showing
    private val shown get() = checkNotNull(showing).document

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
        assertThat(files.directory.list().orEmpty()).isEmpty()
        files.directory.deleteRecursively()
    }

    private fun open() {
        files.documents[FILE] = byteArrayOf(1)
        val request = object : DocumentRequest {
            override val uri = FILE
            override suspend fun open(): DocumentSource = DOCUMENT.asSource("report.pdf")
        }
        composeRule.runOnIdle { viewModel.open(request) }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = picker
        }
        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                PapricotTheme {
                    val state by viewModel.state.collectAsState()
                    ViewerScreen(
                        state = state,
                        onOpenClick = {},
                        onPasswordSubmit = viewModel::submitPassword,
                        onPasswordCancel = {},
                        onRetry = {},
                        changeActions = (state as? ViewerUiState.Showing)?.document?.file?.actions ?: ChangeActions.None,
                    )
                }
            }
        }
        awaitWritable()
    }

    private fun awaitWritable() = composeRule.waitUntil(TIMEOUT_MS) { showing?.document?.file?.canSave == true }

    private fun string(id: Int, vararg values: Any) = context.getString(id, *values)

    private fun click(id: Int) {
        val label = hasContentDescription(string(id)) or hasText(string(id))
        composeRule.waitUntilExactlyOneExists(label, TIMEOUT_MS)
        composeRule.onNode(label).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun openDialog() {
        click(R.string.viewer_more_options)
        click(UiR.string.ui_tools)
        composeRule.waitUntilExactlyOneExists(hasTestTag(TOOLS_SHEET_TAG), TIMEOUT_MS)
        click(Tool.Protect.title)
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_protect_title)), TIMEOUT_MS)
    }

    private fun type(tag: String, text: String) {
        composeRule.onNodeWithTag(tag).performScrollTo().performTextReplacement(text)
    }

    private fun typeNew(password: String) {
        type(PROTECT_PASSWORD_TAG, password)
        type(PROTECT_REPEAT_TAG, password)
    }

    private fun save() = composeRule.onNode(hasText(string(R.string.viewer_save)))

    /** Saves, waits for [news] over the document opened again, and for what can be done with it. */
    private fun saveAndAwait(news: Int, button: Int = R.string.viewer_save) {
        click(button)
        composeRule.waitUntilExactlyOneExists(hasText(string(news)), TIMEOUT_MS)
        awaitWritable()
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
        composeRule.onNode(hasText(string(R.string.viewer_protect_lost))).performScrollTo()
        save().assertIsNotEnabled()
        type(PROTECT_PASSWORD_TAG, PASSWORD)
        type(PROTECT_REPEAT_TAG, "$PASSWORD ")
        composeRule.onNode(hasText(string(R.string.viewer_protect_mistyped))).assertExists()
        save().assertIsNotEnabled()
        type(PROTECT_REPEAT_TAG, PASSWORD)
        save().assertIsEnabled()
        saveAndAwait(R.string.viewer_protect_done)
        assertThat(shown.properties.info.security.encryption?.keyBits).isEqualTo(256)
        assertThat(securityOf(FILE, null)).isNull()
        assertThat(securityOf(FILE, PASSWORD)).isNotNull()

        openDialog()
        typeNew("$PASSWORD 2")
        saveAndAwait(R.string.viewer_protect_done)
        assertThat(securityOf(FILE, PASSWORD)).isNull()
        assertThat(securityOf(FILE, "$PASSWORD 2")).isNotNull()

        openDialog()
        click(R.string.viewer_protect_remove)
        composeRule.onNode(hasText(string(R.string.viewer_protect_lost))).assertDoesNotExist()
        saveAndAwait(R.string.viewer_protect_removed)
        assertThat(securityOf(FILE, null)).isEqualTo(DocumentSecurity())
    }

    @Test
    fun limitsAreLiftedOnlyWithTheOwnersPassword() {
        open()
        openDialog()
        click(R.string.viewer_protect_limit)
        composeRule.onNode(hasText(string(R.string.viewer_protect_lost_owner))).performScrollTo()
        type(PROTECT_OWNER_TAG, OWNER)
        click(R.string.viewer_protect_print)
        click(R.string.viewer_protect_comment)
        saveAndAwait(R.string.viewer_protect_done)
        // It opens without a password, so it is shown as everybody sees it.
        val denied = setOf(DocumentPermission.Copy, DocumentPermission.Edit, DocumentPermission.Assemble)
        assertThat(shown.properties.info.security.denied).isEqualTo(denied)

        openDialog()
        type(PROTECT_CURRENT_OWNER_TAG, "not $OWNER")
        click(R.string.viewer_protect_remove)
        click(R.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasText(string(UiR.string.ui_password_wrong)), TIMEOUT_MS)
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
        click(R.string.viewer_protect_limit)
        type(PROTECT_OWNER_TAG, OWNER)
        click(R.string.viewer_protect_copy)
        saveAndAwait(R.string.viewer_protect_done)
        // Its owner has it open, whom it denies nothing.
        assertThat(shown.properties.info.security.denied).isEmpty()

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
        assertThat(viewModel.copies.whereIs(FILE.toUri())).isEqualTo(COPY.toUri())
    }

    @Test
    fun aFileAnotherAppChangedOrThatFailsIsLeftAlone() {
        open()
        files.documents[FILE] = byteArrayOf(2, 2)
        openDialog()
        typeNew(PASSWORD)
        click(R.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_protect_file_changed)), TIMEOUT_MS)
        assertThat(files.documents.getValue(FILE)).isEqualTo(byteArrayOf(2, 2))

        files.documents[FILE] = byteArrayOf(1)
        files.failWrites = true
        click(R.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasText(string(R.string.viewer_protect_not_written)), TIMEOUT_MS)
        assertThat(files.documents.getValue(FILE)).isEqualTo(byteArrayOf(1))
    }

    private companion object {
        const val FILE = "content://files/report.pdf"
        const val COPY = "content://files/copy.pdf"
        const val PASSWORD = "one, two % \u05E9"
        const val OWNER = "the maker's"
        const val BUDGET_BYTES = 64L * 1024 * 1024
        const val TIMEOUT_MS = 10_000L
        val DOCUMENT = FakeDocument(List(2) { FakePage(size = PageSize(612f, 792f)) })
    }
}
