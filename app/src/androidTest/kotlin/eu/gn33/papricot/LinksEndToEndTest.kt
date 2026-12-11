// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.app.Activity
import android.app.Instrumentation.ActivityMonitor
import android.app.Instrumentation.ActivityResult
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.engine.ContentsDocument
import eu.gn33.papricot.core.testing.engine.copyAssetToFile
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.core.ui.R as UiR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/** The links and the table of contents of a real file, read by the real engine. */
@RunWith(AndroidJUnit4::class)
class LinksEndToEndTest {
    @get:Rule
    val freshInstall = FreshInstallRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    /** Counts the requests to open a web address, and answers them instead of a browser. */
    private val browser = ActivityMonitor(
        IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addDataScheme("https")
        },
        ActivityResult(Activity.RESULT_OK, null),
        true,
    )

    @Before
    fun standInForTheBrowser() = instrumentation.addMonitor(browser)

    @After
    fun removeTheStandIn() = instrumentation.removeMonitor(browser)

    @Test
    fun aLinkLeadsToItsPageAndBack() = withDocument {
        tap(By.desc(context.getString(ViewerR.string.viewer_link_to_page, "3")))
        waitFor(page(3))
        tap(By.text(context.getString(ViewerR.string.viewer_back_to_page, "1")))
        waitFor(page(1))
    }

    @Test
    fun anEntryOfTheTableOfContentsLeadsToItsSection() = withDocument {
        tap(By.desc(context.getString(ViewerR.string.viewer_more_options)))
        tap(By.text(context.getString(ViewerR.string.viewer_outline)))
        tap(By.text("2.1 Details"))
        waitFor(page(4))
    }

    @Test
    fun aWebAddressOpensOnlyAfterItWasConfirmed() = withDocument {
        val link = By.desc(context.getString(ViewerR.string.viewer_link_to_address, ContentsDocument.WEB_ADDRESS))
        tap(link)
        waitFor(By.text(ContentsDocument.WEB_ADDRESS))
        tap(By.text(context.getString(UiR.string.ui_cancel)))
        tap(link)
        waitFor(By.text(ContentsDocument.WEB_ADDRESS))
        assertThat(browser.hits).isEqualTo(0)
        tap(By.text(context.getString(UiR.string.ui_link_open)))
        device.wait({ browser.hits > 0 }, TIMEOUT_MS)
        assertThat(browser.hits).isEqualTo(1)
    }

    private fun withDocument(block: () -> Unit) {
        val file = instrumentation.context.copyAssetToFile(ContentsDocument.ASSET, context.cacheDir)
        val request = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(file), "application/pdf")
        ActivityScenario.launch<MainActivity>(request.setClass(context, MainActivity::class.java)).use {
            waitFor(page(1))
            block()
        }
    }

    private fun page(number: Int): BySelector = By.desc(
        context.getString(ViewerR.string.viewer_page_of, number, ContentsDocument.PAGE_COUNT)
    )

    private fun tap(selector: BySelector) = waitFor(selector).click()

    private fun waitFor(selector: BySelector) = device.wait(Until.findObject(selector), TIMEOUT_MS).also {
        assertWithMessage("$selector shown").that(it).isNotNull()
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L
    }
}
