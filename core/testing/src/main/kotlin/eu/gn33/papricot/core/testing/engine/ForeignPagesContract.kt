// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageOrder
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * How every [DocumentEngine] copies pages from one document to another (docs/adr/0067-copying-pages-between-documents.md),
 * checked against `pages.pdf` ([PagesDocument]).
 */
@Suppress("TooManyFunctions")
abstract class ForeignPagesContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** A new source with the content of `pages.pdf`. */
    protected abstract fun pagesSource(): DocumentSource

    /** Where the files written go. */
    protected abstract fun scratchDirectory(): File

    /** Runs after each test once its sources are closed. */
    protected open fun verifyAfterTest() = Unit

    private val engine: DocumentEngine by lazy { createEngine() }
    private val closeables = mutableListOf<AutoCloseable>()

    private fun <T : AutoCloseable> kept(closeable: T): T = closeable.also(closeables::add)

    @After
    fun closeAndVerify() {
        closeables.asReversed().forEach { it.close() }
        verifyAfterTest()
    }

    private suspend fun open(): DocumentSession = kept(engine.openOrFail(kept(pagesSource())))

    private suspend fun extract(session: DocumentSession, vararg pages: Int): File {
        val path = File.createTempFile("extracted-", ".pdf", scratchDirectory())
        kept(AutoCloseable { path.delete() })
        RandomAccessFile(path, "rw").use { access ->
            session.extractPages(pages.map(::PageIndex), FileDescriptorFile(path.name, access.fd, access))
        }
        return path
    }

    private fun sourceOf(path: File): DocumentSource {
        val access = RandomAccessFile(path, "r")
        return kept(FileDescriptorSource(path.name, access.fd, access))
    }

    private suspend fun openFile(path: File): DocumentSession = kept(engine.openOrFail(sourceOf(path)))

    /** What a page shows, but for ids: its text, size, pixels, annotations, fields and links. */
    private data class Shown(
        val text: String,
        val size: PageSize,
        val pixels: List<Byte>,
        val annotations: List<AnnotationContent>,
        val fields: List<Triple<String, String, Rect>>,
        val links: List<Pair<Rect, LinkTarget>>,
    )

    private suspend fun shown(session: DocumentSession): List<Shown> = List(session.pageCount) { index ->
        val page = PageIndex(index)
        val size = session.pageSize(page)
        Shown(
            session.text(page).trim(),
            size,
            session.render(RenderRequest.wholePage(page, size, zoom = 1f)).use { it.bytes().toList() },
            session.annotations(page).map { it.content.copy(inReplyTo = null) },
            session.formWidgets(page).map { Triple(it.name, it.value, it.bounds) },
            session.links(page).map { it.bounds to it.target },
        )
    }

    /** This page with its links leading where [places] says, without those to other pages. */
    private fun Shown.linking(places: Map<Int, Int>) = copy(
        links = links.mapNotNull { (bounds, target) ->
            val leading = target as LinkTarget.Page
            places[leading.page.value]?.let { bounds to leading.copy(page = PageIndex(it)) }
        },
    )

    /** Titles and pages of an outline, with what is below an entry indented. */
    private fun titles(outline: List<OutlineItem>, indent: String = ""): List<String> = outline.flatMap { item ->
        val page = (item.target as? LinkTarget.Page)?.page?.value
        listOf(indent + item.title + (page?.let { " $it" } ?: "")) + titles(item.children, "$indent-")
    }

    @Test
    fun extractedPagesAreADocumentOfTheirOwn() = runTest {
        val session = open()
        val before = shown(session)
        val extracted = openFile(extract(session, 0, 2, 4))
        assertThat(extracted.info.repaired).isFalse()
        val places = mapOf(0 to 0, 2 to 1, 4 to 2)
        assertThat(shown(extracted)).isEqualTo(places.keys.map { before[it].linking(places) })
        assertThat(titles(extracted.outline())).containsExactly("First 0", "Part two", "-Fifth 2").inOrder()
        assertThat(List(3) { extracted.pageLabels().label(PageIndex(it)) }).containsExactly("1", "2", "3").inOrder()
        val notes = extracted.annotations(PageIndex(1))
        val note = notes.single { it.content.text == "A note" }
        assertThat(notes.single { it.content.text == "A reply" }.content.inReplyTo).isEqualTo(note.id)
        // The document they come from is as it was.
        assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        assertThat(shown(session)).isEqualTo(before)
    }

    @Test
    fun pagesAreExtractedInTheOrderGivenAndAsTheyAreNow() = runTest {
        val session = open()
        session.edit(DocumentEdit.RotatePages(listOf(PageIndex(6)), 1))
        session.edit(DocumentEdit.AddAnnotation(PageIndex(6), SQUARE))
        session.edit(DocumentEdit.DeletePages(listOf(PageIndex(0))))
        val before = shown(session)
        val state = session.editState()
        val extracted = openFile(extract(session, 5, 1))
        assertThat(shown(extracted)).isEqualTo(listOf(before[5], before[1]))
        assertThat(titles(extracted.outline())).containsExactly("Last 0")
        assertThat(session.editState()).isEqualTo(state)
        session.undo()
        assertThat(session.pageCount).isEqualTo(PagesDocument.WORDS.size)
    }

    @Test
    fun insertedPagesBringWhatIsOnThem() = runTest {
        val file = extract(open(), 1, 2, 4, 5)
        val alone = shown(openFile(file))
        for (place in listOf(0, 3, 7)) {
            val session = open()
            val before = shown(session)
            val result = session.edit(DocumentEdit.InsertPages(sourceOf(file), count = 4, before = place))
            val order = checkNotNull(result.pages).order
            val expected = (0..6).toMutableList().apply { addAll(place, List(4) { PageOrder.NEW }) }
            assertThat(order.toIntArray().toList()).isEqualTo(expected)
            assertThat(result.outlineChanged).isTrue()
            val after = shown(session)
            val old = (0..6).associateWith { if (it < place) it else it + 4 }
            assertThat(after.filterIndexed { index, _ -> index !in place until place + 4 }).isEqualTo(before.map { it.linking(old) })
            val new = (0..3).associateWith { it + place }
            // The names are taken; those of one field stay those of one.
            val renamed = mapOf("name" to "name 2", "email" to "email 2", "agree" to "agree 2", "address.city" to "address 2.city")
            val copies = alone.map { page ->
                page.linking(new).copy(fields = page.fields.map { (name, value, bounds) -> Triple(renamed.getValue(name), value, bounds) })
            }
            assertWithMessage("at $place").that(after.subList(place, place + 4)).isEqualTo(copies)
            val ids = new.values.flatMap { page ->
                session.annotations(PageIndex(page)).map { it.id.value } + session.formWidgets(PageIndex(page)).map { it.id.value }
            }
            assertThat(checkNotNull(result.pages).copiedIds).containsAtLeastElementsIn(ids)

            assertThat(session.undo().pages?.order).isEqualTo(order.inverse())
            assertThat(shown(session)).isEqualTo(before)
            session.redo()
            assertThat(shown(session)).isEqualTo(after)
            session.close()
        }
    }

    @Test
    fun entriesOfTheOutlineGoWhereThePagesDo() = runTest {
        val file = extract(open(), 3, 6)
        suspend fun outlineWith(place: Int): List<String> {
            val session = open()
            session.edit(DocumentEdit.InsertPages(sourceOf(file), count = 2, before = place))
            return titles(session.outline())
        }
        assertThat(outlineWith(0))
            .containsExactly("Part two", "-Fourth 0", "Last 1", "First 2", "Part two", "-Fourth 5", "-Fifth 6", "Last 8").inOrder()
        assertThat(outlineWith(4))
            .containsExactly("First 0", "Part two", "-Fourth 3", "-Fifth 6", "Part two", "-Fourth 4", "Last 5", "Last 8").inOrder()
        assertThat(outlineWith(7))
            .containsExactly("First 0", "Part two", "-Fourth 3", "-Fifth 4", "Last 6", "Part two", "-Fourth 7", "Last 8").inOrder()
    }

    @Test
    fun insertedFieldsAreFilledInByThemselves() = runTest {
        val file = extract(open(), 1, 4)
        val session = open()
        session.edit(DocumentEdit.InsertPages(sourceOf(file), count = 2, before = 7))
        val email = session.formWidgets(PageIndex(7)).single { it.name == "email 2" }
        session.edit(DocumentEdit.FillField(PageIndex(7), email.id, "new@example.org"))
        // The field is shown on both pages put in, and it is another one than the document's.
        val values = listOf(1, 4, 7, 8).map { page ->
            session.formWidgets(PageIndex(page)).single { it.name.startsWith("email") }.value
        }
        assertThat(values).containsExactly("ann@example.org", "ann@example.org", "new@example.org", "new@example.org").inOrder()
        val box = session.formWidgets(PageIndex(8)).single { it.name == "agree 2" }
        session.edit(DocumentEdit.ToggleField(PageIndex(8), box.id))
        assertThat(session.formWidgets(PageIndex(4)).single { it.name == "agree" }.isOn).isTrue()
        assertThat(session.formWidgets(PageIndex(8)).single { it.name == "agree 2" }.isOn).isFalse()
    }

    @Test
    fun aDocumentWithInsertedPagesIsSaved() = runTest {
        val file = extract(open(), 1, 2, 3, 4)
        val session = open()
        session.edit(DocumentEdit.InsertPages(sourceOf(file), count = 4, before = 2))
        session.edit(DocumentEdit.AddAnnotation(PageIndex(3), SQUARE))
        val shown = shown(session)
        val outline = titles(session.outline())
        val path = File.createTempFile("inserted-", ".pdf", scratchDirectory())
        kept(AutoCloseable { path.delete() })
        val access = RandomAccessFile(path, "rw")
        session.save(FileDescriptorFile(path.name, access.fd, access))
        assertThat(shown(session)).isEqualTo(shown)
        val opened = openFile(path)
        assertThat(shown(opened)).isEqualTo(shown)
        assertThat(titles(opened.outline())).isEqualTo(outline)
    }

    @Test
    fun whatCannotBeInsertedIsRefusedAndChangesNothing() = runTest {
        val file = extract(open(), 1, 2)
        val session = open()
        assertThrowsSuspending<IllegalArgumentException> {
            session.edit(DocumentEdit.InsertPages(sourceOf(file), count = 2, before = 8))
        }
        assertThrowsSuspending<DocumentDamagedException> {
            session.edit(DocumentEdit.InsertPages(sourceOf(file), count = 3, before = 0))
        }
        for (bytes in listOf(ByteArray(0), "No PDF at all".encodeToByteArray())) {
            val edit = DocumentEdit.InsertPages(ByteArraySource("nothing", bytes), count = 1, before = 0)
            assertThrowsSuspending<DocumentDamagedException> { session.edit(edit) }
        }
        assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        assertThat(session.pageCount).isEqualTo(7)
        assertThrowsSuspending<IllegalArgumentException> { extract(session, 7) }
        assertThrowsSuspending<IllegalArgumentException> { extract(session, 1, 1) }
        assertThrowsSuspending<IllegalArgumentException> { extract(session) }
    }

    private companion object {
        val SQUARE = AnnotationContent(AnnotationKind.Square, Rect(20f, 60f, 60f, 100f), color = 0xCC0000)
    }
}
