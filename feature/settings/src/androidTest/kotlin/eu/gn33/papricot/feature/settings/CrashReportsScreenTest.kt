// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import android.app.Instrumentation
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList

/** The crash reports and one report: the empty state, deleting with undo, and sharing only through Android's share sheet. */
@RunWith(AndroidJUnit4::class)
class CrashReportsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /** A crash log in memory; the screens read and delete it on another thread. */
    private class FakeReports(vararg reports: CrashReport) : CrashReportsViewModel.Reports {
        val stored = CopyOnWriteArrayList(reports.toList())

        override suspend fun all(): List<CrashReport> = stored.toList()

        override fun delete(times: Set<Long>) {
            stored.removeAll { it.time in times }
        }
    }

    private fun text(id: Int) = context.getString(id)

    @Test
    fun withNoReportsTheScreenSaysWhatItIsFor() {
        val viewModel = CrashReportsViewModel(FakeReports(), Dispatchers.IO)
        composeRule.setContent { PapricotTheme { CrashReportsScreen(viewModel, {}, {}, emptyFlow()) } }

        composeRule.onNodeWithText(text(R.string.crash_empty_title)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.crash_empty_message)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.crash_delete_all)).assertDoesNotExist()
    }

    @Test
    fun eachReportShowsItsErrorAndOpens() {
        val opened = mutableListOf<Long>()
        val viewModel = CrashReportsViewModel(FakeReports(REPORT), Dispatchers.IO)
        composeRule.setContent { PapricotTheme { CrashReportsScreen(viewModel, {}, { opened += it }, emptyFlow()) } }

        composeRule.waitUntil { viewModel.reports.value != null }
        composeRule.onNodeWithText(text(R.string.crash_explanation)).assertIsDisplayed()
        composeRule.onNodeWithText("IllegalStateException: The page is gone").assertIsDisplayed().performClick()

        assertThat(opened).containsExactly(REPORT.time)
    }

    @Test
    fun deletingAllCanBeUndoneUntilTheMessageGoes() {
        val log = FakeReports(REPORT, OLDER)
        val viewModel = CrashReportsViewModel(log, Dispatchers.IO)
        composeRule.setContent { PapricotTheme { CrashReportsScreen(viewModel, {}, {}, emptyFlow()) } }
        composeRule.waitUntil { viewModel.reports.value?.size == 2 }

        composeRule.onNodeWithText(text(R.string.crash_delete_all)).performClick()
        composeRule.onNodeWithText(text(R.string.crash_empty_title)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.crash_undo)).performClick()
        composeRule.onNodeWithText("IllegalStateException: The page is gone").assertIsDisplayed()
        assertThat(log.stored).hasSize(2)

        composeRule.onNodeWithText(text(R.string.crash_delete_all)).performClick()
        composeRule.onNodeWithText(context.resources.getQuantityString(R.plurals.crash_deleted_all, 2, 2)).assertIsDisplayed()
        // Once the message times out, the deletion is final.
        composeRule.mainClock.advanceTimeBy(SNACKBAR_LONG_MS)
        composeRule.waitUntil(TIMEOUT_MS) { log.stored.isEmpty() }
        composeRule.onNodeWithText(text(R.string.crash_empty_title)).assertIsDisplayed()
    }

    @Test
    fun aReportDeletedFromItsOwnScreenIsOfferedBack() {
        val log = FakeReports(REPORT)
        val viewModel = CrashReportsViewModel(log, Dispatchers.IO)
        val deleted = MutableSharedFlow<Long>(extraBufferCapacity = 1)
        composeRule.setContent { PapricotTheme { CrashReportsScreen(viewModel, {}, {}, deleted) } }
        composeRule.waitUntil { viewModel.reports.value?.size == 1 }

        assertThat(deleted.tryEmit(REPORT.time)).isTrue()

        composeRule.onNodeWithText(text(R.string.crash_deleted)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.crash_undo)).performClick()
        composeRule.onNodeWithText("IllegalStateException: The page is gone").assertIsDisplayed()
        assertThat(log.stored).hasSize(1)
    }

    @Test
    fun aReportShownFirstReadsTheReportsItself() {
        // As when Android stopped the app on a report and brings it back: the list never showed, so nothing read them.
        val viewModel = CrashReportsViewModel(FakeReports(REPORT), Dispatchers.IO)
        composeRule.setContent { PapricotTheme { CrashReportScreen(viewModel, REPORT.time, {}, {}) } }

        composeRule.waitUntil(TIMEOUT_MS) { viewModel.reports.value != null }
        composeRule.onNodeWithText("Thread: main", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.crash_share)).assertIsDisplayed()
    }

    @Test
    fun aReportIsSharedOnlyThroughTheShareSheetAsText() {
        val viewModel = CrashReportsViewModel(FakeReports(REPORT), Dispatchers.IO)
        var deleteAsked = false
        composeRule.setContent { PapricotTheme { CrashReportScreen(viewModel, REPORT.time, {}, { deleteAsked = true }) } }
        composeRule.waitUntil(TIMEOUT_MS) { viewModel.reports.value != null }
        composeRule.onNodeWithText("Thread: main", substring = true).assertIsDisplayed()
        // Stops the share sheet from opening, and keeps what was asked of it.
        val started = CopyOnWriteArrayList<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult {
                started += intent
                return Instrumentation.ActivityResult(0, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            composeRule.onNodeWithText(text(R.string.crash_share)).performClick()
            composeRule.waitUntil(TIMEOUT_MS) { started.isNotEmpty() }
        } finally {
            instrumentation.removeMonitor(monitor)
        }
        val chooser = started.single()
        assertThat(chooser.action).isEqualTo(Intent.ACTION_CHOOSER)
        val send = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
        assertThat(send.action).isEqualTo(Intent.ACTION_SEND)
        assertThat(send.type).isEqualTo("text/plain")
        assertThat(send.getStringExtra(Intent.EXTRA_TEXT)).isEqualTo(REPORT.text)
        // Text only: no file, and no access to one.
        assertThat(send.extras!!.keySet()).containsExactly(Intent.EXTRA_TEXT, Intent.EXTRA_SUBJECT)
        assertThat(send.data).isNull()
        assertThat(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION).isEqualTo(0)
        composeRule.onNodeWithText(text(R.string.crash_delete)).performClick()

        assertThat(deleteAsked).isTrue()
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
        const val SNACKBAR_LONG_MS = 10_000L

        val REPORT = CrashReport(
            1_796_734_240_967,
            "Papricot PDF 0.0.1 (1)\nAndroid 17 (API 37), Pixel\nTime: 2026-12-08T14:50:40+02:00\n\nThread: main\n\n" +
                "java.lang.IllegalStateException: The page is gone\n\tat eu.gn33.papricot.Viewer.draw(Viewer.kt:12)\n",
        )
        val OLDER = CrashReport(1_796_000_000_000, "Papricot PDF 0.0.1 (1)\n\nProcess: eu.gn33.papricot:engine\nNative crash (signal 11)\n")
    }
}
