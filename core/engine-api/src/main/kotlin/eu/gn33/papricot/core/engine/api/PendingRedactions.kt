// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

/**
 * What [DocumentEdit.ApplyRedactions] would do: how many [marks] there are, on how many [pages], and how many [titles] in the
 * outline and the document's details repeat a marked text.
 */
data class PendingRedactions(val marks: Int, val pages: Int, val titles: Int) {
    companion object {
        /** A document without marks. */
        val None: PendingRedactions = PendingRedactions(0, 0, 0)
    }
}
