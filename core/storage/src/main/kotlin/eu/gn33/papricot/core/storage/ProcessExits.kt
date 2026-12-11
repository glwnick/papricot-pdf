// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.IOException

/**
 * Adds to the crash log the ends of the app's processes that Android recorded and the app could not write itself
 * (Android 11 and newer): native crashes, the app not responding, and crashes of processes other than the main one,
 * such as the isolated engine, which cannot write to the app's storage. Crashes of the main process are written as
 * they happen ([CrashLog.recordUncaught]), with their stack trace.
 *
 * Each end is offered once: [CrashLog.exitsSeenUntil] remembers the newest one looked at, and stops before one whose
 * report could not be written.
 */
fun CrashLog.recordProcessExits(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
    val exits = try {
        context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 0)
    } catch (@Suppress("SwallowedException") refused: SecurityException) {
        return
    }
    recordEnds(exits.map { exit -> ProcessEnd(exit.timestamp) { exit.details(context.packageName) } })
}

/** A process end Android kept, at [time]; [details] says what to report, or null for one that is not a crash. */
internal class ProcessEnd(val time: Long, val details: () -> String?)

/** Records the [ends] not seen yet, oldest first, and remembers how far it got. */
internal fun CrashLog.recordEnds(ends: List<ProcessEnd>) {
    // The settings and the reports may both look at once; each end is still offered once.
    synchronized(this) {
        val seen = exitsSeenUntil
        var seenUntil = seen
        for (end in ends.filter { it.time > seen }.sortedBy { it.time }) {
            val details = end.details()
            // One that could not be written stays unseen, with every later one, to be offered again next time.
            if (details != null && !recordExit(end.time, details)) break
            seenUntil = end.time
        }
        if (seenUntil != seen) exitsSeenUntil = seenUntil
    }
}

@RequiresApi(Build.VERSION_CODES.R)
private fun ApplicationExitInfo.details(mainProcess: String): String? {
    val what = when (reason) {
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native crash (signal $status)"
        ApplicationExitInfo.REASON_ANR -> "Not responding"
        ApplicationExitInfo.REASON_CRASH -> if (processName == mainProcess) return null else "Crash"
        else -> return null
    }
    return buildString {
        append("Process: ").append(processName).append('\n')
        append(what)
        description?.takeIf { it.isNotBlank() }?.let { append(": ").append(it) }
        append('\n')
        // Android keeps the threads' stacks for a process that did not respond, as text; a native crash's are binary.
        if (reason == ApplicationExitInfo.REASON_ANR) {
            val trace = try {
                traceInputStream?.use { stream ->
                    // Every thread of the process: only the start, which has the main thread, fits a report.
                    val start = CharArray(CrashLog.MAX_CHARS)
                    val reader = stream.reader()
                    var length = 0
                    while (length < start.size) {
                        val read = reader.read(start, length, start.size - length)
                        if (read < 0) break
                        length += read
                    }
                    String(start, 0, length)
                }
            } catch (@Suppress("SwallowedException") unreadable: IOException) {
                null
            }
            trace?.let { append('\n').append(it) }
        }
    }
}
