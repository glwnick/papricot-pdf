// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.app.DownloadManager
import android.content.Intent
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * What a user does: tap or share a PDF in another app, here the system Files app's Downloads list, and see page 1 in
 * Papricot. The Files app sends a view intent with a content URI it grants access to, as file managers do.
 * AOSP emulators have no other PDF app, so the file opens in Papricot without a chooser.
 */
@RunWith(AndroidJUnit4::class)
class OpenFromFilesAppTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun putTestFileInDownloads() {
        file = DownloadsTestFile(instrumentation)
    }

    @After
    fun cleanUp() {
        file.delete()
        device.pressHome()
    }

    @Test
    fun tappingAPdfInTheFilesAppShowsPageOne() {
        entryInDownloads().click()
        assertShowsPageOneAndLeavesOnBack()
    }

    /** The same through the share sheet: select the file, tap Share, and choose Papricot there. */
    @Test
    fun sharingAPdfFromTheFilesAppShowsPageOne() {
        entryInDownloads().longClick()
        waitFor(By.desc("Share")).click()
        waitFor(By.text(context.getString(R.string.app_name))).click()
        assertShowsPageOneAndLeavesOnBack()
    }

    private fun entryInDownloads(): UiObject2 {
        context.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return waitFor(By.text(file.name))
    }

    private fun assertShowsPageOneAndLeavesOnBack() {
        val pageLabel = context.getString(ViewerR.string.viewer_page_of, 1, SmokeDocument.PAGE_COUNT)
        val page = waitFor(By.pkg(context.packageName).desc(pageLabel))
        checkNotNull(device.findObject(By.pkg(context.packageName).text(file.name))) { "The file name is not shown" }

        // The page is drawn once its bitmap is set; wait for the frame to settle before reading pixels.
        device.waitForIdle()
        val screenshot = checkNotNull(instrumentation.uiAutomation.takeScreenshot()).copy(Bitmap.Config.ARGB_8888, false)
        DownloadsTestFile.assertLooksLikeSmokePage(screenshot, page.visibleBounds)

        // The document came from the Files app, so back leaves Papricot and returns there.
        device.pressBack()
        val left = device.wait(Until.gone(By.pkg(context.packageName)), TIMEOUT_MS)
        check(left) { "Back did not leave the viewer of a document another app sent" }
    }

    private fun waitFor(selector: BySelector): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector), TIMEOUT_MS)) { "Nothing on screen matches $selector" }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
