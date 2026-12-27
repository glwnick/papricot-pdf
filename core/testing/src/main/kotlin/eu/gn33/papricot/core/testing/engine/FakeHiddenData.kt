// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.PageChange
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect

/**
 * What a fake document holds besides what its pages show, as the real engine finds and removes it
 * (docs/adr/0075-removing-hidden-data.md): its [metadata], the comments and links on its [pages], and what is [listed] with it.
 * What the next save [leavesBehind] counts as an earlier version too.
 */
internal data class FakeHiddenData(
    val pages: List<FakePage>,
    val metadata: DocumentMetadata,
    val listed: Map<HiddenData, Int>,
    val leavesBehind: Boolean = false,
) {
    fun found(): Map<HiddenData, Int> = HiddenData.entries.associateWith { kind ->
        when (kind) {
            HiddenData.Comments -> pages.sumOf { page -> page.annotations.count { isComment(it.content.kind) && it.content.state == null } }
            HiddenData.Links -> pages.sumOf { it.links.size }
            HiddenData.Details -> if (metadata == DocumentMetadata()) 0 else 1
            HiddenData.EarlierVersions -> (listed[kind] ?: 0) + if (leavesBehind) 1 else 0
            else -> listed[kind] ?: 0
        }
    }.filterValues { it > 0 }

    /** This without [kinds], and without earlier versions, which the next save leaves out whatever goes. */
    fun without(kinds: Set<HiddenData>) = FakeHiddenData(
        pages.map { page ->
            page.copy(
                annotations = page.annotations.filterNot { annotation ->
                    val isFile = annotation.content.kind == AnnotationKind.FileAttachment
                    val isComment = isComment(annotation.content.kind) && !FakePageTexts.isPageText(annotation)
                    if (isFile) HiddenData.Attachments in kinds else isComment && HiddenData.Comments in kinds
                },
                links = if (HiddenData.Links in kinds) emptyList() else page.links,
            )
        },
        if (HiddenData.Details in kinds) DocumentMetadata() else metadata,
        listed - kinds - HiddenData.EarlierVersions,
    )

    /** The pages that differ from those of [other], whole. */
    fun changesFrom(other: FakeHiddenData): List<PageChange> = pages.indices.filter { pages[it] != other.pages[it] }.map { index ->
        PageChange(PageIndex(index), listOf(Rect(0f, 0f, pages[index].size.width, pages[index].size.height)))
    }

    private fun isComment(kind: AnnotationKind) = when (kind) {
        AnnotationKind.FileAttachment, AnnotationKind.PageText, AnnotationKind.Redact -> false
        else -> true
    }
}
