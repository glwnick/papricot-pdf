// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.EntryPointAccessors
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.ipc.RemoteDocumentEngine
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.storage.UnsavedEditStore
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
import java.io.File
import eu.gn33.papricot.core.ui.R as UiR
import eu.gn33.papricot.feature.home.R as HomeR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * What a user lives through: unsaved notes on a PDF from Downloads, then the engine crashes or the app is closed from
 * the recent apps, and the notes come back when the document opens again (docs/adr/0037-unsaved-edits.md). Runs
 * against the real DocumentsUI and the isolated engine of each Android version.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class UnsavedEditsEndToEndTest {
    @get:Rule(order = 0)
    val freshInstall = FreshInstallRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val debug = EntryPointAccessors.fromApplication(context, DebugAccess::class.java)
    private val keptFolder = File(context.noBackupFilesDir, UnsavedEditStore.FOLDER)
    private lateinit var file: DownloadsTestFile

    /** The activity on screen: the rule's, or one started again after it was closed. */
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun putTestFileInDownloads() {
        composeRule.enableAccessibilityChecks()
        file = DownloadsTestFile(instrumentation)
    }

    @After
    fun cleanUp() {
        scenario?.close()
        runBlocking { debug.settings().setIncognito(false) }
        file.delete()
    }

    private fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

    private fun viewer(): ViewerViewModel {
        val started = scenario ?: return ViewModelProvider(composeRule.activity)[ViewerViewModel::class.java]
        var viewer: ViewerViewModel? = null
        started.onActivity { viewer = ViewModelProvider(it)[ViewerViewModel::class.java] }
        return checkNotNull(viewer)
    }

    private fun waitFor(matcher: SemanticsMatcher, timeout: Long = TIMEOUT_MS) = composeRule.waitUntilExactlyOneExists(matcher, timeout)

    private fun waitForFirstPage() {
        waitFor(hasContentDescription(string(ViewerR.string.viewer_page_of, 1, SmokeDocument.PAGE_COUNT)), OPEN_TIMEOUT_MS)
    }

    private fun openFromPicker() {
        composeRule.onNodeWithText(string(HomeR.string.home_open_pdf)).performClick()
        SystemPicker(device).pick(file.name)
        waitForFirstPage()
    }

    private fun addNote(text: String) = runBlocking(Dispatchers.Main) {
        val shown = viewer().state.value as ViewerUiState.Showing
        shown.document.file.edit(DocumentEdit.AddAnnotation(PageIndex(0), NOTE.copy(text = text)))
    }

    /** Waits until every edit made so far is written: the history writes them in order, after any other call. */
    private fun keptSoFar(): List<File> = runBlocking {
        val _ = debug.history().unsavedEdits.kept("content://none")
        keptFolder.listFiles().orEmpty().toList()
    }

    /** The edits are kept once the viewer knows the history keeps the document, shortly after it shows. */
    private fun waitUntilKept() = composeRule.waitUntil(TIMEOUT_MS) { keptSoFar().size == 1 }

    private fun restoreAndSave() {
        waitFor(hasText(string(ViewerR.string.viewer_restore_title)))
        composeRule.onNodeWithText(string(ViewerR.string.viewer_restore)).performClick()
        composeRule.onNodeWithContentDescription(string(ViewerR.string.viewer_more_options)).performClick()
        composeRule.onNodeWithText(string(ViewerR.string.viewer_save)).performClick()
        waitFor(hasText(string(ViewerR.string.viewer_saved)), SAVE_TIMEOUT_MS)
    }

    private suspend fun notesIn(bytes: ByteArray): List<String> {
        val engine = RemoteDocumentEngine(context)
        try {
            val session = (engine.open(ByteArraySource("saved.pdf", bytes)) as OpenResult.Opened).session
            return session.use { it.annotations(PageIndex(0)).map { annotation -> annotation.content.text } }
        } finally {
            engine.close()
        }
    }

    @Test
    fun notesComeBackAfterTheEngineStops() {
        openFromPicker()
        addNote("First")
        addNote("Second")
        waitUntilKept()

        runBlocking { debug.engine().crashEngineForTesting() }
        // The next edit finds the engine gone, and the viewer says so.
        assertThat(runCatching { addNote("Lost") }.exceptionOrNull()).isInstanceOf(EngineDiedException::class.java)
        waitFor(hasText(string(ViewerR.string.viewer_error_engine)))
        composeRule.onNodeWithText(string(ViewerR.string.viewer_try_again)).performClick()
        waitForFirstPage()

        restoreAndSave()
        assertThat(runBlocking { notesIn(file.bytes()) }).containsExactly("First", "Second").inOrder()
        assertThat(keptSoFar()).isEmpty()
    }

    @Test
    fun notesComeBackAfterTheAppIsClosed() {
        openFromPicker()
        addNote("Kept")
        waitUntilKept()

        // As when the reader swipes the app away: the activity and its view model go, without being asked to save.
        composeRule.activityRule.scenario.close()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor(hasText(file.name))
        composeRule.onNodeWithText(file.name).performClick()
        waitForFirstPage()

        restoreAndSave()
        assertThat(runBlocking { notesIn(file.bytes()) }).containsExactly("Kept")
    }

    @Test
    fun discardingTheChangesLeavesNothingKept() {
        openFromPicker()
        addNote("Discarded")
        waitUntilKept()

        // Once the change is on screen, with the back handler it enables.
        composeRule.waitForIdle()
        device.pressBack()
        waitFor(hasText(string(ViewerR.string.viewer_unsaved_title, file.name)))
        composeRule.onNodeWithText(string(ViewerR.string.viewer_unsaved_discard)).performClick()
        waitFor(hasText(string(HomeR.string.home_open_pdf)))
        assertThat(keptSoFar()).isEmpty()
    }

    @Test
    fun incognitoKeepsNothing() {
        runBlocking { debug.settings().setIncognito(true) }
        waitFor(hasContentDescription(string(UiR.string.ui_incognito_on)))
        openFromPicker()
        addNote("Private")
        assertThat(keptSoFar()).isEmpty()
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val OPEN_TIMEOUT_MS = 20_000L
        const val SAVE_TIMEOUT_MS = 20_000L

        val NOTE = AnnotationContent(kind = AnnotationKind.Text, bounds = Rect(500f, 100f, 520f, 120f), color = 0xFFCC00)
    }
}
