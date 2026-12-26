// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect

/** What a page shows, but for ids: its text, size, pixels, annotations, fields and links. */
internal data class ShownPage(
    val text: String,
    val size: PageSize,
    val pixels: List<Byte>,
    val annotations: List<AnnotationContent>,
    val fields: List<Triple<String, String, Rect>>,
    val links: List<Pair<Rect, LinkTarget>>,
)

internal suspend fun shown(session: DocumentSession): List<ShownPage> = List(session.pageCount) { index ->
    val page = PageIndex(index)
    val size = session.pageSize(page)
    ShownPage(
        session.text(page).trim(),
        size,
        session.render(RenderRequest.wholePage(page, size, zoom = 1f)).use { it.bytes().toList() },
        session.annotations(page).map { it.content.copy(inReplyTo = null) },
        session.formWidgets(page).map { Triple(it.name, it.value, it.bounds) },
        session.links(page).map { it.bounds to it.target },
    )
}

/** This page with its links leading where [places] says, without those to other pages. */
internal fun ShownPage.linking(places: Map<Int, Int>) = copy(
    links = links.mapNotNull { (bounds, target) ->
        val leading = target as LinkTarget.Page
        places[leading.page.value]?.let { bounds to leading.copy(page = PageIndex(it)) }
    },
)

/** Titles and pages of an outline, with what is below an entry indented. */
internal fun titles(outline: List<OutlineItem>, indent: String = ""): List<String> = outline.flatMap { item ->
    val page = (item.target as? LinkTarget.Page)?.page?.value
    listOf(indent + item.title + (page?.let { " $it" } ?: "")) + titles(item.children, "$indent-")
}
