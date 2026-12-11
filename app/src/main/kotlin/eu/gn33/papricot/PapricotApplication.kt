// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.app.Application
import android.os.Process
import dagger.hilt.android.HiltAndroidApp
import eu.gn33.papricot.core.storage.CrashLog
import javax.inject.Inject

/**
 * The application; Hilt builds the app's objects from [AppModule]. Nothing is created eagerly: the isolated engine
 * process runs this class too, and the engine process starts only when a document is about to be opened. The main
 * process keeps a report of a crash on the device (docs/adr/0030-settings-about-licenses.md).
 */
@HiltAndroidApp
class PapricotApplication : Application() {
    @Inject
    lateinit var crashLog: dagger.Lazy<CrashLog>

    override fun onCreate() {
        super.onCreate()
        if (!Process.isIsolated()) CrashDetails.recordUncaughtErrors(crashLog.get())
    }
}
