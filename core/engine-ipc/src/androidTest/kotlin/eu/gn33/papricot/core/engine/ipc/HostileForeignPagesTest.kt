// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.PagesDocument
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.random.Random

/**
 * A file whose pages are inserted may be damaged or made to do harm (docs/adr/0067-copying-pages-between-documents.md): it is
 * refused or its pages come in, and the document they are for stays whole and the engine running.
 */
@RunWith(AndroidJUnit4::class)
class HostileForeignPagesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val engine = RemoteDocumentEngine(instrumentation.targetContext)
    private val pages = asset(PagesDocument.ASSET)

    @After
    fun close() = engine.close()

    private fun asset(name: String) = instrumentation.context.assets.open(name).use { it.readBytes() }

    private suspend fun open() = engine.openOrFail(ByteArraySource("document", pages))

    /** Whether the [count] pages of [file] came into the document of [session]; false if they were refused. */
    private suspend fun insert(session: DocumentSession, file: ByteArray, count: Int): Boolean = try {
        val _ = session.edit(DocumentEdit.InsertPages(ByteArraySource("inserted", file), count, before = 1))
        true
    } catch (expected: DocumentDamagedException) {
        false
    }

    private fun assertRefused(name: String, file: ByteArray, count: Int) = runBlocking {
        open().use { session ->
            assertWithMessage(name).that(insert(session, file, count)).isFalse()
            assertWithMessage(name).that(session.pageCount).isEqualTo(PagesDocument.WORDS.size)
            assertWithMessage(name).that(session.editState()).isEqualTo(EditState())
            assertWithMessage(name).that(session.text(PageIndex(1))).contains(PagesDocument.WORDS[1])
        }
    }

    @Test
    fun aFileThatIsNotWhatItIsSaidToBeIsRefused() {
        assertRefused("nothing", ByteArray(0), 1)
        assertRefused("no PDF", "Not a document".encodeToByteArray(), 1)
        assertRefused("fewer pages than said", pages, PagesDocument.WORDS.size + 1)
        assertRefused("more pages than said", pages, PagesDocument.WORDS.size - 1)
        assertRefused("a protected file", asset("papricot-fixtures/smoke-protected.pdf"), 1)
    }

    @Test
    fun pagesThatGoRoundInCirclesNeverStopTheEngine() {
        assertRefused(
            "a page tree with a loop",
            document(
                "<</Type/Catalog/Pages 2 0 R>>",
                "<</Type/Pages/Count 2/Kids[3 0 R 2 0 R]>>",
                "<</Type/Page/Parent 2 0 R/MediaBox[0 0 100 100]>>",
            ),
            count = 1,
        )
        // Fields and entries of the outline that are below themselves, and resources that hold themselves.
        val circles = document(
            "<</Type/Catalog/Pages 2 0 R/Outlines 6 0 R/AcroForm<</Fields[5 0 R]/DR 4 0 R>>>>",
            "<</Type/Pages/Count 1/Kids[3 0 R]>>",
            "<</Type/Page/Parent 2 0 R/MediaBox[0 0 100 100]/Resources 4 0 R/Annots[5 0 R]>>",
            "<</Font 4 0 R/XObject 4 0 R/F1 4 0 R>>",
            "<</Type/Annot/Subtype/Widget/FT/Tx/Rect[10 10 50 20]/T(a)/Parent 5 0 R/Kids[5 0 R]/DA(/F1 12 Tf)>>",
            "<</First 7 0 R/Last 7 0 R>>",
            "<</Title(a)/Parent 7 0 R/First 7 0 R/Next 7 0 R/Dest[3 0 R/Fit]>>",
        )
        runBlocking {
            open().use { session ->
                val came = insert(session, circles, count = 1)
                assertThat(session.pageCount).isEqualTo(PagesDocument.WORDS.size + if (came) 1 else 0)
                assertThat(session.text(PageIndex(0))).contains(PagesDocument.WORDS[0])
            }
        }
    }

    @Test
    fun aDamagedFileIsRefusedOrItsPagesComeIn() = runBlocking {
        val random = Random(SEED)
        var came = 0
        for (round in 0 until ROUNDS) {
            val damaged = pages.copyOf()
            repeat(random.nextInt(1, MAX_BYTES)) { damaged[random.nextInt(damaged.size)] = random.nextInt().toByte() }
            val file = if (round % CUT_EVERY == 0) damaged.copyOf(random.nextInt(1, damaged.size)) else damaged
            open().use { session ->
                val isIn = insert(session, file, PagesDocument.WORDS.size)
                if (isIn) {
                    came++
                    val _ = session.undo()
                }
                assertWithMessage("round $round").that(session.pageCount).isEqualTo(PagesDocument.WORDS.size)
                assertWithMessage("round $round").that(session.text(PageIndex(1))).contains(PagesDocument.WORDS[1])
            }
        }
        // Both happen, so both are tested.
        assertThat(came).isIn(1 until ROUNDS)
    }

    /** A PDF of [objects], numbered from 1, the first of which is its catalog. */
    private fun document(vararg objects: String): ByteArray {
        val text = StringBuilder("%PDF-1.7\n")
        val places = objects.mapIndexed { index, content ->
            text.length.also { text.append("${index + 1} 0 obj\n$content\nendobj\n") }
        }
        val table = text.length
        text.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (place in places) text.append("%010d 00000 n \n".format(java.util.Locale.ROOT, place))
        text.append("trailer\n<</Size ${objects.size + 1}/Root 1 0 R>>\nstartxref\n$table\n%%EOF\n")
        return text.toString().encodeToByteArray()
    }

    private companion object {
        const val SEED = 67
        const val ROUNDS = 150
        const val MAX_BYTES = 40
        const val CUT_EVERY = 5
    }
}
