// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.graphics.Color
import android.view.WindowManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.storage.PapricotDatabase
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import eu.gn33.papricot.core.ui.R as UiR
import eu.gn33.papricot.feature.home.R as HomeR
import eu.gn33.papricot.feature.settings.R as SettingsR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * The privacy controls in the real app (docs/adr/0031-privacy-controls.md, PLAN.md section 4.1): incognito, turned on
 * from home, shows in the bars and leaves nothing behind of a document read, in the database or in any file; hiding
 * from screenshots keeps the app out of them.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PrivacyEndToEndTest {
    @get:Rule(order = 0)
    val freshInstall = FreshInstallRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun putTestFileInDownloads() {
        file = DownloadsTestFile(instrumentation)
    }

    @After
    fun removeTestFile() = file.delete()

    @Test
    fun incognitoLeavesNothingInTheDatabaseOrInFiles() {
        waitForHome()
        click(string(HomeR.string.home_more_options))
        click(string(HomeR.string.home_incognito))
        val indicator = hasContentDescription(string(UiR.string.ui_incognito_on))
        composeRule.waitUntilExactlyOneExists(indicator, TIMEOUT_MS)
        val before = storedFiles()

        click(string(HomeR.string.home_open_pdf))
        SystemPicker(device).pick(file.name)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(firstPage), OPEN_TIMEOUT_MS)
        composeRule.waitUntilExactlyOneExists(indicator, TIMEOUT_MS)
        // A bookmark is not kept, and the reader is told why.
        click(string(ViewerR.string.viewer_bookmark_add))
        composeRule.waitUntilExactlyOneExists(hasText(string(ViewerR.string.viewer_bookmarks_incognito)), TIMEOUT_MS)
        device.pressBack()
        waitForHome()
        composeRule.waitForIdle()

        assertWithMessage("Recent files").that(rows("recent_documents")).isEqualTo(0)
        assertWithMessage("Bookmarks").that(rows("bookmarks")).isEqualTo(0)
        assertWithMessage("Files the app keeps").that(storedFiles()).isEqualTo(before)
        assertThat(context.contentResolver.persistedUriPermissions).isEmpty()
        assertThat(composeRule.onAllNodes(hasText(file.name)).fetchSemanticsNodes()).isEmpty()

        // The indicator says what incognito does, and turns it off.
        click(string(UiR.string.ui_incognito_on))
        composeRule.waitUntilExactlyOneExists(hasText(string(UiR.string.ui_incognito_explained)), TIMEOUT_MS)
        click(string(UiR.string.ui_incognito_turn_off))
        composeRule.waitUntilDoesNotExist(indicator, TIMEOUT_MS)
    }

    @Test
    fun hidingFromScreenshotsKeepsTheAppOutOfThem() {
        waitForHome()
        click(string(HomeR.string.home_more_options))
        click(string(HomeR.string.home_settings))
        assertThat(isSecure()).isFalse()
        assertWithMessage("The settings in the light theme, in a screenshot").that(screenshotShowsTheApp()).isTrue()

        toggle(string(SettingsR.string.settings_hide_screenshots))
        composeRule.waitUntil(TIMEOUT_MS) { isSecure() }
        assertWithMessage("A screenshot of the hidden app").that(screenshotShowsTheApp()).isFalse()

        toggle(string(SettingsR.string.settings_hide_screenshots))
        composeRule.waitUntil(TIMEOUT_MS) { !isSecure() }
        assertThat(screenshotShowsTheApp()).isTrue()
    }

    private fun string(id: Int, vararg args: Any) = composeRule.activity.getString(id, *args)

    private val firstPage get() = string(ViewerR.string.viewer_page_of, 1, SmokeDocument.PAGE_COUNT)

    private fun waitForHome() = composeRule.waitUntilExactlyOneExists(hasText(string(HomeR.string.home_open_pdf)), TIMEOUT_MS)

    private fun click(label: String) {
        val node = hasContentDescription(label) or hasText(label)
        composeRule.waitUntilExactlyOneExists(node, TIMEOUT_MS)
        composeRule.onNode(node).performSemanticsAction(SemanticsActions.OnClick)
    }

    /** Taps the settings row titled [title], scrolled into view: the list composes only the rows in view. */
    private fun toggle(title: String) {
        val row = hasText(title, substring = false)
        composeRule.waitUntilExactlyOneExists(hasScrollToNodeAction(), TIMEOUT_MS)
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(row)
        composeRule.onNode(row).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun isSecure(): Boolean = composeRule.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0

    /**
     * Whether a screenshot, as Android takes them, shows the light settings halfway down the screen. Of a hidden app,
     * Android 10 and newer take a black one, and Android 9 none at all.
     */
    private fun screenshotShowsTheApp(): Boolean {
        composeRule.waitForIdle()
        device.waitForIdle()
        val screen = instrumentation.uiAutomation.takeScreenshot() ?: return false
        val pixel = screen.getPixel(screen.width - EDGE_PX, screen.height / 2)
        screen.recycle()
        return Color.luminance(pixel) >= DARK_LUMINANCE
    }

    /** The rows of [table] in the app's database. */
    private fun rows(table: String): Int {
        val database = PapricotDatabase.create(context)
        try {
            database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
                cursor.moveToFirst()
                return cursor.getInt(0)
            }
        } finally {
            database.close()
        }
    }

    /**
     * Every file in the app's private storage with its size, but the database, whose rows are counted instead (SQLite
     * writes its files as it reads), compiled code, and the note AndroidX's profile installer leaves a few seconds after
     * the app first starts, which says only that the app's own Baseline Profile was installed.
     */
    private fun storedFiles(): Map<String, Long> {
        val root = context.dataDir
        return root.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(root).path }
            .filterNot { it.startsWith("databases${File.separator}") || it.startsWith("code_cache") || it == PROFILE_INSTALLED }
            .associateWith { File(root, it).length() }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val OPEN_TIMEOUT_MS = 20_000L
        const val DARK_LUMINANCE = 0.2f
        const val EDGE_PX = 4
        val PROFILE_INSTALLED = "files${File.separator}profileInstalled"
    }
}
