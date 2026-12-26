// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId

/**
 * Copies pages from one document to another as the real engine does (docs/adr/0067-copying-pages-between-documents.md):
 * with the annotations, fields, links and entries of the outline that belong to them, and ids from [newId].
 */
internal class FakeForeignPages(private val from: FakePages, private val newId: () -> Int) {
    /** [chosen] pages as a document of their own. */
    fun extracted(chosen: List<PageIndex>): FakePages {
        val places = chosen.withIndex().associate { (index, page) -> page to PageIndex(index) }
        return FakePages(copies(chosen, places) { it }, from.outline.flatMap { it.leadingTo(places) }, emptyList())
    }

    /** [into] with all pages after its own, and their outline below an entry [title] if there is one. */
    fun addedTo(into: FakePages, title: String?): FakePages {
        val at = into.pages.size
        val added = insertedInto(into, at)
        if (title == null) return added
        val own = added.outline.drop(into.outline.size)
        return added.copy(outline = into.outline + OutlineItem(title, LinkTarget.Page(PageIndex(at)), own))
    }

    /** [into] with all pages put before the one at [at]. */
    fun insertedInto(into: FakePages, at: Int): FakePages {
        val places = from.pages.indices.associate { PageIndex(it) to PageIndex(at + it) }
        val taken = into.pages.flatMap { it.widgets }.mapTo(HashSet()) { it.name.substringBefore('.') }
        val renamed = HashMap<String, String>()
        val copies = copies(places.keys.toList(), places) { name ->
            val top = name.substringBefore('.')
            val own = renamed.getOrPut(top) {
                (sequenceOf(top) + generateSequence(2) { it + 1 }.map { "$top $it" }).first(taken::add)
            }
            own + name.removePrefix(top)
        }
        val outline = into.outline.toMutableList()
        val after = at + from.pages.size
        val next = outline.indexOfFirst { item -> (item.firstPage() ?: -1) >= after }
        outline.addAll(if (next < 0) outline.size else next, from.outline.flatMap { it.leadingTo(places) })
        return into.copy(pages = into.pages.subList(0, at) + copies + into.pages.subList(at, into.pages.size), outline = outline)
    }

    /** The page this entry leads to, or, for one that leads nowhere, the first one below it. */
    private fun OutlineItem.firstPage(): Int? =
        if (target == null) children.firstOrNull()?.firstPage() else (target as? LinkTarget.Page)?.page?.value

    private fun copies(chosen: List<PageIndex>, places: Map<PageIndex, PageIndex>, nameOf: (String) -> String): List<FakePage> =
        chosen.map { index ->
            val page = from.pages[index.value]
            val ids = page.annotations.associate { it.id to AnnotationId(newId()) }
            page.copy(
                annotations = page.annotations.map { annotation ->
                    val content = annotation.content.copy(inReplyTo = annotation.content.inReplyTo?.let(ids::get))
                    annotation.copy(id = ids.getValue(annotation.id), content = content)
                },
                widgets = page.widgets.map { it.copy(id = WidgetId(newId()), name = nameOf(it.name), isSigned = false) },
                links = page.links.mapNotNull { it.leadingTo(places) },
            )
        }

    private fun Link.leadingTo(places: Map<PageIndex, PageIndex>): Link? {
        val leading = target as? LinkTarget.Page ?: return this
        return places[leading.page]?.let { copy(target = leading.copy(page = it)) }
    }

    /** This entry on the copy of its page, or those below it if that stays behind; a heading stays with any below it. */
    private fun OutlineItem.leadingTo(places: Map<PageIndex, PageIndex>): List<OutlineItem> {
        val below = children.flatMap { it.leadingTo(places) }
        val leading = target as? LinkTarget.Page
        val place = leading?.let { places[it.page] }
        return when {
            place != null -> listOf(copy(target = leading.copy(page = place), children = below))
            target == null && below.isNotEmpty() -> listOf(copy(children = below))
            else -> below
        }
    }
}
