// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import androidx.core.content.IntentCompat
import java.io.File

/** Stands for an app that takes pictures, such as a messenger: keeps what it was sent in [folder], and says how many came. */
class PictureReceiverActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uris = if (intent.action == Intent.ACTION_SEND) {
            listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        } else {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        }
        val folder = File(checkNotNull(externalCacheDir), FOLDER).apply { mkdirs() }
        for (uri in uris) {
            val from = checkNotNull(contentResolver.openInputStream(uri)) { "Nothing at $uri" }
            from.use { File(folder, checkNotNull(uri.lastPathSegment)).outputStream().use { to -> it.copyTo(to) } }
        }
        setContentView(
            TextView(this).also {
                it.gravity = Gravity.CENTER
                it.text = received(uris.size)
            },
        )
    }

    companion object {
        /** As in the manifest. */
        const val LABEL = "Test messenger"

        /** Where the pictures are, in the external cache. */
        const val FOLDER = "received"

        fun received(count: Int): String = "Received: $count"
    }
}
