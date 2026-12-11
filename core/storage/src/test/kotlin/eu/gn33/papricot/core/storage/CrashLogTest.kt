// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class CrashLogTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private val folder: File get() = File(temporary.root, "crashes")

    private fun log() = CrashLog(folder) { time, later -> "Papricot 1.0 at $time" + if (later) " later" else "" }

    @Test
    fun anUncaughtErrorIsWrittenWithItsThreadAndStackTrace() {
        val error = IllegalStateException("Something broke")
        assertThat(log().recordUncaught(Thread.currentThread(), error, time = 1_000)).isTrue()

        val report = log().reports().single()
        assertThat(report.time).isEqualTo(1_000)
        assertThat(report.text).startsWith("Papricot 1.0 at 1000\nThread: ${Thread.currentThread().name}\n")
        assertThat(report.text).contains("java.lang.IllegalStateException: Something broke")
        assertThat(report.text).contains("at ${CrashLogTest::class.java.name}.")
    }

    @Test
    fun reportsComeNewestFirstAndOnlyTheNewestAreKept() {
        val log = log()
        for (time in 1L..CrashLog.KEPT + 3) log.recordExit(time, "End $time")

        val reports = log.reports()
        assertThat(reports.map { it.time }).isEqualTo((CrashLog.KEPT + 3L downTo 4L).toList())
        assertThat(folder.listFiles()!!.filter { it.name.startsWith("crash-") }).hasSize(CrashLog.KEPT)
    }

    @Test
    fun aLongReportIsCut() {
        log().recordExit(1, "x".repeat(CrashLog.MAX_CHARS * 2))
        assertThat(log().reports().single().text).hasLength(CrashLog.MAX_CHARS)
    }

    @Test
    fun theSameMomentIsNotWrittenTwice() {
        val log = log()
        log.recordExit(5, "First")
        log.recordExit(5, "Second")
        assertThat(log.reports().single().text).endsWith("First")
    }

    @Test
    fun reportsCanBeDeletedOneByOneOrAll() {
        val log = log()
        log.recordExit(1, "One")
        log.recordExit(2, "Two")
        log.recordExit(3, "Three")

        assertThat(log.delete(log.reports().first())).isTrue()
        assertThat(log.reports().map { it.time }).containsExactly(2L, 1L).inOrder()
        assertThat(log.clear()).isTrue()
        assertThat(log.reports()).isEmpty()
    }

    @Test
    fun otherFilesInTheFolderAreNotReports() {
        folder.mkdirs()
        File(folder, "crash-notatime.txt").writeText("?")
        File(folder, "notes.txt").writeText("?")
        log().exitsSeenUntil = 42
        assertThat(log().reports()).isEmpty()
        assertThat(log().exitsSeenUntil).isEqualTo(42)
    }

    @Test
    fun withoutAFolderThereAreNoReportsAndNothingSeen() {
        assertThat(log().reports()).isEmpty()
        assertThat(log().exitsSeenUntil).isEqualTo(0)
        assertThat(log().clear()).isTrue()
    }

    @Test
    fun aDamagedSeenMarkReadsAsNothingSeen() {
        folder.mkdirs()
        File(folder, "exits-seen").writeText("soon")
        assertThat(log().exitsSeenUntil).isEqualTo(0)
    }

    @Test
    fun aProcessEndSaysItWasRecordedLater() {
        log().recordExit(7, "Native crash")
        assertThat(log().reports().single().text).isEqualTo("Papricot 1.0 at 7 later\nNative crash")
    }

    @Test
    fun reportsAreDeletedByTheirTime() {
        val log = log()
        for (time in 1L..3L) log.recordExit(time, "End $time")

        assertThat(log.delete(listOf(1L, 3L, 9L))).isTrue()
        assertThat(log.reports().map { it.time }).containsExactly(2L)
    }

    @Test
    fun processEndsAreRecordedOnceAndOnlyCrashes() {
        val log = log()
        val ends = listOf(ProcessEnd(3) { "Not responding" }, ProcessEnd(1) { "Native crash" }, ProcessEnd(2) { null })
        log.recordEnds(ends)
        log.recordEnds(ends + ProcessEnd(4) { "Crash" })

        assertThat(log.reports().map { it.time }).containsExactly(4L, 3L, 1L).inOrder()
        assertThat(log.exitsSeenUntil).isEqualTo(4)
    }

    @Test
    fun aProcessEndThatCouldNotBeWrittenIsOfferedAgain() {
        var full = true
        val log = CrashLog(folder) { time, _ -> if (full && time == 2L) throw IOException("No space left") else "" }
        val ends = listOf(ProcessEnd(1) { "One" }, ProcessEnd(2) { "Two" }, ProcessEnd(3) { "Three" })

        log.recordEnds(ends)
        assertThat(log.reports().map { it.time }).containsExactly(1L)
        assertThat(log.exitsSeenUntil).isEqualTo(1)

        full = false
        log.recordEnds(ends)
        assertThat(log.reports().map { it.time }).containsExactly(3L, 2L, 1L).inOrder()
        assertThat(log.exitsSeenUntil).isEqualTo(3)
    }
}
