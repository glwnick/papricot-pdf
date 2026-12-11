// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import eu.gn33.papricot.feature.home.R as HomeR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * Behind 3-button navigation, the viewer draws the same surface as its top bar while its bars are shown, in place of
 * the translucent scrim Android draws over the page there; elsewhere the scrim stays (docs/design.md section 2).
 */
@RunWith(AndroidJUnit4::class)
class NavigationBarEndToEndTest {
    @get:Rule(order = 0)
    val freshInstall = FreshInstallRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @Before
    fun putTestFileInDownloads() {
        file = DownloadsTestFile(instrumentation)
    }

    @After
    fun removeTestFile() = file.delete()

    @Test
    fun theViewersNavigationBarHasItsTopBarsColorAndHomeKeepsTheScrim() {
        val activity = composeRule.activity
        val bars = checkNotNull(ViewCompat.getRootWindowInsets(activity.window.decorView)) { "No window insets" }
        val buttons = bars.getInsets(WindowInsetsCompat.Type.tappableElement()).bottom
        assumeTrue("Only 3-button navigation at the bottom has a scrim", buttons > 0)
        val statusBar = bars.getInsets(WindowInsetsCompat.Type.statusBars()).top

        composeRule.onNodeWithText(activity.getString(HomeR.string.home_open_pdf)).performClick()
        SystemPicker(device).pick(file.name)
        val pageLabel = activity.getString(ViewerR.string.viewer_page_of, 1, SmokeDocument.PAGE_COUNT)
        composeRule.waitUntilExactlyOneExists(hasContentDescription(pageLabel), timeoutMillis = 20_000)

        // Halfway across, where neither the clock nor the status icons are, the status bar shows the top bar.
        val (navigationBar, topBar) = pixelsOnceSettled { screen ->
            screen.getPixel(screen.width / EDGE_PART, screen.height - buttons / 2) to screen.getPixel(screen.width / 2, statusBar / 2)
        }
        assertWithMessage("navigation bar %s, top bar %s", hex(navigationBar), hex(topBar)).that(near(navigationBar, topBar)).isTrue()

        device.pressBack()
        composeRule.waitUntilExactlyOneExists(hasText(activity.getString(HomeR.string.home_open_pdf)), timeoutMillis = 5_000)
        // Home's plain background, just above the navigation bar, and the navigation bar, under Android's scrim.
        val (background, homeBar) = pixelsOnceSettled { screen ->
            screen.getPixel(screen.width / EDGE_PART, screen.height - buttons - ABOVE_PX) to
                screen.getPixel(screen.width / EDGE_PART, screen.height - buttons / 2)
        }
        assertWithMessage("navigation bar %s over background %s", hex(homeBar), hex(background)).that(homeBar).isNotEqualTo(background)
    }

    /**
     * The two pixels [read] picks, once two screenshots in a row agree on them: the bars and the navigation between
     * screens animate for a moment (docs/design.md section 6).
     */
    private fun pixelsOnceSettled(read: (Bitmap) -> Pair<Int, Int>): Pair<Int, Int> {
        var last: Pair<Int, Int>? = null
        val deadline = System.currentTimeMillis() + SETTLE_TIMEOUT_MS
        while (true) {
            device.waitForIdle()
            val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot()).copy(Bitmap.Config.ARGB_8888, false)
            val pixels = try {
                read(screen)
            } finally {
                screen.recycle()
            }
            if (pixels == last || System.currentTimeMillis() > deadline) return pixels
            last = pixels
        }
    }

    private fun near(a: Int, b: Int): Boolean = abs(Color.red(a) - Color.red(b)) <= TOLERANCE &&
        abs(Color.green(a) - Color.green(b)) <= TOLERANCE &&
        abs(Color.blue(a) - Color.blue(b)) <= TOLERANCE

    private fun hex(color: Int) = "#%06X".format(color and 0xFFFFFF)

    private companion object {
        /** A thirtieth of the width from the start edge: clear of the navigation buttons. */
        const val EDGE_PART = 30
        const val ABOVE_PX = 4
        const val SETTLE_TIMEOUT_MS = 5_000L
        const val TOLERANCE = 2
    }
}
