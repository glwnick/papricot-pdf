// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentPlace
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** The viewer puts documents the user opened by their URI on the recent documents, with a JPEG of page 1. */
@RunWith(AndroidJUnit4::class)
class OpenHistoryDeviceTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private val history = KeepingHistory()
    private lateinit var viewModel: ViewerViewModel

    private fun show(document: FakeDocument) {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources {
                document.asSource(NAME)
            },
            ReadOnlyFiles, history, BitmapPageImageFactory, ViewerSettings(BUDGET_BYTES)
        )
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(
                    state = state,
                    onOpenClick = {},
                    onPasswordSubmit = viewModel::submitPassword,
                    onPasswordCancel = {},
                    onRetry = {},
                    onBack = {},
                )
            }
        }
        composeRule.runOnIdle { viewModel.show(URI) }
    }

    private fun waitForPageOne() = composeRule.waitUntilExactlyOneExists(
        hasContentDescription(context.getString(R.string.viewer_page_of, 1, 2)),
        TIMEOUT_MS,
    )

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    @Test
    fun aDocumentOpenedByItsUriIsRecordedWithAJpegOfPage1() {
        show(FakeDocument(listOf(FakePage(size = A4, paperColor = Color.WHITE), FakePage())))
        waitForPageOne()
        composeRule.waitUntil(TIMEOUT_MS) { history.thumbnails.isNotEmpty() }

        assertThat(history.recorded).containsExactly(URI.toString() to NAME)
        val jpeg = history.thumbnails.getValue(URI.toString())
        val image = checkNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)) { "Not an image" }
        // A portrait page: its height is the thumbnail size, its width follows the page's shape.
        assertThat(image.height).isEqualTo(history.thumbnailSize)
        assertThat(image.width).isWithin(1).of(history.thumbnailSize * 595 / 842)
        assertThat(Color.red(image.getPixel(image.width / 2, image.height / 2))).isAtLeast(WHITE_ENOUGH)
    }

    @Test
    fun aDocumentThatNeededAPasswordIsRecordedWithoutAThumbnail() {
        show(FakeDocument(listOf(FakePage(), FakePage()), password = PASSWORD))
        composeRule.waitUntil(TIMEOUT_MS) { viewModel.state.value is ViewerUiState.NeedsPassword }
        composeRule.runOnIdle { viewModel.submitPassword(PASSWORD) }
        waitForPageOne()
        composeRule.waitUntil(TIMEOUT_MS) { history.recorded.isNotEmpty() }
        composeRule.waitForIdle()

        assertThat(history.recorded).containsExactly(URI.toString() to NAME)
        assertThat(history.thumbnails).isEmpty()
    }

    private class KeepingHistory : DocumentHistory {
        val recorded = CopyOnWriteArrayList<Pair<String, String>>()
        val thumbnails = ConcurrentHashMap<String, ByteArray>()

        override val thumbnailSize: Int = 168

        override suspend fun record(uri: String, displayName: String): Boolean {
            recorded += uri to displayName
            return true
        }

        override suspend fun storeThumbnail(uri: String, jpeg: ByteArray?) {
            if (jpeg == null) thumbnails.remove(uri) else thumbnails[uri] = jpeg
        }

        val places = ConcurrentHashMap<String, DocumentPlace>()

        override suspend fun place(uri: String): DocumentPlace? = places[uri]

        override fun keepPlace(uri: String, place: DocumentPlace) {
            places[uri] = place
        }
    }

    private companion object {
        val URI: Uri = Uri.parse("content://eu.gn33.papricot.test/document/atlas")
        const val NAME = "Atlas.pdf"
        const val PASSWORD = "leaf"
        val A4 = PageSize(595f, 842f)
        const val WHITE_ENOUGH = 245
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
