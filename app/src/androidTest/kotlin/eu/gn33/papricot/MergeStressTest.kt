// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.StressDocuments
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import eu.gn33.papricot.core.ui.R as UiR
import eu.gn33.papricot.feature.organize.R as OrganizeR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * Fifty files of 5,000 pages in all, merged in the real app with the real engine (docs/adr/0070-merging.md): neither process runs
 * out of memory, and a merge that is cancelled leaves nothing behind.
 */
@RunWith(AndroidJUnit4::class)
class MergeStressTest {
    @get:Rule
    val freshInstall = FreshInstallRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val probe = StressProbe(instrumentation)
    private val folder = File(context.cacheDir, "to-merge")
    private val name = "stress-${System.currentTimeMillis()}.pdf"
    private val merged = "$DOWNLOADS/$name"

    @Before
    fun writeTheFiles() {
        assertThat(folder.mkdirs()).isTrue()
        repeat(FILES) { StressDocuments.text(File(folder, "part-${it + 1}.pdf"), PAGES_EACH) }
    }

    @After
    fun deleteTheFiles() {
        assertThat(folder.deleteRecursively()).isTrue()
        device.executeShellCommand("rm -f $merged")
    }

    private fun find(selector: BySelector): UiObject2 {
        val found = device.wait(Until.findObject(selector), TIMEOUT_MS)
        return checkNotNull(found) { "Not shown: $selector" }
    }

    private fun merge() {
        find(By.text(context.getString(OrganizeR.string.merge_action))).click()
        SystemPicker(device).create(name)
    }

    @Test
    fun fiftyFilesAndFiveThousandPagesBecomeOneDocument() {
        val uris = List(FILES) { Uri.fromFile(File(folder, "part-${it + 1}.pdf")) }
        val request = Intent(Intent.ACTION_SEND_MULTIPLE).setType("application/pdf")
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris)).setClass(context, MainActivity::class.java)
        ActivityScenario.launch<MainActivity>(request).use {
            // Once all are read.
            val pages = context.resources.getQuantityString(OrganizeR.plurals.merge_pages, FILES * PAGES_EACH, FILES * PAGES_EACH)
            find(By.textContains(pages))
            val engine = probe.enginePid()
            val heapBefore = probe.usedHeap()

            // Progress never lets the screen be idle, and would be over by the time the search for the button gave up on that.
            val idle = Configurator.getInstance().waitForIdleTimeout
            Configurator.getInstance().waitForIdleTimeout = 0
            merge()
            find(By.text(context.getString(UiR.string.ui_cancel))).click()
            Configurator.getInstance().waitForIdleTimeout = idle
            assertThat(device.wait(Until.gone(By.text(context.getString(UiR.string.ui_cancel))), TIMEOUT_MS)).isTrue()
            assertWithMessage("The file that was to be").that(device.executeShellCommand("ls $DOWNLOADS").lines()).doesNotContain(name)
            assertThat(File(context.noBackupFilesDir, "saving").list().orEmpty()).isEmpty()

            val start = SystemClock.elapsedRealtime()
            merge()
            find(By.desc(context.getString(ViewerR.string.viewer_page_of, 1, FILES * PAGES_EACH)))
            probe.report("merged and opened after ms, with the picker", SystemClock.elapsedRealtime() - start)
            probe.report("engine PSS kB", probe.pss(engine))
            assertWithMessage("engine process").that(probe.enginePid()).isEqualTo(engine)
            assertWithMessage("Java heap growth, bytes").that(probe.usedHeap() - heapBefore).isAtMost(MAX_HEAP_GROWTH)
            assertThat(File(context.noBackupFilesDir, "saving").list().orEmpty()).isEmpty()
        }
    }

    private companion object {
        const val FILES = 50
        const val PAGES_EACH = 100
        const val DOWNLOADS = "/storage/emulated/0/Download"
        const val TIMEOUT_MS = 60_000L
        const val MAX_HEAP_GROWTH = 64L * 1024 * 1024
    }
}
