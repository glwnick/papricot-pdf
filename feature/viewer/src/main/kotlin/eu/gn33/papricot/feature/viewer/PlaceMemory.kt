// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import eu.gn33.papricot.core.storage.DocumentHistory
import eu.gn33.papricot.feature.viewer.canvas.CameraAnchor
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * The places of the documents the viewer shows, in the [history] (docs/adr/0018-remembered-place.md). It is told of
 * changes only: once the reader has stayed at a place for a moment ([keepSettled]), when the app leaves the screen and
 * when the document closes, so the place survives even an app that is stopped without warning. Main thread only, except
 * [of].
 */
internal class PlaceMemory(private val history: DocumentHistory) {
    /** The place the history has of the document shown. */
    private var kept: ReadingPlace? = null

    /** Where the reader left the document at [uri]; the start of one the history does not know, or without a URI. */
    suspend fun of(uri: String?): ReadingPlace = uri?.let { history.place(it) }?.let(ReadingPlace::of) ?: ReadingPlace.START

    /** The history has [place] of the document shown now. */
    fun has(place: ReadingPlace) {
        kept = place
    }

    fun keep(uri: String, place: ReadingPlace) {
        if (place == kept) return
        kept = place
        history.keepPlace(uri, place.toStored())
    }

    /** Keeps the place in [document] whenever the reader has stayed there for [SETTLED_MS], until cancelled. */
    suspend fun keepSettled(uri: String, document: ShownDocument) = snapshotFlow { document.filedPlace }.collectLatest { place ->
        delay(SETTLED_MS)
        keep(uri, place)
    }

    companion object {
        const val SETTLED_MS = 1_000L
    }
}

/** Where the reader is in a document: what the screen showing it says, or said last. Main thread only. */
internal class LivePlace(openedAt: ReadingPlace) {
    private var screen: (() -> ReadingPlace)? by mutableStateOf(null)
    private var last = openedAt

    val now: ReadingPlace get() = screen?.invoke() ?: last

    /** The pages moved while no screen shows the document: the place goes with its page. */
    fun pagesMoved(pages: MovedPages) {
        if (screen != null) return
        val page = pages.of(last.anchor.page)
        last = last.copy(anchor = if (page == null) CameraAnchor(pages.nearest(last.anchor.page), 0.0) else last.anchor.copy(page = page))
    }

    /** Takes the place from [screen], which shows the document now. */
    fun follow(screen: () -> ReadingPlace) {
        this.screen = screen
    }

    /** [screen] is going; a newer one may have taken over already. */
    fun unfollow(screen: () -> ReadingPlace) {
        if (this.screen !== screen) return
        last = screen()
        this.screen = null
    }
}
