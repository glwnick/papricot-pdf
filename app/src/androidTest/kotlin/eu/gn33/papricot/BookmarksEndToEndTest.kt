// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.feature.viewer.BOOKMARKS_TAG
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.feature.home.R as HomeR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * What a user does with bookmarks (ADR 0026): bookmark the page of a document opened from the system picker, leave it,
 * open it again from the recent files, and find the bookmark in the panel; removed from the recent files, the document
 * has none.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class BookmarksEndToEndTest {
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

    private fun string(id: Int, vararg args: Any) = composeRule.activity.getString(id, *args)

    private fun click(label: String) {
        val node = hasContentDescription(label) or hasText(label)
        composeRule.waitUntilExactlyOneExists(node, TIMEOUT_MS)
        composeRule.onNode(node).performSemanticsAction(SemanticsActions.OnClick)
    }

    private val firstPage get() = string(ViewerR.string.viewer_page_of, 1, SmokeDocument.PAGE_COUNT)

    private fun waitForHome() = composeRule.waitUntilExactlyOneExists(hasText(string(HomeR.string.home_open_pdf)), TIMEOUT_MS)

    private fun openPanel() {
        click(string(ViewerR.string.viewer_more_options))
        click(string(ViewerR.string.viewer_bookmarks))
    }

    @Test
    fun aBookmarkIsThereWhenTheDocumentOpensAgainAndGoesWithItsRecentEntry() {
        composeRule.onNodeWithText(string(HomeR.string.home_open_pdf)).performClick()
        SystemPicker(device).pick(file.name)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(firstPage), OPEN_TIMEOUT_MS)

        click(string(ViewerR.string.viewer_bookmark_add))
        composeRule.waitUntilExactlyOneExists(hasContentDescription(string(ViewerR.string.viewer_bookmark_remove)), TIMEOUT_MS)
        device.pressBack()
        waitForHome()

        // Opened again from the recent files, it still has its bookmark.
        click(file.name)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(firstPage), OPEN_TIMEOUT_MS)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(string(ViewerR.string.viewer_bookmark_remove)), TIMEOUT_MS)
        openPanel()
        composeRule.waitUntilExactlyOneExists(hasText(firstPage) and hasAnyAncestor(hasTestTag(BOOKMARKS_TAG)), TIMEOUT_MS)
        device.pressBack()
        composeRule.waitUntilDoesNotExist(hasTestTag(BOOKMARKS_TAG), TIMEOUT_MS)
        device.pressBack()
        waitForHome()

        // Removed from the recent files for good, the document opens again without bookmarks.
        click(string(HomeR.string.home_document_options, file.name))
        click(string(HomeR.string.home_remove_recent))
        composeRule.waitUntilDoesNotExist(hasText(file.name), TIMEOUT_MS)
        // The removal is final once its message is gone.
        composeRule.waitUntilDoesNotExist(hasText(string(HomeR.string.home_removed, file.name)), MESSAGE_TIMEOUT_MS)
        composeRule.onNodeWithText(string(HomeR.string.home_open_pdf)).performClick()
        SystemPicker(device).pick(file.name)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(firstPage), OPEN_TIMEOUT_MS)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(string(ViewerR.string.viewer_bookmark_add)), TIMEOUT_MS)
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val OPEN_TIMEOUT_MS = 20_000L

        /** A long message stays 10 seconds, longer while an accessibility service is on. */
        const val MESSAGE_TIMEOUT_MS = 30_000L
    }
}
