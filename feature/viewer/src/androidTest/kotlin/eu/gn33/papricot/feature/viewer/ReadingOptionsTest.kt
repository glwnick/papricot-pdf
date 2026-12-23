// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.pm.ActivityInfo
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.waitUntilAtLeastOneExists
import androidx.compose.ui.test.waitUntilDoesNotExist
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.settings.OrientationLock
import eu.gn33.papricot.core.settings.ReadingOptions
import eu.gn33.papricot.core.settings.ReadingOptionsStore
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.core.storage.DocumentSources
import eu.gn33.papricot.core.testing.engine.FakeDocument
import eu.gn33.papricot.core.testing.engine.FakeDocumentEngine
import eu.gn33.papricot.core.testing.engine.FakePage
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.viewer.canvas.DOCUMENT_CANVAS_TAG
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The reading options (ADR 0029): chosen in their sheet, the volume keys turn pages, the screen stays on and its
 * orientation is locked while a document is shown, and nothing of it is left once the document is gone.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ReadingOptionsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val engine = FakeDocumentEngine()
    private val store = ReadingOptionsStore.InMemory()

    /** Whether the store takes its time to save, as the settings file does. */
    private var savesSlowly = false
    private val volumeKeys = VolumeKeys()
    private lateinit var viewModel: ViewerViewModel
    private lateinit var options: ReadingOptionsViewModel
    private var shown by mutableStateOf(true)

    private val document = FakeDocument(List(PAGE_COUNT) { FakePage() })

    private fun open(initial: ReadingOptions = ReadingOptions()) {
        store.options.value = initial
        viewModel = ViewerViewModel(
            engine,
            DocumentSources { error("URIs are not used here") },
            ReadOnlyFiles,
            DocumentHistory.None,
            BitmapPageImageFactory,
            ViewerSettings(BUDGET_BYTES),
        )
        options = ReadingOptionsViewModel(if (savesSlowly) SlowStore(store) else store)
        composeRule.runOnIdle { viewModel.open { document.asSource() } }
        composeRule.setContent {
            PapricotTheme {
                CompositionLocalProvider(LocalVolumeKeys provides volumeKeys) {
                    val state by viewModel.state.collectAsState()
                    val chosen by options.options.collectAsState()
                    if (shown) {
                        ViewerScreen(
                            state = state,
                            onOpenClick = {},
                            onPasswordSubmit = {},
                            onPasswordCancel = {},
                            onRetry = {},
                            readingOptions = chosen,
                            onReadingOptionsChange = options::change,
                        )
                    }
                }
            }
        }
        composeRule.waitUntilAtLeastOneExists(hasContentDescription(pageOf(1)), TIMEOUT_MS)
    }

    @After
    fun release() {
        composeRule.runOnIdle { viewModel.closeDocument() }
        composeRule.waitUntil(TIMEOUT_MS) { engine.openSessionCount == 0 && engine.openRenderedPixelsCount == 0 }
        engine.assertNoLeaks()
    }

    private fun pageOf(page: Int) = context.getString(R.string.viewer_page_of, page, PAGE_COUNT)

    private fun string(id: Int) = context.getString(id)

    private val shownPage: Int
        get() = composeRule.runOnIdle { checkNotNull(viewModel.state.value as? ViewerUiState.Showing).document.place.anchor.page }

    /** Leaves the viewer, as going back to the start screen does: the viewer is gone from the screen. */
    private fun leave() {
        composeRule.runOnIdle { shown = false }
        composeRule.waitUntilDoesNotExist(hasTestTag(DOCUMENT_CANVAS_TAG), TIMEOUT_MS)
    }

    private fun openSheet() {
        if (composeRule.onAllNodes(hasTestTag(VIEWER_TOP_BAR_TAG)).fetchSemanticsNodes().isEmpty()) {
            composeRule.onNodeWithTag(DOCUMENT_CANVAS_TAG).performTouchInput { click(center) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(VIEWER_TOP_BAR_TAG), TIMEOUT_MS)
        }
        composeRule.onNodeWithContentDescription(string(R.string.viewer_more_options)).performClick()
        composeRule.onNodeWithText(string(R.string.viewer_reading_options_menu)).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(READING_OPTIONS_SHEET_TAG), TIMEOUT_MS)
    }

    @Test
    fun eachOptionIsChosenInItsSheetAndTakesAtOnce() {
        open()
        openSheet()
        val volume = composeRule.onNodeWithText(string(R.string.viewer_options_volume_keys))
        val screenOn = composeRule.onNodeWithText(string(R.string.viewer_options_screen_on))
        val lock = composeRule.onNodeWithText(string(R.string.viewer_options_lock_orientation))
        volume.assertIsOff().performClick()
        composeRule.waitUntil(TIMEOUT_MS) { store.options.value.volumeKeysTurnPages }
        volume.assertIsOn()
        screenOn.assertIsOff().performClick()
        composeRule.waitUntil(TIMEOUT_MS) { store.options.value.keepScreenOn }
        screenOn.assertIsOn()
        composeRule.waitUntil(TIMEOUT_MS) { keepsScreenOn() }

        // Locked as the reader sees the screen, where Android lets an app lock it.
        val (lockable, seen) = composeRule.runOnIdle {
            val configuration = composeRule.activity.resources.configuration
            val rotation = checkNotNull(composeRule.activity.window.decorView.display).rotation
            val multiWindow = composeRule.activity.isInMultiWindowMode
            ScreenOrientation.canLock(smallestWidthDp = configuration.smallestScreenWidthDp, multiWindow = multiWindow) to
                ScreenOrientation.lockFor(configuration.orientation, rotation)
        }
        if (!lockable) {
            lock.assertDoesNotExist()
            return
        }
        val portrait = seen == OrientationLock.Portrait || seen == OrientationLock.ReversePortrait
        val lockedText = string(if (portrait) R.string.viewer_options_locked_portrait else R.string.viewer_options_locked_landscape)
        lock.assertIsOff().performClick()
        composeRule.waitUntil(TIMEOUT_MS) { store.options.value.orientationLock == seen }
        composeRule.waitUntilExactlyOneExists(hasText(lockedText), TIMEOUT_MS)
        assertThat(requestedOrientation()).isEqualTo(ScreenOrientation.requested(seen))
        lock.assertIsOn().performClick()
        composeRule.waitUntil(TIMEOUT_MS) { store.options.value.orientationLock == OrientationLock.Off }
        composeRule.waitUntilDoesNotExist(hasText(lockedText), TIMEOUT_MS)
        assertThat(requestedOrientation()).isEqualTo(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
    }

    @Test
    fun switchesTurnedOnOneAfterTheOtherAllStayOnWhileTheSettingsAreSaved() {
        savesSlowly = true
        open()
        openSheet()
        composeRule.onNodeWithText(string(R.string.viewer_options_volume_keys)).performClick()
        composeRule.onNodeWithText(string(R.string.viewer_options_screen_on)).performClick()
        composeRule.waitUntil(TIMEOUT_MS) { store.options.value.keepScreenOn }
        assertThat(store.options.value).isEqualTo(ReadingOptions(volumeKeysTurnPages = true, keepScreenOn = true))
    }

    @Test
    fun theVolumeKeysTurnPagesOnlyWhenTheReaderWantsThem() {
        open()
        // Off, as the app ships: the keys change the volume.
        assertThat(press(KeyEvent.KEYCODE_VOLUME_DOWN)).isFalse()
        assertThat(shownPage).isEqualTo(0)

        composeRule.runOnIdle { options.change { it.copy(volumeKeysTurnPages = true) } }
        composeRule.waitUntil(TIMEOUT_MS) { options.options.value.volumeKeysTurnPages }
        assertThat(press(KeyEvent.KEYCODE_VOLUME_DOWN)).isTrue()
        composeRule.waitUntil(TIMEOUT_MS) { shownPage == 1 }
        // Down and up are both used up, so the volume does not change; other keys are left alone.
        assertThat(press(KeyEvent.KEYCODE_VOLUME_UP)).isTrue()
        composeRule.waitUntil(TIMEOUT_MS) { shownPage == 0 }
        assertThat(press(KeyEvent.KEYCODE_ENTER)).isFalse()

        // Gone with the document.
        leave()
        assertThat(press(KeyEvent.KEYCODE_VOLUME_DOWN)).isFalse()
    }

    @Test
    fun theScreenStaysOnAndKeepsItsOrientationOnlyWhileReading() {
        open(ReadingOptions(keepScreenOn = true, orientationLock = OrientationLock.Portrait))
        composeRule.waitUntil(TIMEOUT_MS) { keepsScreenOn() }
        assertThat(requestedOrientation()).isEqualTo(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)

        leave()
        composeRule.waitUntil(TIMEOUT_MS) { !keepsScreenOn() }
        assertThat(requestedOrientation()).isEqualTo(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
    }

    /** Offers [code] to the viewer as the activity does, down then up: whether both were used. */
    private fun press(code: Int): Boolean = composeRule.runOnIdle {
        val time = SystemClock.uptimeMillis()
        val down = volumeKeys.dispatch(KeyEvent(time, time, KeyEvent.ACTION_DOWN, code, 0))
        val up = volumeKeys.dispatch(KeyEvent(time, time, KeyEvent.ACTION_UP, code, 0))
        down && up
    }

    private fun requestedOrientation(): Int = composeRule.runOnIdle { composeRule.activity.requestedOrientation }

    /** Whether any view of the activity keeps the screen on. */
    private fun keepsScreenOn(): Boolean = composeRule.runOnIdle { composeRule.activity.window.decorView.keepsScreenOn() }

    private fun View.keepsScreenOn(): Boolean =
        keepScreenOn || (this is ViewGroup && (0 until childCount).any { getChildAt(it).keepsScreenOn() })

    /** Saves into [saved] only after a while, as a file on a busy device does. */
    private class SlowStore(private val saved: ReadingOptionsStore.InMemory) : ReadingOptionsStore {
        override val options = saved.options

        override suspend fun change(change: (ReadingOptions) -> ReadingOptions) {
            delay(SAVE_MS)
            saved.change(change)
        }
    }

    private companion object {
        const val SAVE_MS = 500L
        const val PAGE_COUNT = 6
        const val TIMEOUT_MS = 10_000L
        const val BUDGET_BYTES = 128L * 1024 * 1024
    }
}
