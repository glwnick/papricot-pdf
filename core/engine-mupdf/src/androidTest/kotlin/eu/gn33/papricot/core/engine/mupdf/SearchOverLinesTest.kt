// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.SearchHit
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.SearchDocument
import eu.gn33.papricot.core.testing.engine.assetSource
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** Matches that go on in the next line, which the fake engine does not know. */
class SearchOverLinesTest {
    private suspend fun search(query: SearchQuery): List<SearchHit> =
        ApplicationProvider.getApplicationContext<Context>().assetSource(SearchDocument.ASSET).use { source ->
            (MuPdfDocumentEngine().open(source) as OpenResult.Opened).session.use { it.search(PageIndex(0), query) }
        }

    @Test
    fun findsAPhraseThatWrapsWithAQuadOnEachLine() = runTest {
        val hit = search(SearchQuery("that wraps goes", matchCase = true, wholeWords = true)).single()
        assertThat(hit.quads).hasSize(2)
        assertThat(hit.quads[1].bounds.top).isGreaterThan(hit.quads[0].bounds.top)
        assertThat(hit.excerpt.text).isEqualTo("…long word is hyphenated, and a phrase that wraps goes on in the next line.")
        assertThat(hit.excerpt.text.substring(hit.excerpt.start, hit.excerpt.end)).isEqualTo("that wraps goes")
    }

    @Test
    fun findsAHyphenatedWordAsOneWord() = runTest {
        val hit = search(SearchQuery("hyphenated", wholeWords = true)).single()
        assertThat(hit.quads).hasSize(2)
        assertThat(hit.excerpt.text.substring(hit.excerpt.start, hit.excerpt.end)).isEqualTo("hyphenated")
        assertThat(search(SearchQuery("hyphen", wholeWords = true))).isEmpty()
        assertThat(search(SearchQuery("hyphen"))).hasSize(1)
    }
}
