// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.TestPdf
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/** Pages with more matches, or more text, than one binder transaction holds, as a dense page has for a single letter. */
@RunWith(AndroidJUnit4::class)
class ManyMatchesTest {
    private val engine = RemoteDocumentEngine(InstrumentationRegistry.getInstrumentation().targetContext)

    @After
    fun unbind() = engine.close()

    @Test
    fun allMatchesOfADensePageAreFound() = runTest {
        val lines = List(LINES) { "line $it of a page that has very many words on it, and more of them than anyone reads" }
        engine.openOrFail(ByteArraySource("dense.pdf", TestPdf.ofLines(lines))).use { session ->
            val perLine = lines.first().count { it == 'e' }
            val hits = session.search(PageIndex(0), SearchQuery("e"))
            assertThat(hits).hasSize(LINES * perLine)
            assertThat(hits.map { it.bounds.top }).isInOrder()
            // Another search meanwhile does not mix with it.
            assertThat(session.search(PageIndex(0), SearchQuery("line 1 of"))).hasSize(1)
        }
    }

    @Test
    fun allTextOfADensePageIsRead() = runTest {
        val lines = List(LINES) { "line $it of a page that has very many words on it, and more of them than anyone reads" }
        engine.openOrFail(ByteArraySource("dense.pdf", TestPdf.ofLines(lines))).use { session ->
            val layout = session.textLayout(PageIndex(0))
            assertThat(layout.text.lines()).containsExactlyElementsIn(lines).inOrder()
            val starts = layout.text.indices.filter { layout.text.startsWith("line ", it) }.map { layout.quad(it).upperLeft }
            assertThat(starts.map { it.y }).isInOrder()
            assertThat(starts.map { it.x }.distinct()).hasSize(1)
            val end = layout.text.lastIndex
            assertThat(layout.quad(end).bounds.left).isGreaterThan(layout.quad(end - 1).bounds.left)
        }
    }

    private companion object {
        const val LINES = 300
    }
}
