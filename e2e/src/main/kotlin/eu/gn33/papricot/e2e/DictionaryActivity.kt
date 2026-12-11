// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView

/** Stands for an app the reader installed, such as a dictionary: shows how it was asked, and for which text. */
class DictionaryActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isSelection = intent.action == Intent.ACTION_PROCESS_TEXT
        val text = intent.getCharSequenceExtra(if (isSelection) Intent.EXTRA_PROCESS_TEXT else Intent.EXTRA_TEXT)
        val isReadOnly = intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)
        setContentView(
            TextView(this).also {
                it.gravity = Gravity.CENTER
                it.text = if (isSelection) lookedUp(text, isReadOnly) else shared(text)
            },
        )
    }

    companion object {
        /** As in the manifest. */
        const val LABEL = "Test lookup"

        fun lookedUp(text: CharSequence?, isReadOnly: Boolean): String = "Looked up: $text, read only: $isReadOnly"

        fun shared(text: CharSequence?): String = "Shared: $text"
    }
}
