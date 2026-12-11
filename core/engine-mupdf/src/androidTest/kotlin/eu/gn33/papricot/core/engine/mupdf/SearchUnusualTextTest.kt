// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.SearchHit
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.TestPdf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Test

/** Text that the fake engine does not know: from right to left, and paragraphs without end. */
class SearchUnusualTextTest {
    private suspend fun search(document: ByteArray, query: SearchQuery): List<SearchHit> =
        (MuPdfDocumentEngine().open(ByteArraySource("test.pdf", document)) as OpenResult.Opened).session.use {
            it.search(PageIndex(0), query)
        }

    /** "shalom olam" in Hebrew letters, which files draw from left to right, so backwards. */
    @Test
    fun aMatchFromRightToLeftIsOneArea() = runBlocking {
        val letters = mapOf('a' to 'ש', 'b' to 'ל', 'c' to 'ו', 'd' to 'ם', 'e' to 'ע')
        val document = TestPdf.ofLines(listOf("dbce dcba"), letters)
        val shalom = search(document, SearchQuery("שלום")).single()
        assertThat(shalom.quads).hasSize(1)
        val both = search(document, SearchQuery("שלום עולם")).single()
        assertThat(both.quads).hasSize(1)
        // The first word is the one on the right.
        assertThat(shalom.bounds.right).isEqualTo(both.bounds.right)
        assertThat(shalom.bounds.left).isGreaterThan(both.bounds.left)
        assertThat(search(document, SearchQuery("שלום", wholeWords = true))).hasSize(1)
    }

    /** The engine does nothing else meanwhile, so no page is drawn. */
    @Test
    fun aParagraphWithoutEndDoesNotHoldTheEngineUp() = runBlocking {
        val document = TestPdf.ofLines(List(LINES) { "see the trees there where the bees were, number $it, and ever more" })
        val hits = withContext(Dispatchers.IO) { withTimeout(TIMEOUT_MS) { search(document, SearchQuery("e")) } }
        assertThat(hits.size).isEqualTo(SearchHit.MAX_ON_PAGE)
        val middle = hits[hits.size / 2].excerpt
        assertThat(middle.text).startsWith("…")
        assertThat(middle.text).endsWith("…")
        assertThat(middle.text.substring(middle.start, middle.end)).isEqualTo("e")
        assertThat(middle.text.length).isLessThan(200)
    }

    private companion object {
        const val LINES = 1_000
        const val TIMEOUT_MS = 20_000L
    }
}
