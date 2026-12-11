// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.Context
import java.io.File
import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter

/**
 * The app's crash reports, kept in app-private storage that no backup includes (`PLAN.md` section 4.1): the app has no
 * crash reporting service and no network, so a report leaves the device only when the user shares it
 * (docs/adr/0030-settings-about-licenses.md).
 *
 * One file per crash in [folder], named by the time it happened; only the [KEPT] newest stay, each at most [MAX_CHARS]
 * long, and starting with what [describe] says about the app and the device when the report is written: at the time of
 * a crash it records itself, later for a process end Android reported (`recordedLater`). Writing happens on the
 * crashing thread, so it is plain blocking file work.
 */
class CrashLog(private val folder: File, private val describe: (time: Long, recordedLater: Boolean) -> String = { _, _ -> "" }) {
    /** A crash report: when it happened and what it says. */
    data class Report(val time: Long, val text: String, internal val file: File)

    /** Records [error], which nothing caught on [thread], as it happened at [time]; false if it could not be written. */
    fun recordUncaught(thread: Thread, error: Throwable, time: Long = System.currentTimeMillis()): Boolean {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        return write(time, "Thread: ${thread.name}\n\n$trace", recordedLater = false)
    }

    /** Records a process end that Android reported afterwards (a native crash, or the app not responding). */
    fun recordExit(time: Long, details: String): Boolean = write(time, details, recordedLater = true)

    /** Every report, newest first. */
    fun reports(): List<Report> = files().mapNotNull { file ->
        val time = timeOf(file) ?: return@mapNotNull null
        try {
            Report(time, file.readText(), file)
        } catch (@Suppress("SwallowedException") gone: IOException) {
            null
        }
    }

    /** How many reports there are, without reading them. */
    fun count(): Int = files().size

    /** Deletes [report]; true if it is gone. */
    fun delete(report: Report): Boolean = !report.file.exists() || report.file.delete()

    /** Deletes the reports written at [times], without reading them; true if they are gone. */
    fun delete(times: Collection<Long>): Boolean = times.map { File(folder, "$PREFIX$it$SUFFIX") }
        .map { !it.exists() || it.delete() }
        .all { it }

    /** Deletes every report; true if none is left. */
    fun clear(): Boolean = files().map { it.delete() }.all { it }

    /** The time of the newest end of a process recorded through [recordExit] or seen and skipped, or 0. */
    var exitsSeenUntil: Long
        get() = try {
            File(folder, SEEN).readText().trim().toLong()
        } catch (@Suppress("SwallowedException") none: IOException) {
            0
        } catch (@Suppress("SwallowedException") damaged: NumberFormatException) {
            0
        }
        set(value) {
            try {
                folder.mkdirs()
                File(folder, SEEN).writeText(value.toString())
            } catch (@Suppress("SwallowedException") unwritable: IOException) {
                // The same ends are offered again next time; reports of them are not written twice (see write).
            }
        }

    private fun write(time: Long, details: String, recordedLater: Boolean): Boolean = try {
        folder.mkdirs()
        val file = File(folder, "$PREFIX$time$SUFFIX")
        if (!file.exists()) file.writeText("${describe(time, recordedLater)}\n$details".take(MAX_CHARS))
        files().drop(KEPT).forEach { it.delete() }
        true
    } catch (@Suppress("SwallowedException") unwritable: IOException) {
        false
    }

    private fun files(): List<File> = folder.listFiles { file -> timeOf(file) != null }.orEmpty()
        .sortedByDescending { timeOf(it) }

    private fun timeOf(file: File): Long? = file.name.takeIf { it.startsWith(PREFIX) && it.endsWith(SUFFIX) }
        ?.removePrefix(PREFIX)?.removeSuffix(SUFFIX)?.toLongOrNull()

    companion object {
        /** Reports kept; older ones are deleted as new ones come. */
        const val KEPT = 10

        /** Characters kept of one report: a whole stack trace, but not every thread of a report that the app hung. */
        const val MAX_CHARS = 64 * 1024

        private const val PREFIX = "crash-"
        private const val SUFFIX = ".txt"
        private const val SEEN = "exits-seen"

        /** The folder for crash reports, which Android never backs up (`Context.getNoBackupFilesDir`). */
        fun folder(context: Context): File = File(context.noBackupFilesDir, "crashes")
    }
}
