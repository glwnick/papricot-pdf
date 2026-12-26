// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.app.Application
import android.os.Process
import dagger.hilt.android.HiltAndroidApp
import eu.gn33.papricot.core.storage.ContentDocumentFiles
import eu.gn33.papricot.core.storage.CrashLog
import eu.gn33.papricot.core.storage.ProvidedSharedFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The application; Hilt builds the app's objects from [AppModule]. Little is created at start: the isolated engine
 * process runs this class too, and the engine process starts only when a document is about to be opened. The main
 * process keeps a report of a crash on the device (docs/adr/0030-settings-about-licenses.md), and removes in the
 * background the saves an earlier process left (docs/adr/0036-saving.md) and old files made for other apps.
 */
@HiltAndroidApp
class PapricotApplication : Application() {
    @Inject
    lateinit var crashLog: dagger.Lazy<CrashLog>

    @Inject
    lateinit var documentFiles: dagger.Lazy<ContentDocumentFiles>

    override fun onCreate() {
        super.onCreate()
        if (Process.isIsolated()) return
        CrashDetails.recordUncaughtErrors(crashLog.get())
        CoroutineScope(Dispatchers.IO).launch {
            documentFiles.get().removeLeftovers()
            ProvidedSharedFiles(this@PapricotApplication).removeOld()
        }
    }
}
