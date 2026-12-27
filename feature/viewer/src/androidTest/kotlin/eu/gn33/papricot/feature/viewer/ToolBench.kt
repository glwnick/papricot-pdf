// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.app.Activity
import android.content.Context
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
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.core.app.ActivityOptionsCompat
import androidx.core.net.toUri
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.openOrFail
import eu.gn33.papricot.core.testing.storage.MemoryFiles
import eu.gn33.papricot.core.ui.Tool
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.RandomAccessFile
import eu.gn33.papricot.core.ui.R as UiR

/**
 * The viewer with a document in a file, for tests of the tools that write it anew: files in memory, in a [folder] of the cache, and
 * Android's picker, which answers with [COPY] at once.
 */
@OptIn(ExperimentalTestApi::class)
internal class ToolBench(private val composeRule: ComposeContentTestRule, folder: String) {
    val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    val engine = FakeDocumentEngine()

    /** Empty, whatever a test that failed left in it. */
    val files = MemoryFiles(File(context.cacheDir, folder).apply { deleteRecursively() })
    val viewModel = ViewerViewModel(
        engine,
        // What was written, opened again as from its file.
        DocumentSources { uri: Uri -> ByteArraySource(NAME, files.documents.getValue(uri.toString())) },
        files,
        DocumentHistory.None,
        BitmapPageImageFactory,
        ViewerSettings(BUDGET_BYTES),
    )

    private val picker = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            val answer = Intent().setData(COPY.toUri())
            Handler(Looper.getMainLooper()).post { val _ = dispatchResult(requestCode, Activity.RESULT_OK, answer) }
        }
    }

    private val showing get() = viewModel.state.value as? ViewerUiState.Showing
    val shown: ShownDocument get() = checkNotNull(showing).document

    /** Closes the document and checks that nothing is left of what was written on the way. */
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
        assertThat(files.directory.list().orEmpty()).isEmpty()
        files.directory.deleteRecursively()
    }

    /** The bytes of [document] as the engine writes it, [size] of them. */
    fun fileOf(document: FakeDocument, size: Long): ByteArray = runBlocking {
        val file = File.createTempFile("made", ".pdf", context.cacheDir)
        val work = File.createTempFile("work", ".pdf", context.cacheDir)
        val sizeBefore = engine.compressedSize
        engine.compressedSize = { size }
        try {
            engine.openOrFail(document.asSource(NAME)).use { session ->
                session.startCompressing(writable(work)).use { it.write(CompressionLevel.Lossless, writable(file)) }
            }
            file.readBytes()
        } finally {
            engine.compressedSize = sizeBefore
            check(file.delete() && work.delete())
        }
    }

    private fun writable(file: File) = RandomAccessFile(file, "rw").let { FileDescriptorFile(file.name, it.fd, it) }

    /** Shows the document [read] gives, whose file has [bytes]. */
    fun open(bytes: ByteArray, read: () -> DocumentSource = { ByteArraySource(NAME, bytes) }) {
        files.documents[FILE] = bytes
        val request = object : DocumentRequest {
            override val uri = FILE
            override suspend fun open(): DocumentSource = read()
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
        if (files.readOnly) composeRule.waitUntil(TIMEOUT_MS) { showing != null } else awaitWritable()
    }

    fun awaitWritable() = composeRule.waitUntil(TIMEOUT_MS) { showing?.document?.file?.canSave == true }

    fun string(id: Int, vararg values: Any): String = context.getString(id, *values)

    fun click(id: Int) {
        val label = hasContentDescription(string(id)) or hasText(string(id))
        composeRule.waitUntilExactlyOneExists(label, TIMEOUT_MS)
        composeRule.onNode(label).performSemanticsAction(SemanticsActions.OnClick)
    }

    fun awaitText(id: Int) = composeRule.waitUntilExactlyOneExists(hasText(string(id)), TIMEOUT_MS)

    /** Chooses [tool] from the list of tools and waits until [shown] is. */
    fun openTool(tool: Tool, shown: SemanticsMatcher) {
        click(R.string.viewer_more_options)
        click(UiR.string.ui_tools)
        composeRule.waitUntilExactlyOneExists(hasTestTag(TOOLS_SHEET_TAG), TIMEOUT_MS)
        click(tool.title)
        composeRule.waitUntilExactlyOneExists(shown, TIMEOUT_MS)
    }

    companion object {
        const val FILE = "content://files/report.pdf"
        const val COPY = "content://files/copy.pdf"
        const val TIMEOUT_MS = 10_000L
        private const val NAME = "report.pdf"
        private const val BUDGET_BYTES = 64L * 1024 * 1024
    }
}
