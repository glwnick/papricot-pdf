// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.testing.engine.TestPdf
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/** A document that says of itself more than Android passes between two processes opens all the same, with the beginning of it. */
@RunWith(AndroidJUnit4::class)
class LongDetailsTest {
    private val engine = RemoteDocumentEngine(InstrumentationRegistry.getInstrumentation().targetContext)

    @After
    fun close() = engine.close()

    private fun document(texts: String) = ByteArraySource(
        "long.pdf",
        TestPdf.of(
            listOf(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] >>",
                "<< $texts >>",
            ),
            information = 4,
        ),
    )

    @Test
    fun detailsOfAnyLengthAreCutAndLeftAsTheyAre() = runBlocking<Unit> {
        val long = "x".repeat(LONG)
        engine.openOrFail(document("/Title ($long) /Subject ($long) /Keywords ($long)")).use { session ->
            val begins = long.take(DocumentMetadata.MAX_TEXT)
            assertThat(session.info.metadata).isEqualTo(DocumentMetadata(title = begins, subject = begins, keywords = begins))
            assertThat(session.metadata()).isEqualTo(session.info.metadata)

            // What the reader did not change is no change, though they never saw the rest of it.
            assertThat(session.edit(DocumentEdit.SetDetails(begins, "", begins, begins)).changedAnything).isFalse()
            session.edit(DocumentEdit.SetDetails(begins, "Dana", begins, begins))
            assertThat(session.metadata()).isEqualTo(session.info.metadata.copy(author = "Dana"))
        }
    }

    @Test
    fun aLetterIsNeverCutInTwo() = runBlocking<Unit> {
        // UTF-16, with a letter of two characters across the place where it is cut.
        val hex = "FEFF" + "0078".repeat(DocumentMetadata.MAX_TEXT - 1) + "D83DDCDA".repeat(2)
        engine.openOrFail(document("/Title <$hex>")).use { session ->
            assertThat(session.metadata().title).isEqualTo("x".repeat(DocumentMetadata.MAX_TEXT - 1))
        }
    }

    private companion object {
        const val LONG = 2_000_000
    }
}
