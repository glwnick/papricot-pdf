// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.PageAreaKind
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.CoroutineScope

/** The text blocks of a page, in points, or null if they cannot be read (ADR 0016). */
fun interface TextBlocksSource {
    suspend fun blocksOf(page: Int): List<Rect>?
}

/** Text blocks of [session]'s pages for smart zoom (ADR 0016), so a second double tap on a page answers at once. */
class TextBlocks(session: DocumentSession, scope: CoroutineScope) : TextBlocksSource {
    private val pages = RecentPages(scope) { session.areas(it, PageAreaKind.TextBlocks) }

    override suspend fun blocksOf(page: Int): List<Rect>? = pages.of(page)
}
