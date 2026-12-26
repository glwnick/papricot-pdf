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
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.copyAssetToFile
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.feature.home.R as HomeR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/** The requests of other apps the app answers, beyond the ones [OpenFromFilesAppTest] makes as a user. */
@RunWith(AndroidJUnit4::class)
class SentDocumentsTest {
    @get:Rule
    val freshInstall = FreshInstallRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    @Test
    fun otherAppsFindTheAppForPdfsAndToMakeThemOfPictures() {
        val content = Uri.parse("content://documents.example/1")
        val requests = listOf(
            Intent(Intent.ACTION_VIEW).setDataAndType(content, PDF),
            Intent(Intent.ACTION_EDIT).setDataAndType(content, PDF),
            Intent(Intent.ACTION_SEND).setType(PDF).putExtra(Intent.EXTRA_STREAM, content),
        )
        for (request in requests) {
            assertWithMessage("$request").that(isAnswered(request)).isTrue()
            // A picture is not opened, but becomes a PDF if it is shared (docs/adr/0071-pictures-to-pdf.md).
            val image = Intent(request).apply { if (data != null) setDataAndType(data, "image/png") else type = "image/png" }
            assertWithMessage("$image").that(isAnswered(image)).isEqualTo(request.action == Intent.ACTION_SEND)
            val text = Intent(request).apply { if (data != null) setDataAndType(data, "text/plain") else type = "text/plain" }
            assertWithMessage("$text").that(isAnswered(text)).isFalse()
        }
        // Web pages must not be able to open the app (a link is a view request that is browsable).
        assertThat(isAnswered(Intent(requests.first()).addCategory(Intent.CATEGORY_BROWSABLE))).isFalse()
    }

    @Test
    fun otherAppsFindTheAppForSeveralPdfsAndPictures() {
        val several = Intent(Intent.ACTION_SEND_MULTIPLE)
        // What Android makes of files of both kinds is "*/*".
        for (type in listOf(PDF, "image/jpeg", "image/*", "*/*")) assertWithMessage(type).that(isAnswered(several.setType(type))).isTrue()
        assertThat(isAnswered(several.setType("text/plain"))).isFalse()
    }

    /** As some apps send even one file. */
    @Test
    fun onePdfSentAsSeveralFilesOpens() {
        val file = instrumentation.context.copyAssetToFile(SmokeDocument.ASSET, context.cacheDir)
        val request = Intent(Intent.ACTION_SEND_MULTIPLE).setType(PDF)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(Uri.fromFile(file))).toTheApp()
        ActivityScenario.launch<MainActivity>(request).use {
            assertShown(By.desc(context.getString(ViewerR.string.viewer_page_of, 1, SmokeDocument.PAGE_COUNT)))
        }
    }

    @Test
    fun aDocumentSentToBeEditedOpens() {
        val file = instrumentation.context.copyAssetToFile(SmokeDocument.ASSET, context.cacheDir)
        val request = Intent(Intent.ACTION_EDIT).setDataAndType(Uri.fromFile(file), PDF).toTheApp()
        ActivityScenario.launch<MainActivity>(request).use {
            assertShown(By.desc(context.getString(ViewerR.string.viewer_page_of, 1, SmokeDocument.PAGE_COUNT)))
        }
    }

    /** Whatever another app puts in a share, the app must not stop; with no file in it, there is home. */
    @Test
    fun aShareWithoutAFileShowsHome() {
        val shares = listOf(
            Intent(Intent.ACTION_SEND).setType(PDF),
            Intent(Intent.ACTION_SEND).setType(PDF).putExtra(Intent.EXTRA_STREAM, "not a URI"),
            Intent(Intent.ACTION_SEND_MULTIPLE).setType(PDF),
            Intent(Intent.ACTION_SEND_MULTIPLE).setType(PDF).putExtra(Intent.EXTRA_STREAM, "not a list"),
            Intent(Intent.ACTION_SEND_MULTIPLE).setType(PDF).putStringArrayListExtra(Intent.EXTRA_STREAM, arrayListOf("not a URI")),
        )
        for (share in shares) {
            ActivityScenario.launch<MainActivity>(share.toTheApp()).use {
                assertShown(By.text(context.getString(HomeR.string.home_open_pdf)))
            }
        }
    }

    private fun Intent.toTheApp() = setClass(context, MainActivity::class.java)

    private fun isAnswered(request: Intent): Boolean {
        val toTheApp = Intent(request).setPackage(context.packageName)
        return context.packageManager.queryIntentActivities(toTheApp, PackageManager.MATCH_DEFAULT_ONLY).isNotEmpty()
    }

    private fun assertShown(selector: BySelector) =
        assertWithMessage("$selector shown").that(device.wait(Until.hasObject(selector), TIMEOUT_MS)).isTrue()

    private companion object {
        const val PDF = "application/pdf"
        const val TIMEOUT_MS = 20_000L
    }
}
