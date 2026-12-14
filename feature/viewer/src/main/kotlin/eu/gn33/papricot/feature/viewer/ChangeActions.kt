// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

/**
 * What the reader can do with a document's changes (docs/adr/0036-saving.md): save them, into the file or a copy,
 * discard them, or [dismiss] a question about them; and accept that signatures break, [allowEditing], or not,
 * [keepSignatures].
 */
internal class ChangeActions(
    val save: () -> Unit,
    val saveCopy: (String) -> Unit,
    val discard: () -> Unit,
    val dismiss: () -> Unit,
    val allowEditing: () -> Unit,
    val keepSignatures: () -> Unit,
) {
    companion object {
        /** For a viewer whose documents are never changed, as in tests of reading. */
        val None = ChangeActions({}, {}, {}, {}, {}, {})
    }
}
