// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.PagesChange
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.feature.viewer.canvas.PageIds
import eu.gn33.papricot.feature.viewer.canvas.PagePreviews
import eu.gn33.papricot.feature.viewer.canvas.PageRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What shows the pages of [document] or keeps something of them, each of which follows them as they move. */
internal class ShownPages(
    val document: ShownDocument,
    val renderer: PageRenderer<*>,
    val previews: PagePreviews<*>,
    val sizes: PageSizeReader,
    val bookmarks: DocumentBookmarks,
    val thumbnail: KeptThumbnail,
)

/**
 * Has what shows a document follow the changes made to it (docs/adr/0065-following-pages.md), from [start] on. Only used on
 * the main thread, where [scope] runs its coroutines.
 */
internal class ShownChanges(private val scope: CoroutineScope, private val trace: TraceSections) : ShowsChanges {
    private var shown: ShownPages? = null
    private var labels: Job? = null

    /** [shown] is on screen now. */
    fun start(shown: ShownPages) {
        this.shown = shown
        shown.document.readSizes = shown.sizes.known()
    }

    /** [session] for everything that reads the document's pages by number. */
    fun settled(session: DocumentSession): DocumentSession = SettledSession(session) { shown?.document?.changes?.pageMoves }

    override fun redraw(result: EditResult) {
        if (result.hiddenDataRemoved) {
            // It may have been on the pages too (docs/adr/0080-redaction.md), and nothing kept of them outlives it.
            shown?.document?.run { contents.pagesMoved(MovedPages(changes.pageIds, changes.pageIds)) }
            shown?.previews?.forgetPages()
            shown?.thumbnail?.tookOut()
        }
        shown?.renderer?.redrawTraced(result, scope, trace)
    }

    override fun pagesMoved(change: PagesChange, before: PageIds, now: PageIds) {
        val shown = shown ?: return
        val pages = MovedPages(before, now)
        shown.sizes.pagesMoved(change)
        // The images of a turned page show it as it was, and none of the new ones covers them for sure.
        val turned = change.turned.mapTo(HashSet()) { it.value }
        shown.renderer.movePages(shown.sizes.known()) { page -> pages.of(page)?.takeUnless { it in turned } }
        shown.previews.forgetPages()
        shown.thumbnail.tookOut()
        shown.bookmarks.pagesMoved(pages, now)
        shown.document.pagesMoved(pages, shown.sizes)
        readLabels()
    }

    override suspend fun saved(target: String, now: PageIds) {
        val shown = shown ?: return
        shown.bookmarks.saved(target, now)
        shown.thumbnail.saved(target)
    }

    /** Reads the page labels, which are numbers until then; again, if pages move meanwhile. */
    fun readLabels() {
        val document = shown?.document ?: return
        labels?.cancel()
        labels = scope.launch {
            val read = document.changes.session.pageLabelsOrNumbers() ?: return@launch
            document.changes.pageMoves.awaitStay()
            document.pageLabels = read
        }
    }
}

/** The document's page labels; page numbers if they cannot be read, since they are only a convenience; null once it is closed. */
private suspend fun DocumentSession.pageLabelsOrNumbers(): PageLabels? = try {
    pageLabels()
} catch (expected: DocumentDamagedException) {
    PageLabels.numbers(pageCount)
} catch (expected: EngineDiedException) {
    // The renderer reports it.
    null
}
