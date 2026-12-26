// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.testing.engine.TestPdf
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith

/** Documents that say of themselves what they are only in their XMP metadata, as PDF 2.0 has it. */
@RunWith(AndroidJUnit4::class)
class DocumentDetailsTest {
    @Test
    fun whatOnlyTheXmpSaysIsReadAndChanged() = runTest {
        val packet = "<x:xmpmeta xmlns:x=\"adobe:ns:meta/\"><rdf:RDF xmlns:rdf=\"http://www.w3.org/1999/02/22-rdf-syntax-ns#\">" +
            "<rdf:Description rdf:about=\"\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>Only here</dc:title>" +
            "<dc:creator><rdf:Seq><rdf:li>Dana</rdf:li></rdf:Seq></dc:creator></rdf:Description></rdf:RDF></x:xmpmeta>"
        val file = TestPdf.of(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R /Metadata 4 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] >>",
                "<< /Type /Metadata /Subtype /XML /Length ${packet.length} >>\nstream\n$packet\nendstream",
            ),
        )
        MuPdfDocumentEngine().openOrFail(ByteArraySource("xmp.pdf", file)).use { session ->
            assertThat(session.info.metadata.title).isNull()
            assertThat(session.metadata().title).isEqualTo("Only here")
            assertThat(session.metadata().author).isEqualTo("Dana")

            // The title is what it was, so only the author is taken away.
            assertThat(session.edit(DocumentEdit.SetDetails("Only here", "Dana", "", "")).changedAnything).isFalse()
            session.edit(DocumentEdit.SetDetails("Only here", "", "", ""))
            assertThat(session.metadata().title).isEqualTo("Only here")
            assertThat(session.metadata().author).isNull()

            session.undo()
            assertThat(session.metadata().author).isEqualTo("Dana")
        }
    }
}
