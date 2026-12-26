// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Correspondence
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.SaveReport
import eu.gn33.papricot.core.model.Annotation
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageOrder
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/**
 * How every [DocumentEngine] moves, turns, deletes, copies and adds pages (docs/adr/0064-page-changes.md), checked against
 * `pages.pdf` ([PagesDocument]).
 *
 * Subclass it once per engine, like [DocumentEditingContract]: the fake on the JVM, MuPDF in process and across
 * processes in instrumented tests.
 */
@Suppress("TooManyFunctions")
abstract class DocumentPagesContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** A new source with the content of `pages.pdf`. */
    protected abstract fun pagesSource(): DocumentSource

    /** Where the files saved go. */
    protected abstract fun scratchDirectory(): File

    /** Runs after each test once its sources are closed. */
    protected open fun verifyAfterTest() = Unit

    protected val engine: DocumentEngine by lazy { createEngine() }

    private val closeables = mutableListOf<AutoCloseable>()

    private fun <T : AutoCloseable> kept(closeable: T): T = closeable.also(closeables::add)

    @After
    fun closeAndVerify() {
        closeables.asReversed().forEach { it.close() }
        verifyAfterTest()
    }

    private suspend fun open(): DocumentSession = kept(engine.openOrFail(kept(pagesSource())))

    @Test
    fun theDocumentIsAsDescribed() = runTest {
        val shown = shown(open())
        assertThat(shown.pages.map { it.text }).isEqualTo(PagesDocument.WORDS)
        assertThat(shown.pages.map { it.size }).isEqualTo(PagesDocument.SIZES)
        assertThat(shown.labels).isEqualTo(PagesDocument.LABELS)
        assertThat(shown.pages.map { page -> page.links.map { (it.target as LinkTarget.Page).page.value } })
            .isEqualTo(PagesDocument.fake.pages.map { page -> page.links.map { (it.target as LinkTarget.Page).page.value } })
        assertThat(shown.pages.map { page -> page.widgets.map { it.name } })
            .isEqualTo(PagesDocument.fake.pages.map { page -> page.widgets.map { it.name } })
        assertThat(shown.outline.map { it.title }).containsExactly("First", "Part two", "Last").inOrder()
    }

    @Test
    fun movedPagesKeepAllTheyHaveAndAllThatLeadsToThem() = runTest {
        val moves = listOf(
            DocumentEdit.MovePages(pages(4), before = 0),
            DocumentEdit.MovePages(pages(0, 6), before = 4),
            DocumentEdit.MovePages(pages(0, 1, 2), before = 7),
            DocumentEdit.MovePages(pages(3), before = 7),
            DocumentEdit.MovePages(pages(5, 6), before = 1),
        )
        for (move in moves) {
            val session = open()
            val before = shown(session)
            val result = session.edit(move)
            val change = checkNotNull(result.pages)
            assertThat(change.turned).isEmpty()
            assertThat(change.order.isUnchanged).isFalse()
            assertThat(result.outlineChanged).isTrue()
            assertThat(result.state.canUndo).isTrue()
            assertThat(result.state.savesInFull).isFalse()
            val after = shown(session)
            assertShowsPages(after, before, change.order, "$move")
            assertThat(after.outline).isEqualTo(before.outline.map { it.after(change.order) })
            session.close()
        }
    }

    @Test
    fun labelsStayWithTheirPlace() = runTest {
        val session = open()
        session.edit(DocumentEdit.InsertBlankPage(before = 1, PageSize(100f, 100f)))
        assertThat(shown(session).labels).containsExactly("i", "ii", "iii", "1", "2", "3", "A-1", "A-2").inOrder()
        session.edit(DocumentEdit.DeletePages(pages(0, 1, 2)))
        assertThat(shown(session).labels).containsExactly("1", "2", "3", "A-1", "A-2").inOrder()
        session.undo()
        session.undo()
        assertThat(shown(session).labels).isEqualTo(PagesDocument.LABELS)
    }

    @Test
    fun turnedPagesTurnWithAllOnThem() = runTest {
        for (turns in 1..3) {
            val session = open()
            val before = shown(session)
            val result = session.edit(DocumentEdit.RotatePages(pages(2, 4), turns))
            val change = checkNotNull(result.pages)
            assertThat(change.order.isUnchanged).isTrue()
            assertThat(change.turned).containsExactly(PageIndex(2), PageIndex(4)).inOrder()
            val after = shown(session)
            assertThat(after.pages.map { it.text }).isEqualTo(before.pages.map { it.text })
            assertThat(after.outline.map { it.title }).isEqualTo(before.outline.map { it.title })
            for (index in PagesDocument.SIZES.indices) {
                val turned = if (index == 2 || index == 4) turns else 0
                val (size, box) = turned(PagesDocument.SIZES[index], PagesDocument.BOXES[index].bounds, turned)
                assertThat(after.pages[index].size).isEqualTo(size)
                assertColor(session, index, center(box), PagesDocument.BOXES[index].color)
                val widgets = before.pages[index].widgets.map { turned(PagesDocument.SIZES[index], it.bounds, turned).second }
                assertThat(after.pages[index].widgets.map { it.bounds }).comparingElementsUsing(NEAR).containsExactlyElementsIn(widgets)
            }
            session.close()
        }
    }

    @Test
    fun deletedPagesTakeWhatLeadsToThemWithThem() = runTest {
        val session = open()
        val before = shown(session)
        val result = session.edit(DocumentEdit.DeletePages(pages(3, 4)))
        val change = checkNotNull(result.pages)
        assertThat(session.pageCount).isEqualTo(5)
        assertThat(result.state.savesInFull).isTrue()
        val after = shown(session)
        assertShowsPages(after, before, change.order, "deleted")
        // The heading has nothing left below it, and leads nowhere itself.
        assertThat(after.outline.map { it.title }).containsExactly("First", "Last").inOrder()
        assertThat((after.outline.last().target as LinkTarget.Page).page).isEqualTo(PageIndex(4))
        assertThat(after.pages.first().links).hasSize(1)
        // The field shown on a page that stays goes on being filled in there.
        val email = after.pages[1].widgets.single { it.name == PagesDocument.EMAIL }
        session.edit(DocumentEdit.FillField(PageIndex(1), email.id, "new@example.org"))
        assertThat(widget(session, 1, PagesDocument.EMAIL).value).isEqualTo("new@example.org")

        session.undo()
        val undone = session.undo()
        assertThat(checkNotNull(undone.pages).order).isEqualTo(change.order.inverse())
        assertThat(undone.state.savesInFull).isFalse()
        assertThat(shown(session)).isEqualTo(before)
        val redone = session.redo()
        assertThat(redone.pages).isEqualTo(change)
        assertThat(shown(session)).isEqualTo(after)
    }

    @Test
    fun aHeadingWithEntriesLeftBelowItStays() = runTest {
        val session = open()
        session.edit(DocumentEdit.DeletePages(pages(0, 3)))
        val outline = session.outline()
        assertThat(outline.map { it.title }).containsExactly("Part two", "Last").inOrder()
        assertThat(outline.first().children.map { it.title }).containsExactly("Fifth")
        assertThat((outline.first().children.single().target as LinkTarget.Page).page).isEqualTo(PageIndex(2))
    }

    @Test
    fun everyPageButOneCanBeDeleted() = runTest {
        for (left in listOf(0, 3, 6)) {
            val session = open()
            session.edit(DocumentEdit.DeletePages(PagesDocument.WORDS.indices.filter { it != left }.map(::PageIndex)))
            assertThat(session.pageCount).isEqualTo(1)
            assertThat(shown(session).pages.single().text).isEqualTo(PagesDocument.WORDS[left])
            assertColor(session, 0, center(PagesDocument.BOXES[left].bounds), PagesDocument.BOXES[left].color)
            session.close()
        }
    }

    @Test
    fun whatCannotBeDoneIsRefusedAndChangesNothing() = runTest {
        val session = open()
        val before = shown(session)
        val edits = listOf(
            DocumentEdit.DeletePages(PagesDocument.WORDS.indices.map(::PageIndex)),
            DocumentEdit.DeletePages(pages(7)),
            DocumentEdit.RotatePages(pages(7), 1),
            DocumentEdit.DuplicatePages(pages(0, 7)),
            DocumentEdit.MovePages(pages(0), before = 8),
            DocumentEdit.InsertBlankPage(before = 8, PageSize(100f, 100f)),
        )
        for (edit in edits) {
            assertThrowsSuspending<IllegalArgumentException> { session.edit(edit) }
            assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        }
        assertThat(shown(session)).isEqualTo(before)
    }

    @Test
    fun aMoveToWhereThePagesAreIsNoStep() = runTest {
        val session = open()
        assertThat(session.edit(DocumentEdit.MovePages(pages(2, 3), before = 3)).changedAnything).isFalse()
        assertThat(session.editState()).isEqualTo(EditState.Unchanged)
    }

    @Test
    fun aPageThatIsGoneIsOutsideTheDocument() = runTest {
        val session = open()
        session.edit(DocumentEdit.DeletePages(pages(6)))
        assertThrowsSuspending<IllegalArgumentException> { session.text(PageIndex(6)) }
        assertThrowsSuspending<IllegalArgumentException> { session.pageSizes(PageIndex(0), 7) }
        session.undo()
        assertThat(session.text(PageIndex(6)).trim()).isEqualTo(PagesDocument.WORDS[6])
    }

    @Test
    fun copiedPagesFollowTheLastOfThemAndHaveFieldsOfTheirOwn() = runTest {
        val session = open()
        val before = shown(session)
        val result = session.edit(DocumentEdit.DuplicatePages(pages(1, 4)))
        val order = checkNotNull(result.pages).order
        assertThat(order.toIntArray().toList()).containsExactly(0, 1, 2, 3, 4, PageOrder.NEW, PageOrder.NEW, 5, 6).inOrder()
        val after = shown(session)
        assertShowsPages(after, before, order, "copied")
        assertThat(
            checkNotNull(result.pages).copiedIds
        ).containsAtLeastElementsIn(after.pages.subList(5, 7).flatMap { page -> page.widgets.map { it.id.value } })
        for ((copy, original) in listOf(5 to 1, 6 to 4)) {
            assertThat(after.pages[copy].text).isEqualTo(before.pages[original].text)
            assertThat(after.pages[copy].size).isEqualTo(before.pages[original].size)
            assertColor(session, copy, center(PagesDocument.BOXES[original].bounds), PagesDocument.BOXES[original].color)
            assertThat(
                after.pages[copy].widgets.map { it.bounds to it.value }
            ).isEqualTo(before.pages[original].widgets.map { it.bounds to it.value })
        }
        assertThat(after.pages[5].widgets.map { it.name }).containsExactly("name 2", "email 2").inOrder()
        assertThat(after.pages[6].widgets.map { it.name }).containsExactly("email 3", "agree 2", "address.city 2").inOrder()
        assertThat(after.pages.flatMap { page -> page.widgets.map { it.id } }).containsNoDuplicates()

        session.edit(DocumentEdit.FillField(PageIndex(5), widget(session, 5, "email 2").id, "copy@example.org"))
        session.edit(DocumentEdit.ToggleField(PageIndex(4), widget(session, 4, PagesDocument.CHECKBOX).id))
        assertThat(widget(session, 1, PagesDocument.EMAIL).value).isEqualTo("ann@example.org")
        assertThat(widget(session, 4, PagesDocument.EMAIL).value).isEqualTo("ann@example.org")
        assertThat(widget(session, 5, "email 2").value).isEqualTo("copy@example.org")
        assertThat(widget(session, 6, "agree 2").isOn).isTrue()
        repeat(3) { session.undo() }
        assertThat(shown(session)).isEqualTo(before)
    }

    @Test
    fun copiedAnnotationsAreChangedByThemselves() = runTest {
        val session = open()
        val before = shown(session)
        session.edit(DocumentEdit.DuplicatePages(pages(2)))
        val originals = session.annotations(PageIndex(2))
        val copies = session.annotations(PageIndex(3))
        assertThat(originals).isEqualTo(before.pages[2].annotations)
        assertThat(copies.map { it.content.copy(inReplyTo = null) }).isEqualTo(originals.map { it.content.copy(inReplyTo = null) })
        assertThat(copies.map { it.id }).containsNoneIn(originals.map { it.id })
        val note = copies.single { it.content.text == "A note" }
        assertThat(copies.single { it.content.text == "A reply" }.content.inReplyTo).isEqualTo(note.id)

        val square = copies.single { it.content.kind == AnnotationKind.Square }
        session.edit(DocumentEdit.DeleteAnnotations(PageIndex(3), listOf(square.id)))
        assertThat(session.annotations(PageIndex(2))).isEqualTo(originals)
        assertThat(session.annotations(PageIndex(3))).hasSize(2)
    }

    @Test
    fun anEmptyPageGoesAnywhere() = runTest {
        for (place in listOf(0, 3, 4, 7)) {
            val session = open()
            val before = shown(session)
            val result = session.edit(DocumentEdit.InsertBlankPage(place, PageSize(420f, 595f)))
            val after = shown(session)
            assertShowsPages(after, before, checkNotNull(result.pages).order, "blank at $place")
            assertThat(after.pages[place].size).isEqualTo(PageSize(420f, 595f))
            assertThat(after.pages[place].text).isEmpty()
            assertColor(session, place, Point(200f, 300f), FakePage.WHITE)
            session.close()
        }
    }

    @Test
    fun editsOfPagesAndOnThemAreUndoneAndMadeAgainInTurn() = runTest {
        val session = open()
        val states = mutableListOf(shown(session))
        val edits = listOf(
            DocumentEdit.AddAnnotation(PageIndex(3), SQUARE),
            DocumentEdit.MovePages(pages(3), before = 0),
            DocumentEdit.AddAnnotation(PageIndex(0), SQUARE.copy(bounds = Rect(100f, 100f, 120f, 120f))),
            DocumentEdit.RotatePages(pages(0, 1), 1),
            DocumentEdit.DeletePages(pages(5, 2)),
            DocumentEdit.DuplicatePages(pages(0)),
            DocumentEdit.AddAnnotation(PageIndex(1), SQUARE),
            DocumentEdit.InsertBlankPage(before = 6, PageSize(100f, 100f)),
        )
        for (edit in edits) {
            session.edit(edit)
            states += shown(session)
        }
        for (state in states.dropLast(1).asReversed()) {
            session.undo()
            assertThat(shown(session)).isEqualTo(state)
        }
        assertThat(session.editState().canUndo).isFalse()
        for (state in states.drop(1)) {
            session.redo()
            assertThat(shown(session)).isEqualTo(state)
        }
    }

    @Test
    fun aSavedDocumentHasThePagesAsTheyWere() = runTest {
        val session = open()
        session.edit(DocumentEdit.MovePages(pages(6), before = 1))
        session.edit(DocumentEdit.RotatePages(pages(1, 2), 1))
        val moved = shown(session)
        val (report, file) = save(session)
        assertThat(report.incremental).isTrue()
        assertThat(shown(session)).isEqualTo(moved)
        assertThat(shown(reopened(file))).isEqualTo(moved)

        session.edit(DocumentEdit.DeletePages(pages(4)))
        session.edit(DocumentEdit.DuplicatePages(pages(2)))
        val deleted = shown(session)
        val (second, written) = save(session)
        assertThat(second.incremental).isFalse()
        assertThat(session.pageCount).isEqualTo(7)
        assertThat(shown(session)).isEqualTo(deleted)
        val opened = reopened(written)
        assertThat(opened.info.pageCount).isEqualTo(7)
        assertThat(opened.info.metadata.title).isEqualTo("Pages")
        assertThat(shown(opened)).isEqualTo(deleted)
    }

    private suspend fun save(session: DocumentSession): Pair<SaveReport, File> {
        val path = File.createTempFile("pages-", ".pdf", scratchDirectory())
        kept(AutoCloseable { path.delete() })
        val access = RandomAccessFile(path, "rw")
        return session.save(FileDescriptorFile(path.name, access.fd, access)) to path
    }

    private suspend fun reopened(path: File): DocumentSession {
        val access = RandomAccessFile(path, "r")
        return kept(engine.openOrFail(kept(FileDescriptorSource(path.name, access.fd, access))))
    }

    /** What a reader sees of a page, but for its pixels. */
    private data class ShownPage(
        val text: String,
        val size: PageSize,
        val annotations: List<Annotation>,
        val widgets: List<FormWidget>,
        val links: List<Link>,
    )

    private data class Shown(val pages: List<ShownPage>, val outline: List<OutlineItem>, val labels: List<String>)

    private suspend fun shown(session: DocumentSession): Shown {
        val labels = session.pageLabels()
        val pages = List(session.pageCount) { index ->
            val page = PageIndex(index)
            val words = session.text(page).lineSequence().firstOrNull { it.startsWith("Page") }.orEmpty().trim()
            ShownPage(words, session.pageSize(page), session.annotations(page), session.formWidgets(page), session.links(page))
        }
        assertThat(session.pageSizes(PageIndex(0), session.pageCount)).isEqualTo(pages.map { it.size })
        return Shown(pages, session.outline(), List(session.pageCount) { labels.label(PageIndex(it)) })
    }

    /** That every page [after] that is not new is one of [before], where [order] says, with its links where their pages went. */
    private fun assertShowsPages(after: Shown, before: Shown, order: PageOrder, what: String) {
        assertThat(after.pages).hasSize(order.pageCount)
        for (index in after.pages.indices) {
            val origin = order.originOf(PageIndex(index)) ?: continue
            val expected = before.pages[origin.value].run {
                copy(links = links.mapNotNull { link -> link.target.after(order)?.let { link.copy(target = it) } })
            }
            assertWithMessage("$what: page ${index + 1}").that(after.pages[index]).isEqualTo(expected)
        }
    }

    private fun LinkTarget.after(order: PageOrder): LinkTarget? = when (this) {
        is LinkTarget.Page -> order.placeOf(page)?.let { copy(page = it) }
        else -> this
    }

    private fun OutlineItem.after(order: PageOrder): OutlineItem =
        copy(target = target?.after(order), children = children.map { it.after(order) })

    private suspend fun widget(session: DocumentSession, page: Int, name: String): FormWidget =
        session.formWidgets(PageIndex(page)).single { it.name == name }

    private suspend fun assertColor(session: DocumentSession, page: Int, at: Point, color: Int) {
        val index = PageIndex(page)
        session.render(RenderRequest.wholePage(index, session.pageSize(index), zoom = 1f)).use { image ->
            val start = at.y.toInt() * image.rowBytes + at.x.toInt() * BYTES_PER_PIXEL
            val bytes = image.bytes()
            for ((channel, shift) in listOf(16, 8, 0).withIndex()) {
                val difference = abs((bytes[start + channel].toInt() and BYTE) - (color shr shift and BYTE))
                assertWithMessage("page ${page + 1} at $at, channel $channel").that(difference).isAtMost(COLOR_TOLERANCE)
            }
        }
    }

    private companion object {
        const val BYTES_PER_PIXEL = 4
        const val BYTE = 0xFF
        const val COLOR_TOLERANCE = 3
        const val PLACE_TOLERANCE = 0.02f
        val SQUARE = AnnotationContent(AnnotationKind.Square, Rect(20f, 60f, 60f, 100f), color = 0xCC0000)

        val NEAR = Correspondence.from<Rect, Rect>(
            { actual, expected ->
                val differences = listOf(
                    actual.left - expected.left,
                    actual.top - expected.top,
                    actual.right - expected.right,
                    actual.bottom - expected.bottom,
                )
                differences.all { abs(it) <= PLACE_TOLERANCE }
            },
            "is near",
        )

        fun pages(vararg indexes: Int) = indexes.map(::PageIndex)

        fun center(rect: Rect) = Point((rect.left + rect.right) / 2, (rect.top + rect.bottom) / 2)

        /** The size of a page of [size] and the place of [rect] on it after [turns] quarter turns to the right. */
        fun turned(size: PageSize, rect: Rect, turns: Int): Pair<PageSize, Rect> = (1..turns).fold(size to rect) { (now, place), _ ->
            PageSize(now.height, now.width) to QuarterTurn(now).of(place)
        }
    }
}
