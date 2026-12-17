// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** How the graphics state a page's content leaves is counted before flattening appends to it. */
class ContentBalanceTest {
    private fun balanceOf(content: String) = ContentBalance.of(content.toByteArray(Charsets.ISO_8859_1))

    @Test
    fun balancedContentNeedsNothing() {
        assertThat(balanceOf("q 1 0 0 1 10 10 cm 0 0 5 5 re f Q q Q")).isEqualTo(ContentBalance(0, 0))
        assertThat(balanceOf("")).isEqualTo(ContentBalance(0, 0))
    }

    @Test
    fun qLeftOpenAndQWithoutOneAreCounted() {
        assertThat(balanceOf("q q 2 0 0 2 0 0 cm Q")).isEqualTo(ContentBalance(0, 1))
        assertThat(balanceOf("Q 1 0 0 1 5 5 cm q")).isEqualTo(ContentBalance(1, 1))
        assertThat(balanceOf("q Q Q Q")).isEqualTo(ContentBalance(2, 0))
    }

    @Test
    fun operatorsAreWholeTokens() {
        // Qx, /q and a q inside a name or a number are not the operator.
        assertThat(balanceOf("/q /Q Qx qq 1q")).isEqualTo(ContentBalance(0, 0))
        assertThat(balanceOf("q\nQ\rq\tQ\u000cq")).isEqualTo(ContentBalance(0, 1))
    }

    @Test
    fun stringsCommentsAndDictionariesAreSkipped() {
        assertThat(balanceOf("BT (q Q \\) q (nested q) Q) Tj ET")).isEqualTo(ContentBalance(0, 0))
        assertThat(balanceOf("<71> Tj % q q q\nq")).isEqualTo(ContentBalance(0, 1))
        assertThat(balanceOf("/Span << /ActualText (q) /Q 1 >> BDC EMC [(Q) 2 (q)] TJ")).isEqualTo(ContentBalance(0, 0))
    }

    @Test
    fun theDataOfAnInlineImageIsSkippedUpToItsEnd() {
        val image = "q BI /W 2 /H 1 /BPC 8 /CS /G ID " + "Q\u0000QqEIx" + " EI Q q"
        assertThat(balanceOf(image)).isEqualTo(ContentBalance(0, 1))
    }

    @Test
    fun contentCutShortIsCountedAsFarAsItGoes() {
        assertThat(balanceOf("q (unclosed q Q")).isEqualTo(ContentBalance(0, 1))
        assertThat(balanceOf("q BI ID Q Q")).isEqualTo(ContentBalance(0, 1))
    }
}
