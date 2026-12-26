// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.OpenFailure
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.PageIndex
import kotlinx.coroutines.Deferred
import java.io.IOException
import kotlin.math.min

/**
 * Opens documents off the main thread for [ViewerViewModel] (docs/adr/0010-startup.md): reads the file, opens it in
 * [engine] and reads the sizes of the pages around the reader's place, handing what it opened to an [OpenResources] that may be closed at
 * any moment. The steps are named in system traces through [trace].
 */
internal class DocumentOpener(private val engine: DocumentEngine, private val trace: TraceSections) {
    /** Off the main thread: reads the document and opens it, with [password], at [place], which is read meanwhile. */
    suspend fun readAndOpen(
        opening: OpenResources,
        request: DocumentRequest,
        password: DocumentPassword?,
        place: Deferred<ReadingPlace>,
    ): OpenOutcome {
        val source = try {
            trace.section(TRACE_READ_SOURCE) { request.open() }
        } catch (expected: IOException) {
            null
        } catch (expected: SecurityException) {
            null
        }
        return when {
            source == null -> OpenOutcome.Failed(ViewerUiState.Failed.Reason.ReadError)
            !opening.adopt(source) -> OpenOutcome.Abandoned
            else -> openInEngine(opening, source, password, place)
        }
    }

    /** Off the main thread: opens [source] in the engine and reads the sizes of the pages around [place]. */
    suspend fun openInEngine(
        opening: OpenResources,
        source: DocumentSource,
        password: DocumentPassword?,
        place: Deferred<ReadingPlace>,
    ): OpenOutcome =
        when (val result = engine.open(source, password)) {
            is OpenResult.Opened ->
                if (opening.adopt(result.session)) firstPages(source, result.session, place.await()) else OpenOutcome.Abandoned
            OpenResult.PasswordRequired -> OpenOutcome.NeedsPassword(source.name, wrongPassword = false)
            OpenResult.IncorrectPassword -> OpenOutcome.NeedsPassword(source.name, wrongPassword = true)
            is OpenResult.Failed -> OpenOutcome.Failed(
                when (result.reason) {
                    OpenFailure.Unreadable -> ViewerUiState.Failed.Reason.Unreadable
                    OpenFailure.ReadError -> ViewerUiState.Failed.Reason.ReadError
                    OpenFailure.EngineDied -> ViewerUiState.Failed.Reason.EngineStopped
                },
            )
        }

    private suspend fun firstPages(source: DocumentSource, session: DocumentSession, remembered: ReadingPlace): OpenOutcome = try {
        val pageCount = session.info.pageCount
        val place = remembered.within(pageCount)
        val count = min(pageCount, FIRST_SIZES)
        val start = (place.anchor.page - SIZES_BEFORE_PLACE).coerceIn(0, pageCount - count)
        val sizes = trace.section(TRACE_PAGE_SIZES) { session.pageSizes(PageIndex(start), count) }
        OpenOutcome.Ready(source.name, source.size, session, place, FirstSizes(start, sizes))
    } catch (expected: DocumentDamagedException) {
        OpenOutcome.Failed(ViewerUiState.Failed.Reason.Unreadable)
    } catch (expected: EngineDiedException) {
        OpenOutcome.Failed(ViewerUiState.Failed.Reason.EngineStopped)
    }

    companion object {
        /** Trace sections of opening a document (docs/adr/0010-startup.md). */
        const val TRACE_READ_SOURCE = "Papricot.readSource"
        const val TRACE_PAGE_SIZES = "Papricot.pageSizes"

        /** Pages whose size is read before the document is shown: far more than any screen holds at zoom 1. */
        const val FIRST_SIZES = 64

        /** How many of them are before the page the document opens at, for a reader who scrolls back at once. */
        const val SIZES_BEFORE_PLACE = 16
    }
}
