// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.test.runner.AndroidJUnitRunner
import eu.gn33.papricot.benchmark.common.BenchmarkOutput

/**
 * The standard runner, with a results folder the test app owns (see [BenchmarkOutput]), that starts every run with the
 * app's data as on a fresh install: shipped settings, no recent documents, places or bookmarks. Benchmarks measure what
 * a new user gets, whatever earlier runs or checks by hand left behind (incognito left on once made a run fail).
 */
class StartupBenchmarkRunner : AndroidJUnitRunner() {
    private var arguments: Bundle? = null

    override fun onCreate(arguments: Bundle?) {
        this.arguments = arguments
        super.onCreate(arguments)
    }

    override fun onStart() {
        BenchmarkOutput.prepare(this, arguments)
        clearAppData()
        super.onStart()
    }

    /** Clears the app's data, not its code: Macrobenchmark sets up the compilation itself for each class. */
    private fun clearAppData() {
        val reply = ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand("pm clear $TARGET_PACKAGE"))
            .bufferedReader()
            .use { it.readText().trim() }
        check(reply == "Success") { "Could not clear the app's data: $reply" }
    }
}
