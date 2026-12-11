// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.feature.viewer.canvas.PageTextSource
import eu.gn33.papricot.feature.viewer.canvas.SelectedText

/** The selected text as other apps get it, a line for each line of the document. */
internal class SelectedTextReader(private val source: PageTextSource) {
    /** Null if it is longer than [maxLength], which other apps cannot be given; pages that cannot be read are left out. */
    suspend fun read(selected: SelectedText, maxLength: Int): String? {
        val text = StringBuilder()
        for (page in selected.pages) {
            val all = source.textOf(page)?.text ?: continue
            val part = all.substring(selected.on(page, all.length)).lines().joinToString("\n") { it.trimEnd() }.joined()
            if (text.isNotEmpty() && part.isNotEmpty()) text.append('\n')
            text.append(part)
            if (text.length > maxLength) return null
        }
        return text.toString()
    }

    /** A soft hyphen at the end of a line is only there because the line ends. */
    private fun String.joined(): String = replace("\u00AD\n", "").replace("\u00AD", "")
}
