// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.ipc.RemoteDocumentEngine
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.feature.viewer.ViewerUiState
import eu.gn33.papricot.feature.viewer.ViewerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.feature.home.R as HomeR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * What a user does: open a PDF from Downloads in the system picker, change it, save it from the menu into the same file,
 * and be asked before leaving changes unsaved (docs/adr/0036-saving.md). Runs against the real DocumentsUI and the
 * isolated engine of each Android version.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SaveEndToEndTest {
    @get:Rule(order = 0)
    val freshInstall = FreshInstallRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun putTestFileInDownloads() {
        composeRule.enableAccessibilityChecks()
        file = DownloadsTestFile(instrumentation)
    }

    @After
    fun removeTestFile() = file.delete()

    private val activity get() = composeRule.activity
    private val viewer get() = ViewModelProvider(activity)[ViewerViewModel::class.java]

    private fun openFromPicker() {
        composeRule.onNodeWithText(activity.getString(HomeR.string.home_open_pdf)).performClick()
        SystemPicker(device).pick(file.name)
        val pageLabel = activity.getString(ViewerR.string.viewer_page_of, 1, SmokeDocument.PAGE_COUNT)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(pageLabel), timeoutMillis = OPEN_TIMEOUT_MS)
        // Whether the file can be written is known shortly after it shows.
        composeRule.waitUntil(OPEN_TIMEOUT_MS) { composeRule.runOnUiThread<Boolean> { shownFile().canSave } }
    }

    private fun shownFile() = (viewer.state.value as ViewerUiState.Showing).document.file

    private fun addNote(text: String) = runBlocking(Dispatchers.Main) {
        shownFile().edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE.copy(text = text)))
    }

    /**
     * Android's back, once what the test changed is on screen: the Compose test clock moves only while a test waits on
     * Compose, so the screen would otherwise not yet have the back handler that the change enables.
     */
    private fun pressBack() {
        composeRule.waitForIdle()
        device.pressBack()
    }

    private fun menu(item: Int) {
        composeRule.onNodeWithContentDescription(activity.getString(ViewerR.string.viewer_more_options)).performClick()
        composeRule.onNodeWithText(activity.getString(item)).performClick()
    }

    private suspend fun notesIn(bytes: ByteArray): List<String> {
        val engine = RemoteDocumentEngine(instrumentation.targetContext)
        try {
            val session = (engine.open(ByteArraySource("saved.pdf", bytes)) as OpenResult.Opened).session
            return session.use { it.annotations(PageIndex(0)).map { annotation -> annotation.content.text } }
        } finally {
            engine.close()
        }
    }

    @Test
    fun aChangeIsSavedIntoTheFileFromTheMenu() {
        val original = file.bytes()
        openFromPicker()
        addNote("Saved here")

        menu(ViewerR.string.viewer_save)
        composeRule.waitUntilExactlyOneExists(hasText(activity.getString(ViewerR.string.viewer_saved)), timeoutMillis = SAVE_TIMEOUT_MS)

        val saved = file.bytes()
        // Saved incrementally: the original bytes, then the change.
        assertThat(saved.copyOf(original.size)).isEqualTo(original)
        assertThat(saved.size).isGreaterThan(original.size)
        assertThat(runBlocking { notesIn(saved) }).containsExactly("Saved here")
        // Nothing is left in private storage once the file has the change.
        assertThat(java.io.File(activity.noBackupFilesDir, "saving").list().orEmpty()).isEmpty()

        // Nothing unsaved now: back leaves without asking.
        pressBack()
        composeRule.waitUntilExactlyOneExists(hasText(activity.getString(HomeR.string.home_open_pdf)), timeoutMillis = LEAVE_TIMEOUT_MS)
    }

    @Test
    fun leavingWithUnsavedChangesAsksAndDiscardingLeavesTheFileAsItWas() {
        val original = file.bytes()
        openFromPicker()
        addNote("Never saved")

        pressBack()
        val title = activity.getString(ViewerR.string.viewer_unsaved_title, file.name)
        composeRule.waitUntilExactlyOneExists(hasText(title), timeoutMillis = LEAVE_TIMEOUT_MS)
        // Keep editing stays in the document.
        composeRule.onNodeWithText(activity.getString(ViewerR.string.viewer_unsaved_keep)).performClick()
        composeRule.waitUntil(LEAVE_TIMEOUT_MS) { composeRule.onAllNodes(hasText(title)).fetchSemanticsNodes().isEmpty() }
        composeRule.onNodeWithText(file.name).assertExists()

        composeRule.onNodeWithContentDescription(activity.getString(ViewerR.string.viewer_back)).performClick()
        composeRule.waitUntilExactlyOneExists(hasText(title), timeoutMillis = LEAVE_TIMEOUT_MS)
        composeRule.onNodeWithText(activity.getString(ViewerR.string.viewer_unsaved_discard)).performClick()
        composeRule.waitUntilExactlyOneExists(hasText(activity.getString(HomeR.string.home_open_pdf)), timeoutMillis = LEAVE_TIMEOUT_MS)
        assertThat(file.bytes()).isEqualTo(original)
    }

    @Test
    fun savingWhenAskedOnLeavingSavesAndLeaves() {
        openFromPicker()
        addNote("Saved on leaving")

        pressBack()
        composeRule.waitUntilExactlyOneExists(
            hasText(activity.getString(ViewerR.string.viewer_unsaved_title, file.name)),
            timeoutMillis = LEAVE_TIMEOUT_MS
        )
        composeRule.onNodeWithText(activity.getString(ViewerR.string.viewer_save)).performClick()

        composeRule.waitUntilExactlyOneExists(hasText(activity.getString(HomeR.string.home_open_pdf)), timeoutMillis = SAVE_TIMEOUT_MS)
        assertThat(runBlocking { notesIn(file.bytes()) }).containsExactly("Saved on leaving")
    }

    private companion object {
        const val OPEN_TIMEOUT_MS = 20_000L
        const val SAVE_TIMEOUT_MS = 20_000L
        const val LEAVE_TIMEOUT_MS = 5_000L

        val NOTE = AnnotationContent(kind = AnnotationKind.Text, bounds = Rect(500f, 100f, 520f, 120f), color = 0xFFCC00)
    }
}
