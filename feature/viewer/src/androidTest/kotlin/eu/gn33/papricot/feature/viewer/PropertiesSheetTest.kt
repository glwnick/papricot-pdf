// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.icu.util.LocaleData
import android.icu.util.ULocale
import android.text.format.DateUtils
import android.view.KeyEvent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.testing.engine.PropertiesDocument
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The document properties sheet (ADR 0027), opened from the bar's menu. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PropertiesSheetTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private lateinit var viewModel: ViewerViewModel

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun open(document: FakeDocument) {
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        composeRule.runOnIdle { viewModel.open { document.asSource(NAME) } }
        composeRule.setContent {
            PapricotTheme {
                val state by viewModel.state.collectAsState()
                ViewerScreen(state = state, onOpenClick = {}, onPasswordSubmit = {}, onPasswordCancel = {}, onRetry = {})
            }
        }
        // Shown, with its bars; a first page too damaged to be read has no page to wait for.
        composeRule.waitUntilExactlyOneExists(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
    }

    /** Opens the sheet from the bar's menu, showing the bars first if they are hidden. */
    private fun openSheet() {
        if (composeRule.onAllNodes(hasTestTag(VIEWER_TOP_BAR_TAG)).fetchSemanticsNodes().isEmpty()) {
            composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performTouchInput { click(center) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
        }
        composeRule.onNodeWithContentDescription(context.getString(R.string.viewer_more_options)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.viewer_properties_menu)).performScrollTo().performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(PROPERTIES_SHEET_TAG), TIMEOUT_MS)
    }

    /** Scrolls the sheet to the row with [label] and checks that it shows [value]. */
    private fun assertRow(label: Int, value: String) {
        composeRule.onNode(hasText(context.getString(label)) and hasText(value)).performScrollTo().assertIsDisplayed()
    }

    private fun assertNoRow(label: Int) {
        composeRule.onNode(hasText(context.getString(label))).assertDoesNotExist()
    }

    private val usesInches = LocaleData.getMeasurementSystem(ULocale.getDefault()) == LocaleData.MeasurementSystem.US

    private fun dateAndTime(utc: String): String = DateUtils.formatDateTime(
        context,
        Instant.parse(utc).toEpochMilli(),
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME,
    )

    @Test
    fun theSheetShowsEverythingTheDocumentSaysAboutItself() {
        open(PropertiesDocument.fake)
        openSheet()
        val metadata = PropertiesDocument.METADATA
        assertRow(R.string.viewer_properties_title, metadata.title!!)
        assertRow(R.string.viewer_properties_author, metadata.author!!)
        assertRow(R.string.viewer_properties_subject, metadata.subject!!)
        assertRow(R.string.viewer_properties_keywords, metadata.keywords!!)
        // Dates in the reader's own format and time zone, not as the file writes them.
        assertRow(R.string.viewer_properties_created, dateAndTime("2026-03-14T08:30:00Z"))
        assertRow(R.string.viewer_properties_modified, dateAndTime("2026-12-01T17:45:12Z"))
        assertRow(R.string.viewer_properties_creator, metadata.creator!!)
        assertRow(R.string.viewer_properties_producer, metadata.producer!!)
        assertRow(R.string.viewer_properties_file_name, NAME)
        val bytes = document().properties.fileSize
        assertRow(
            R.string.viewer_properties_file_size,
            context.resources.getQuantityString(R.plurals.viewer_properties_bytes, bytes.toInt(), "$bytes")
        )
        assertRow(R.string.viewer_properties_version, "1.6")
        assertRow(R.string.viewer_properties_pages, "3")
        // The first page, US Letter; the last one is A4.
        val letter = context.getString(
            R.string.viewer_properties_paper,
            context.getString(R.string.viewer_properties_letter),
            if (usesInches) "8.5 × 11 in" else "216 × 279 mm",
        )
        assertRow(R.string.viewer_properties_page_size, letter)
        assertRow(R.string.viewer_properties_page_size, context.getString(R.string.viewer_properties_sizes_differ, "1"))
        assertRow(R.string.viewer_properties_encryption, context.getString(R.string.viewer_properties_encryption_key, "AES", 128))
        val denied = listOf(
            R.string.viewer_properties_no_print,
            R.string.viewer_properties_no_copy,
            R.string.viewer_properties_no_edit,
            R.string.viewer_properties_no_annotate,
            R.string.viewer_properties_no_fill_forms,
            R.string.viewer_properties_no_assemble,
        )
        assertRow(R.string.viewer_properties_restrictions, denied.joinToString("\n") { context.getString(it) })

        // Back closes it, as it does other sheets.
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitUntilDoesNotExist(hasTestTag(PROPERTIES_SHEET_TAG), TIMEOUT_MS)
    }

    @Test
    fun aPlainDocumentShowsOnlyWhatItHas() {
        open(FakeDocument(List(2) { FakePage() }, metadata = DocumentMetadata(title = "  ", author = "Ada", creationDate = "last spring")))
        openSheet()
        assertNoRow(R.string.viewer_properties_title)
        assertRow(R.string.viewer_properties_author, "Ada")
        // A date the reader's apps cannot read is shown as written.
        assertRow(R.string.viewer_properties_created, "last spring")
        assertNoRow(R.string.viewer_properties_subject)
        val a4 = context.getString(R.string.viewer_properties_paper, "A4", if (usesInches) "8.26 × 11.69 in" else "210 × 297 mm")
        assertRow(R.string.viewer_properties_page_size, a4)
        composeRule.onNode(hasText(context.getString(R.string.viewer_properties_sizes_differ, "1"))).assertDoesNotExist()
        assertRow(R.string.viewer_properties_encryption, context.getString(R.string.viewer_properties_not_encrypted))
        assertNoRow(R.string.viewer_properties_restrictions)
    }

    @Test
    fun datesShowOnlyWhatTheFileGivesAndKeepTheirDay() {
        val dates = DocumentMetadata(creationDate = "D:20260704+14'00'", modificationDate = "D:2019")
        open(FakeDocument(List(1) { FakePage() }, metadata = dates))
        openSheet()
        // Midnight at +14:00 is the day before almost everywhere; a date without a time of day keeps its day.
        val day = LocalDate.of(2026, 7, 4).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertRow(
            R.string.viewer_properties_created,
            DateUtils.formatDateTime(context, day, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR),
        )
        // A year alone is not the first of January.
        assertRow(R.string.viewer_properties_modified, "2019")
    }

    @Test
    fun aPageWhoseSizeCannotBeReadSaysSo() {
        open(FakeDocument(listOf(FakePage(unloadable = true), FakePage(), FakePage(size = PageSize(612f, 792f)))))
        openSheet()
        // Not the size of a page next to it; the pages that can be read differ, so the note stays.
        assertRow(R.string.viewer_properties_page_size, context.getString(R.string.viewer_properties_page_size_unknown))
        assertRow(R.string.viewer_properties_page_size, context.getString(R.string.viewer_properties_sizes_differ, "1"))
    }

    private fun document(): ShownDocument = (viewModel.state.value as ViewerUiState.Showing).document

    private companion object {
        const val NAME = "Annual report.pdf"
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 64L * 1024 * 1024
    }
}
