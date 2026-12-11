// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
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
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.feature.viewer.ViewerUiState
import eu.gn33.papricot.feature.viewer.ViewerViewModel
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.feature.home.R as HomeR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * What a user does: tap "Open PDF", choose a file in the system picker, and see page 1, rendered in the isolated
 * engine process. Runs against the real DocumentsUI of each Android version.
 */
@RunWith(AndroidJUnit4::class)
class OpenPdfEndToEndTest {
    @get:Rule(order = 0)
    val freshInstall = FreshInstallRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun putTestFileInDownloads() {
        file = DownloadsTestFile(instrumentation)
    }

    @After
    fun removeTestFile() = file.delete()

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun picksAPdfInTheSystemPickerAndShowsPageOne() {
        val activity = composeRule.activity
        composeRule.onNodeWithText(activity.getString(HomeR.string.home_open_pdf)).performClick()

        SystemPicker(device).pick(file.name)

        val pageLabel = activity.getString(ViewerR.string.viewer_page_of, 1, SmokeDocument.PAGE_COUNT)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(pageLabel), timeoutMillis = 20_000)
        composeRule.onNodeWithText(file.name).assertExists()

        val page = composeRule.onNodeWithContentDescription(pageLabel).captureToImage().toPixelMap()
        DownloadsTestFile.assertLooksLikeSmokePage(page.width, page.height) { x, y -> page[x, y].toArgb() }

        // Back returns to the home screen, which lists the document among the recent ones.
        device.pressBack()
        composeRule.waitUntilExactlyOneExists(hasText(activity.getString(HomeR.string.home_open_pdf)), timeoutMillis = 5_000)
        composeRule.waitUntilExactlyOneExists(hasText(file.name), timeoutMillis = 5_000)
        // Leaving closed the document, so it holds no engine session or page images while home is shown.
        val viewer = ViewModelProvider(activity)[ViewerViewModel::class.java]
        composeRule.waitUntil(CLOSE_TIMEOUT_MS) { viewer.state.value == ViewerUiState.Empty }

        // The same document again, closed when it was left, opens again; the top bar's back button also returns home.
        composeRule.onNodeWithText(activity.getString(HomeR.string.home_open_pdf)).performClick()
        SystemPicker(device).pick(file.name)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(pageLabel), timeoutMillis = 20_000)
        composeRule.onNodeWithContentDescription(activity.getString(ViewerR.string.viewer_back)).performClick()
        composeRule.waitUntilExactlyOneExists(hasText(activity.getString(HomeR.string.home_open_pdf)), timeoutMillis = 5_000)
        // Listed once, however often it was opened.
        composeRule.waitUntilExactlyOneExists(hasText(file.name), timeoutMillis = 5_000)
    }

    private companion object {
        const val CLOSE_TIMEOUT_MS = 5_000L
    }
}
