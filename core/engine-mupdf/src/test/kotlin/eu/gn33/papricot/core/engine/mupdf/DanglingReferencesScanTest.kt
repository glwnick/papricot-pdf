// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** How the highest object number an object refers to is read from MuPDF's compact form of it. */
class DanglingReferencesScanTest {
    private fun highest(text: String, limit: Int = 1_000) = DanglingReferences.highestReference(text, limit)

    @Test
    fun theHighestReferenceIsFound() {
        assertThat(highest("<</Type/Annot/AP<</N 8 0 R>>/AA 19 0 R/P 3 0 R>>")).isEqualTo(19)
        assertThat(highest("[12 0 R 7 2 R]")).isEqualTo(12)
        assertThat(highest("5 0 R")).isEqualTo(5)
    }

    @Test
    fun numbersThatAreNoReferencesAreSkipped() {
        assertThat(highest("<</Rect[1 1 199 199]/W 1/Name/R>>")).isEqualTo(-1)
        assertThat(highest("[1.5 0 R]")).isEqualTo(-1)
        assertThat(highest("[-3 0 R]")).isEqualTo(-1)
        assertThat(highest("[3 R]")).isEqualTo(-1)
        assertThat(highest(" R")).isEqualTo(-1)
        assertThat(highest("")).isEqualTo(-1)
    }

    @Test
    fun referencesPastTheLimitAreLeftOut() {
        assertThat(highest("[4 0 R 99999999 0 R 2000 0 R]", limit = 1_000)).isEqualTo(4)
    }
}
