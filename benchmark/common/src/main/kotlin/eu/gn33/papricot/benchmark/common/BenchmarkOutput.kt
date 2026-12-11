// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.common

import android.app.Instrumentation
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import java.io.File

/**
 * Prepares the folder where the Android Gradle plugin collects benchmark results (`additionalTestOutputDir`).
 *
 * The plugin creates it in the test app's `Android/data` folder with `adb shell mkdir`. On Android 11 and newer the app
 * then cannot write there, so androidx.benchmark moves every result and trace into it with the shell instead, and the
 * app sometimes does not yet see a trace the shell has just moved. Macrobenchmark then fails with "Trace path must
 * exist". Recreating the app's external data folder through the app's own storage API makes the app its owner, so
 * results are written directly and the race cannot happen (docs/adr/0007-benchmarks.md).
 */
object BenchmarkOutput {
    private const val TAG = "BenchmarkOutput"
    private const val OUTPUT_ARGUMENT = "additionalTestOutputDir"

    fun prepare(instrumentation: Instrumentation, arguments: Bundle?) {
        val output = arguments?.getString(OUTPUT_ARGUMENT)?.let(::File) ?: return
        val context = instrumentation.targetContext
        val packageDir = generateSequence(output) { it.parentFile }.firstOrNull { it.name == context.packageName }
        val filesDir = packageDir?.let { File(it, "files") }
        if (filesDir == null || output.parentFile != filesDir) {
            Log.w(TAG, "$output is not in this app's external files folder; leaving it as it is")
            return
        }
        // Only the shell may remove folders it created; the app then recreates them as their owner.
        instrumentation.uiAutomation.executeShellCommand("rm -rf ${packageDir.absolutePath}").let { pipe ->
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use {
                // Reading the output to its end waits for the command to finish.
                val _ = it.readBytes()
            }
        }
        val recreated = context.getExternalFilesDir(output.name)
        check(recreated != null && recreated.canonicalFile == output.canonicalFile && recreated.canWrite()) {
            "Could not recreate $output as a folder this app can write to (got $recreated)"
        }
    }
}
