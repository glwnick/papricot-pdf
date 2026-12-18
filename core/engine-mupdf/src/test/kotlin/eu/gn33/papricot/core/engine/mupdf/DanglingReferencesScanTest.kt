// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** How the objects an object refers to are read from MuPDF's compact form of it. */
class DanglingReferencesScanTest {
    private fun references(text: String) = buildList { DanglingReferences.forEachReference(text) { add(it) } }

    @Test
    fun everyReferenceIsFoundInOrder() {
        assertThat(references("<</Type/Annot/AP<</N 8 0 R>>/AA 19 0 R/P 3 0 R>>")).containsExactly(8, 19, 3).inOrder()
        assertThat(references("[12 0 R 7 2 R 12 0 R]")).containsExactly(12, 7, 12).inOrder()
        assertThat(references("5 0 R")).containsExactly(5)
        assertThat(references("[4 0 R 99999999 0 R 8388607 0 R]")).containsExactly(4, 8388607).inOrder()
    }

    @Test
    fun numbersThatAreNoReferencesAreSkipped() {
        assertThat(references("<</Rect[1 1 199 199]/W 1/Name/R>>")).isEmpty()
        assertThat(references("[1.5 0 R]")).isEmpty()
        assertThat(references("[-3 0 R]")).isEmpty()
        assertThat(references("[3 R]")).isEmpty()
        assertThat(references(" R")).isEmpty()
        assertThat(references("")).isEmpty()
    }
}
