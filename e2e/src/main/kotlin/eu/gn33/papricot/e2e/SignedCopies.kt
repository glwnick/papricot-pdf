// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.app.Instrumentation
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.device.SystemPicker
import java.io.File

/** Copies of documents signed through the app's screens, left where `tools/interop/check-signed.py` finds them. */
internal class SignedCopies(private val instrumentation: Instrumentation, private val app: InstalledApp) {
    private val made = mutableListOf<String>()

    /** From the signing screen, signs into a copy in Downloads, which the app then shows, and returns its name. */
    fun sign(): String {
        val copy = "papricot-signed-${System.currentTimeMillis()}.pdf".also { made += it }
        app.scrolledTo(By.text(app.string("sign_document_copy")).enabled(true)).click()
        SystemPicker(app.device).create(copy)
        app.find(By.text(copy))
        return copy
    }

    /** Leaves [copy] for the host as [name], with [expected] of it: JSON, as `check-signed.py` tells. */
    fun handToTheHost(copy: String, name: String, expected: String) {
        val staged = File(checkNotNull(instrumentation.targetContext.getExternalFilesDir(null)), "$name.json")
        staged.writeText(expected)
        app.shell("mkdir -p $FOR_HOST")
        app.shell("cp $DOWNLOADS/$copy $FOR_HOST/$name.pdf")
        app.shell("cp ${staged.absolutePath} $FOR_HOST")
        check(staged.delete()) { "Not deleted: $staged" }
        assertWithMessage("The signed copy is on its way to the host").that(app.shell("ls $FOR_HOST").lines())
            .containsAtLeast("$name.json", "$name.pdf")
    }

    /** Takes back what a run before left for the host as [name], which must not pass for this one's. */
    fun forget(name: String) {
        app.shell("rm -f $FOR_HOST/$name.json $FOR_HOST/$name.pdf")
    }

    fun delete() = made.forEach { app.shell("rm -f $DOWNLOADS/$it") }

    private companion object {
        const val DOWNLOADS = "/storage/emulated/0/Download"
        const val FOR_HOST = "/data/local/tmp/papricot-signed-app"
    }
}
