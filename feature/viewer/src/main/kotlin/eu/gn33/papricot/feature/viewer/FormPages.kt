// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.WidgetId

/** The field [widget] on [page], to fill in or sign. */
internal class FieldAt(val page: Int, val widget: FormWidget)

/**
 * The fields to fill in or sign of a document of [pageCount] pages in the order a reader goes through them
 * (docs/adr/0052-field-navigation.md): page by page, and on each as [read] gives them. Pages are read as they are gone
 * through, and never again once known to have no field; once all [count] fields of the document were met, the pages
 * not read yet have none, so the end of a short form in a long document is found at once. Only used on the main thread.
 */
internal class FormPages(
    private val pageCount: Int,
    private val count: Int,
    private val read: suspend (page: Int) -> List<FormWidget>,
) {
    /** How many such fields each page read has, and all of them together. */
    private val counts = HashMap<Int, Int>()
    private var met = 0

    /**
     * The field after ([forward]) or before the one with [id] on [page]; the page's first or last if there is no such
     * field on it, or none is asked for; null at the end of the form.
     */
    suspend fun next(page: Int, id: WidgetId?, forward: Boolean): FieldAt? {
        val here = on(page)
        val index = here.indexOfFirst { it.id == id }
        val beside = if (index < 0) here.firstToMeet(forward) else here.getOrNull(if (forward) index + 1 else index - 1)
        if (beside != null) return FieldAt(page, beside)
        for (other in if (forward) page + 1 until pageCount else page - 1 downTo 0) {
            if (mayHaveFields(other)) on(other).firstToMeet(forward)?.let { return FieldAt(other, it) }
        }
        return null
    }

    /** The field [id] on [page] as it is now; null once there is no such field. */
    suspend fun field(page: Int, id: WidgetId): FieldAt? = on(page).firstOrNull { it.id == id }?.let { FieldAt(page, it) }

    private suspend fun on(page: Int): List<FormWidget> {
        val widgets = read(page).filter { it.isFillable || it.isSignable }
        met += widgets.size - (counts.put(page, widgets.size) ?: 0)
        return widgets
    }

    private fun mayHaveFields(page: Int): Boolean = counts[page]?.let { it > 0 } ?: (met < count)

    private fun List<FormWidget>.firstToMeet(forward: Boolean): FormWidget? = if (forward) firstOrNull() else lastOrNull()
}
