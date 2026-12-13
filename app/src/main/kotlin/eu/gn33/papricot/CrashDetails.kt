// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import eu.gn33.papricot.core.storage.CrashLog
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What a crash report says about the app and the device, before the crash itself: nothing about the user. */
object CrashDetails {
    /**
     * The details for a crash at [time]. A report [recordedLater] (from what Android kept of a process end) is written
     * by the app installed then, which may be an update of the one that crashed, so its version says so.
     */
    fun of(context: Context, time: Long, recordedLater: Boolean = false): String {
        val version = try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            "${info.versionName} (${PackageInfoCompat.getLongVersionCode(info)})"
        } catch (@Suppress("SwallowedException") unknown: PackageManager.NameNotFoundException) {
            "unknown"
        }
        val at = DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).withNano(0))
        val written = if (recordedLater) " (installed when this report was written, after the crash)" else ""
        return "Papricot PDF $version$written\n" +
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}\n" +
            "Time: $at\n"
    }

    /**
     * Writes errors that nothing caught in this process to [log] before Android ends the process as it would have.
     * Only for the main process: the isolated engine process cannot write to the app's storage, and Android reports its
     * ends instead (`recordProcessExits`).
     */
    fun recordUncaughtErrors(log: CrashLog) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                val _ = log.recordUncaught(thread, error)
            } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") failed: Throwable) {
                // Writing the report failed too; the crash itself must still go to Android below.
            } finally {
                previous?.uncaughtException(thread, error)
            }
        }
    }
}
