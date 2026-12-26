// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.PagesPlan
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.LineSegment
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabelRange
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.PageOrder
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Quad
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.WidgetId

/**
 * The pages of a [FakeDocumentEngine] session as they are now, each with its annotations, widgets and flattened boxes, and
 * what leads to them.
 */
internal data class FakePages(val pages: List<FakePage>, val outline: List<OutlineItem>, val labels: List<PageLabelRange>) {
    /**
     * These with [edit] made as the real engine makes it (docs/adr/0064-page-changes.md); new annotations and widgets get ids
     * from [newId], and pages of another document are those of [foreign].
     */
    fun after(edit: DocumentEdit.PagesEdit, plan: PagesPlan?, foreign: FakePages?, newId: () -> Int): FakePages {
        if (edit is DocumentEdit.RotatePages) {
            val turned = edit.pages.map { it.value }.toSet()
            return copy(
                pages = pages.mapIndexed { index, page ->
                    if (index in turned) (1..edit.quarterTurns).fold(page) { turning, _ -> turning.turned() } else page
                },
            )
        }
        if (foreign != null) return withInserted(foreign, checkNotNull(plan), newId)
        val order = checkNotNull(plan).order
        val made = plan.inserted.filter { it !is PagesPlan.Inserted.Moved }.map { inserted ->
            when (inserted) {
                is PagesPlan.Inserted.Copy -> CopyOf(pages[inserted.index], PageIndex(inserted.index), newId)
                else -> CopyOf(FakePage((edit as DocumentEdit.InsertBlankPage).size), original = null, newId)
            }
        }.iterator()
        val names = pages.flatMap { it.widgets }.mapTo(HashSet()) { it.name }
        val now = (0 until order.pageCount).map { index ->
            val origin = order.originOf(PageIndex(index))
            if (origin != null) pages[origin.value].withLinks(order) else made.next().make(PageIndex(index), names, order)
        }
        val firsts = if (labels.isEmpty()) emptyList() else PageLabels.of(labels, pages.size).ranges
        val shifted = plan.shifted(
            firsts.map { it.first.value }
        ).zip(firsts) { first, range -> first?.let { range.copy(first = PageIndex(it)) } }
        return FakePages(now, outline.mapNotNull { it.after(order) }, shifted.filterNotNull())
    }

    /** These with the pages of [foreign] put in as [plan] says. */
    private fun withInserted(foreign: FakePages, plan: PagesPlan, newId: () -> Int): FakePages {
        // As if empty pages were put in, which are then replaced by those copied.
        val size = foreign.pages.size
        val shifted = after(DocumentEdit.InsertBlankPage(plan.at, foreign.pages.first().size), plan, foreign = null, newId)
        val without = shifted.copy(pages = shifted.pages.subList(0, plan.at) + shifted.pages.subList(plan.at + size, shifted.pages.size))
        return FakeForeignPages(foreign, newId).insertedInto(without, plan.at)
    }

    private fun FakePage.withLinks(order: PageOrder) = copy(
        links = links.mapNotNull { link ->
            when (val target = link.target) {
                is LinkTarget.Page -> order.placeOf(target.page)?.let { link.copy(target = target.copy(page = it)) }
                else -> link
            }
        },
    )

    /** This entry where its page went; one that led to a page that is gone goes, unless there are others left below it. */
    private fun OutlineItem.after(order: PageOrder): OutlineItem? {
        val below = children.mapNotNull { it.after(order) }
        val place = (target as? LinkTarget.Page)?.let { leading -> order.placeOf(leading.page)?.let { leading.copy(page = it) } }
        val isDead = target is LinkTarget.Page && place == null
        val isEmptied = target == null && children.isNotEmpty()
        return if (below.isEmpty() && (isDead || isEmptied)) {
            null
        } else {
            copy(
                target = if (target is LinkTarget.Page) place else target,
                children = below
            )
        }
    }

    /** A page to put in: a copy of [page], which was [original], with annotations and fields of its own. */
    private class CopyOf(private val page: FakePage, private val original: PageIndex?, private val newId: () -> Int) {
        fun make(place: PageIndex, names: MutableSet<String>, order: PageOrder): FakePage {
            val ids = page.annotations.associate { it.id to AnnotationId(newId()) }
            val renamed = HashMap<String, String>()
            return page.copy(
                annotations = page.annotations.map { annotation ->
                    val replied = annotation.content.inReplyTo?.let(ids::get)
                    annotation.copy(id = ids.getValue(annotation.id), content = annotation.content.copy(inReplyTo = replied))
                },
                widgets = page.widgets.map { widget ->
                    val name = renamed.getOrPut(widget.name) {
                        generateSequence(2) { it + 1 }.map { "${widget.name} $it" }.first { it !in names }.also(names::add)
                    }
                    widget.copy(id = WidgetId(newId()), name = name, isSigned = false)
                },
                links = page.links.map { link ->
                    val target = link.target as? LinkTarget.Page ?: return@map link
                    link.copy(target = target.copy(page = if (target.page == original) place else checkNotNull(order.placeOf(target.page))))
                },
            )
        }
    }
}

/** This outline with [edit]'s entries under its heading, as the real engine adds them; null if all are there. */
internal fun List<OutlineItem>.withEntries(edit: DocumentEdit.AddOutlineEntries): List<OutlineItem>? {
    val index = indexOfLast { it.title == edit.heading }
    val present = getOrNull(index)?.children.orEmpty().map { it.title to it.target }.toSet()
    val missing = edit.entries.distinct().map { OutlineItem(it.title, LinkTarget.Page(it.page, Point(0f, 0f)), emptyList()) }
        .filter { (it.title to it.target) !in present }
    if (missing.isEmpty()) return null
    if (index < 0) {
        return this + OutlineItem(edit.heading, LinkTarget.Page(edit.entries.first().page, Point(0f, 0f)), missing)
    }
    return toMutableList().apply { set(index, get(index).let { it.copy(children = it.children + missing) }) }
}

/** This page turned a quarter to the right, with all that is on it. */
private fun FakePage.turned(): FakePage {
    val turn = QuarterTurn(size)
    return copy(
        size = PageSize(size.height, size.width),
        boxes = boxes.map { it.copy(bounds = turn.of(it.bounds)) },
        text = text.map { it.copy(bounds = turn.of(it.bounds)) },
        links = links.map { it.copy(bounds = turn.of(it.bounds)) },
        annotations = annotations.map { it.copy(content = turn.of(it.content)) },
        widgets = widgets.map { it.copy(bounds = turn.of(it.bounds)) },
    )
}

/** Where things on a page of [size] are once it is turned to the right. */
internal class QuarterTurn(private val size: PageSize) {
    fun of(point: Point) = Point(size.height - point.y, point.x)

    fun of(rect: Rect) = Rect(size.height - rect.bottom, rect.left, size.height - rect.top, rect.right)

    private fun of(quad: Quad) = Quad(of(quad.upperLeft), of(quad.upperRight), of(quad.lowerLeft), of(quad.lowerRight))

    fun of(content: AnnotationContent) = content.copy(
        bounds = of(content.bounds),
        quads = content.quads.map(::of),
        ink = content.ink.map { stroke -> stroke.map(::of) },
        vertices = content.vertices.map(::of),
        line = content.line?.let { LineSegment(of(it.start), of(it.end)) },
        outline = content.outline.map { shape -> shape.map(::of) },
        callout = content.callout?.let(::of),
    )
}
