// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CrashReportsViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    /** A crash log in memory, newest first, counting how often it was read. */
    private class FakeReports(vararg times: Long) : CrashReportsViewModel.Reports {
        val stored = times.map { CrashReport(it, "Report $it") }.toMutableList()
        var reads = 0

        /** Completed to let a read that has started finish. */
        var reading: CompletableDeferred<Unit>? = null

        override suspend fun all(): List<CrashReport> {
            reads++
            val read = stored.toList()
            reading?.await()
            return read
        }

        override fun delete(times: Set<Long>) {
            stored.removeAll { it.time in times }
        }
    }

    @Test
    fun theReportsAreReadEachTimeTheScreenOpens() = runTest(dispatcher) {
        val log = FakeReports(2, 1)
        val viewModel = CrashReportsViewModel(log, dispatcher)
        assertThat(viewModel.reports.value).isNull()

        viewModel.load()
        advanceUntilIdle()
        assertThat(viewModel.reports.value!!.map { it.time }).containsExactly(2L, 1L).inOrder()

        log.stored.add(0, CrashReport(3, "Report 3"))
        viewModel.load()
        advanceUntilIdle()
        assertThat(viewModel.reports.value!!.map { it.time }).containsExactly(3L, 2L, 1L).inOrder()
        assertThat(log.reads).isEqualTo(2)
    }

    @Test
    fun aDeletedReportIsHiddenAtOnceAndCanComeBack() = runTest(dispatcher) {
        val log = FakeReports(2, 1)
        val viewModel = CrashReportsViewModel(log, dispatcher)
        viewModel.load()
        advanceUntilIdle()

        viewModel.delete(setOf(2))
        advanceUntilIdle()
        assertThat(viewModel.reports.value!!.map { it.time }).containsExactly(1L)
        assertThat(log.stored.map { it.time }).containsExactly(2L, 1L)
        // Reading again while the message offers to undo it keeps it hidden.
        viewModel.load()
        advanceUntilIdle()
        assertThat(viewModel.reports.value!!.map { it.time }).containsExactly(1L)

        viewModel.undoDelete(setOf(2))
        advanceUntilIdle()
        assertThat(viewModel.reports.value!!.map { it.time }).containsExactly(2L, 1L).inOrder()
    }

    @Test
    fun aConfirmedDeletionIsFinal() = runTest(dispatcher) {
        val log = FakeReports(2, 1)
        val viewModel = CrashReportsViewModel(log, dispatcher)
        viewModel.load()
        advanceUntilIdle()

        viewModel.delete(setOf(2, 1))
        viewModel.confirmDelete(setOf(2, 1))
        advanceUntilIdle()

        assertThat(log.stored).isEmpty()
        assertThat(viewModel.reports.value).isEmpty()
        viewModel.undoDelete(setOf(2, 1))
        advanceUntilIdle()
        assertThat(viewModel.reports.value).isEmpty()
    }

    @Test
    fun aReadThatStartedBeforeADeletionDoesNotBringTheReportBack() = runTest(dispatcher) {
        val log = FakeReports(2, 1)
        val viewModel = CrashReportsViewModel(log, dispatcher)
        viewModel.load()
        advanceUntilIdle()
        viewModel.delete(setOf(2))

        // The screen opens again and reads, slowly; meanwhile the message goes and the deletion becomes final.
        val reading = CompletableDeferred<Unit>()
        log.reading = reading
        viewModel.load()
        runCurrent()
        viewModel.confirmDelete(setOf(2))
        runCurrent()
        reading.complete(Unit)
        advanceUntilIdle()

        assertThat(log.stored.map { it.time }).containsExactly(1L)
        assertThat(viewModel.reports.value!!.map { it.time }).containsExactly(1L)
    }

    @Test
    fun theLastDeletionCanBeUndoneUntilItIsFinal() = runTest(dispatcher) {
        val viewModel = CrashReportsViewModel(FakeReports(3, 2, 1), dispatcher)
        assertThat(viewModel.undoable).isEmpty()

        viewModel.delete(setOf(3))
        assertThat(viewModel.undoable).containsExactly(3L)
        viewModel.undoDelete(setOf(3))
        assertThat(viewModel.undoable).isEmpty()

        viewModel.delete(setOf(2))
        viewModel.delete(setOf(1))
        // An older deletion made final leaves the newer one to undo.
        viewModel.confirmDelete(setOf(2))
        assertThat(viewModel.undoable).containsExactly(1L)
        viewModel.confirmDelete(setOf(1))
        assertThat(viewModel.undoable).isEmpty()
    }

    @Test
    fun aReportsScreenShownFirstReadsOnce() = runTest(dispatcher) {
        val log = FakeReports(1)
        val viewModel = CrashReportsViewModel(log, dispatcher)
        viewModel.loadIfUnread()
        advanceUntilIdle()
        viewModel.loadIfUnread()
        advanceUntilIdle()

        assertThat(viewModel.reports.value!!.map { it.time }).containsExactly(1L)
        assertThat(log.reads).isEqualTo(1)
    }

    @Test
    fun theSummaryIsTheErrorWithoutItsPackage() {
        val report = CrashReport(
            1,
            "Papricot PDF 0.0.1 (1)\nAndroid 17 (API 37), Pixel\nTime: 2026-12-08T14:50:40+02:00\n\nThread: main\n\n" +
                "java.lang.IllegalStateException: The page is gone\n\tat eu.gn33.papricot.Viewer.draw(Viewer.kt:12)\n" +
                "Caused by: java.io.IOException: Broken pipe\n",
        )
        assertThat(report.summary).isEqualTo("IllegalStateException: The page is gone")
        // A process end Android recorded, such as the engine's native crash.
        assertThat(CrashReport(1, "Papricot PDF 0.0.1 (1)\n\nProcess: eu.gn33.papricot:engine\nNative crash: signal 11\n").summary)
            .isEqualTo("Native crash: signal 11")
    }
}
