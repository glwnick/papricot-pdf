// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.app.Instrumentation
import android.os.Bundle
import android.util.Log
import androidx.test.uiautomator.UiDevice

/** What the stress tests read of the app's and the engine's processes, and report to the log and the test's output. */
internal class StressProbe(private val instrumentation: Instrumentation) {
    private val device = UiDevice.getInstance(instrumentation)

    /** The engine's process, named after its service as an isolated process is; empty if there is none. */
    fun enginePid(): String = device.executeShellCommand("ps -A -o PID,NAME").lines()
        .map { it.trim().split(Regex("\\s+"), limit = 2) }
        .filter { it.size == 2 && it[1].startsWith("${instrumentation.targetContext.packageName}:engine") }
        .joinToString(" ") { it[0] }

    /** The app's Java heap in use, in bytes, with nothing left to collect. */
    fun usedHeap(): Long {
        val runtime = Runtime.getRuntime()
        repeat(2) {
            runtime.gc()
            System.runFinalization()
        }
        return runtime.totalMemory() - runtime.freeMemory()
    }

    /** The proportional set size of the process [pid] in kB: its own memory and its share of what it shares. */
    fun pss(pid: String): Long {
        val meminfo = device.executeShellCommand("dumpsys meminfo $pid")
        val total = Regex("""TOTAL(?: PSS:)?\s+(\d+)""").find(meminfo)
        return checkNotNull(total) { "No total in: $meminfo" }.groupValues[1].toLong()
    }

    fun report(name: String, value: Long) {
        Log.i(TAG, "$name: $value")
        instrumentation.sendStatus(0, Bundle().apply { putString("stress", "$name: $value") })
    }

    private companion object {
        const val TAG = "PapricotStress"
    }
}
