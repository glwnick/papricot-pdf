// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.TestPdf
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Outlines and links that do not fit one binder transaction (1 MB for the whole process). The handbooks of large
 * processors have over ten thousand outline entries; a file can have any number.
 */
@RunWith(AndroidJUnit4::class)
class LongOutlineTest {
    private val engine = RemoteDocumentEngine(InstrumentationRegistry.getInstrumentation().targetContext)

    @After
    fun unbind() = engine.close()

    @Test
    fun anOutlineLargerThanATransactionIsReadWhole() = runTest {
        engine.openOrFail(ByteArraySource("long.pdf", document(ENTRIES, links = 0))).use { session ->
            val outline = session.outline()
            assertThat(outline.map { it.title }).containsExactlyElementsIn(List(ENTRIES, ::title)).inOrder()
            assertThat(outline.last().target).isEqualTo(LinkTarget.Page(PageIndex(0)))
            // Again, from its start.
            assertThat(session.outline()).hasSize(ENTRIES)
        }
    }

    @Test
    fun aPageWithMoreLinksThanATransactionHoldsHasTheFirstOnes() = runTest {
        engine.openOrFail(ByteArraySource("links.pdf", document(entries = 0, links = ENTRIES))).use { session ->
            val links = session.links(PageIndex(0))
            assertThat(links.size).isAtLeast(1_000)
            assertThat(links.first().target).isEqualTo(LinkTarget.External(address(0)))
        }
    }

    private fun title(index: Int) = "Section $index, with a title about as long as those in real handbooks"

    private fun address(index: Int) = "https://example.org/a/rather/long/address/of/a/page/number/$index"

    /** One page with [links] web links, and an outline of [entries] entries side by side that lead to it. */
    private fun document(entries: Int, links: Int): ByteArray {
        val objects = mutableListOf(
            "<< /Type /Catalog /Pages 2 0 R /Outlines 4 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Annots [" +
                (0 until links).joinToString(" ") { "${FIRST + entries + it} 0 R" } + "] >>",
            if (entries == 0) "<< >>" else "<< /First $FIRST 0 R /Last ${FIRST + entries - 1} 0 R /Count $entries >>",
        )
        for (index in 0 until entries) {
            val previous = if (index > 0) "/Prev ${FIRST + index - 1} 0 R" else ""
            val next = if (index < entries - 1) "/Next ${FIRST + index + 1} 0 R" else ""
            objects += "<< /Title (${title(index)}) /Parent 4 0 R $previous $next /Dest [3 0 R /Fit] >>"
        }
        for (index in 0 until links) {
            objects += "<< /Type /Annot /Subtype /Link /Rect [10 10 50 20] /A << /S /URI /URI (${address(index)}) >> >>"
        }
        return TestPdf.of(objects)
    }

    private companion object {
        const val ENTRIES = 15_000

        /** The object number of the first entry. */
        const val FIRST = 5
    }
}
