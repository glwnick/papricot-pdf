// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertWithMessage
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import eu.gn33.papricot.core.ui.R as UiR
import eu.gn33.papricot.feature.home.R as HomeR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/** Some devices have no file picker (removed by the maker, or turned off by an administrator): the app says so. */
@RunWith(AndroidJUnit4::class)
class MissingPickerTest {
    @get:Rule
    val freshInstall = FreshInstallRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val request = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(PDF)
    private var pickers = emptyList<String>()

    @Before
    fun turnThePickerOff() {
        // Also one that a run that crashed left turned off, so that it comes back on.
        val all = PackageManager.MATCH_DISABLED_COMPONENTS
        pickers = context.packageManager.queryIntentActivities(request, all).map { it.activityInfo.packageName }.distinct()
        assertWithMessage("pickers to turn off").that(pickers).isNotEmpty()
        pickers.forEach { device.executeShellCommand("pm disable-user --user 0 $it") }
        assertWithMessage("pickers left").that(context.packageManager.queryIntentActivities(request, 0)).isEmpty()
    }

    @After
    fun turnThePickerOn() = pickers.forEach { device.executeShellCommand("pm enable --user 0 $it") }

    @Test
    fun homeSaysThatFilesCannotBeChosen() {
        ActivityScenario.launch(MainActivity::class.java).use { assertSaid(By.text(context.getString(HomeR.string.home_open_pdf))) }
    }

    @Test
    fun theViewerSaysThatFilesCannotBeChosen() {
        val file = File(context.cacheDir, "not-a.pdf").apply { writeText("not a PDF") }
        val view = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(file), PDF).setClass(context, MainActivity::class.java)
        ActivityScenario.launch<MainActivity>(view).use { assertSaid(By.text(context.getString(ViewerR.string.viewer_open_another))) }
    }

    private fun assertSaid(openButton: BySelector) {
        assertWithMessage("$openButton shown").that(device.wait(Until.hasObject(openButton), TIMEOUT_MS)).isTrue()
        device.findObject(openButton).click()
        val message = By.text(context.getString(UiR.string.ui_no_picker))
        assertWithMessage("$message shown").that(device.wait(Until.hasObject(message), TIMEOUT_MS)).isTrue()
    }

    private companion object {
        const val PDF = "application/pdf"
        const val TIMEOUT_MS = 20_000L
    }
}
