// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.model.Link
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect

/**
 * What `contents.pdf` contains (written by `tools/fixtures/make_contents.py`), so [DocumentEngineContract] can check that
 * an engine reads links and the outline, and the [FakeDocument] twin the fake engine opens.
 *
 * Six A5 pages; the first has the [LINKS], and the [OUTLINE] is nested. Places are written as explicit and named
 * destinations of several kinds.
 */
object ContentsDocument {
    const val ASSET: String = "papricot-fixtures/contents.pdf"

    const val PAGE_COUNT: Int = 6

    /** The web address of a link and of an outline entry. */
    const val WEB_ADDRESS: String = "https://example.org/a?b=c"

    private val INTRODUCTION = LinkTarget.Page(PageIndex(1), Point(40f, 95f))

    /** A destination that gives only a height counts as at the page's left edge. */
    private val METHODS = LinkTarget.Page(PageIndex(2), Point(0f, 145f))

    val LINKS: List<Link> = listOf(
        INTRODUCTION,
        METHODS,
        LinkTarget.Page(PageIndex(PAGE_COUNT - 1)),
        LinkTarget.External(WEB_ADDRESS),
        // Written without its scheme.
        LinkTarget.External("https://www.example.com/page"),
        LinkTarget.External("javascript:alert(1)"),
    ).mapIndexed { index, target ->
        val top = 83f + 30f * index
        Link(Rect(40f, top, 240f, top + 16f), target)
    }

    val OUTLINE: List<OutlineItem> = listOf(
        OutlineItem(
            "1 Introduction",
            INTRODUCTION,
            listOf(OutlineItem("1.1 Purpose", LinkTarget.Page(PageIndex(1), Point(0f, 345f)))),
        ),
        OutlineItem(
            "2 Methods – Überblick",
            METHODS,
            listOf(
                OutlineItem(
                    "2.1 Details",
                    LinkTarget.Page(PageIndex(3)),
                    listOf(OutlineItem("2.1.1 A figure", LinkTarget.Page(PageIndex(4), Point(100f, 195f)))),
                ),
            ),
        ),
        OutlineItem("Website", LinkTarget.External(WEB_ADDRESS)),
        OutlineItem("Notes", target = null),
    )

    /** A [FakeDocument] with the same pages, links and outline as `contents.pdf`. */
    val fake: FakeDocument = FakeDocument(
        pages = List(PAGE_COUNT) { FakePage(size = PageSize(420f, 595f), links = if (it == 0) LINKS else emptyList()) },
        outline = OUTLINE,
    )
}
