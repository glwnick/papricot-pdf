// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.feature.viewer.canvas.PageIds

/**
 * This edit, asked for while the pages were [then], for the pages [now]: an edit that waited for one that moved pages still
 * goes to the page it was meant for (docs/adr/0065-following-pages.md). Null if that page is gone, and for a change of the
 * pages themselves, which was chosen looking at others.
 */
internal fun DocumentEdit.following(then: PageIds, now: PageIds): DocumentEdit? = when {
    then === now || then.hasSamePagesAs(now) -> this
    this is DocumentEdit.PageEdit -> now.follow(page.value, then)?.let { on(PageIndex(it)) }
    this is DocumentEdit.PagesEdit -> null
    this is DocumentEdit.AddOutlineEntries -> {
        val kept = entries.mapNotNull { entry -> now.follow(entry.page.value, then)?.let { entry.copy(page = PageIndex(it)) } }
        if (kept.isEmpty()) null else copy(entries = kept)
    }
    this is DocumentEdit.MarkForRedaction -> {
        val kept = areas.mapNotNull { area -> now.follow(area.page.value, then)?.let { area.copy(page = PageIndex(it)) } }
        if (kept.isEmpty()) null else copy(areas = kept)
    }
    else -> this
}

private fun DocumentEdit.PageEdit.on(page: PageIndex): DocumentEdit.PageEdit = when (this) {
    is DocumentEdit.AddAnnotation -> copy(page = page)
    is DocumentEdit.AddStamp -> copy(page = page)
    is DocumentEdit.ChangeAnnotation -> copy(page = page)
    is DocumentEdit.DeleteAnnotations -> copy(page = page)
    is DocumentEdit.MoveAnnotations -> copy(page = page)
    is DocumentEdit.RestyleAnnotations -> copy(page = page)
    is DocumentEdit.EraseInk -> copy(page = page)
    is DocumentEdit.FlattenAnnotations -> copy(page = page)
    is DocumentEdit.FillField -> copy(page = page)
    is DocumentEdit.ChooseOptions -> copy(page = page)
    is DocumentEdit.ToggleField -> copy(page = page)
}
