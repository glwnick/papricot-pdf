// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.Process
import android.util.Log
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Stops the engine's process when a form's scripts hold a document for [LIMIT_SECONDS]
 * (docs/adr/0053-form-scripts.md). The engine ends each script that runs away, but a hostile form can have thousands of
 * them for one edit, and nothing else can interrupt MuPDF there. The app sees the engine stop, as after any crash.
 */
internal object ScriptWatchdog {
    private const val LIMIT_SECONDS = 15L
    private const val TAG = "PapricotEngine"

    private val timer by lazy {
        ScheduledThreadPoolExecutor(1) { task -> Thread(task, "script-watchdog").apply { isDaemon = true } }
            .apply { removeOnCancelPolicy = true }
    }

    inline fun <T> watched(edit: () -> T): T {
        val stop = timer.schedule(
            {
                Log.w(TAG, "A form's scripts did not end; stopping the engine")
                Process.killProcess(Process.myPid())
            },
            LIMIT_SECONDS,
            TimeUnit.SECONDS,
        )
        try {
            return edit()
        } finally {
            stop.cancel(false)
        }
    }
}
