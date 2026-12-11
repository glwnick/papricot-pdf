// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.compose.runtime.saveable.Saver
import eu.gn33.papricot.core.storage.DocumentPlace
import eu.gn33.papricot.feature.viewer.canvas.Camera
import eu.gn33.papricot.feature.viewer.canvas.CameraAnchor
import eu.gn33.papricot.feature.viewer.canvas.Flow
import eu.gn33.papricot.feature.viewer.canvas.LayoutMode
import eu.gn33.papricot.feature.viewer.canvas.ZoomFit
import kotlin.math.max

/**
 * Where the reader is in a document (docs/adr/0018-remembered-place.md): the part on screen, and the [layout] they
 * chose, or null for the default of the screen.
 */
data class ReadingPlace(val anchor: CameraAnchor = CameraAnchor.START, val layout: LayoutMode? = null) {
    /** This place in a document that has [pageCount] pages by now: the file may have changed since. */
    fun within(
        pageCount: Int
    ): ReadingPlace = if (anchor.page < pageCount) this else copy(anchor = CameraAnchor(max(0, pageCount - 1), 0.0))

    fun toStored(): DocumentPlace =
        DocumentPlace(anchor.page, anchor.offset, anchor.centerX, anchor.topY, anchor.zoom, layout?.let(LayoutWords::write))

    companion object {
        val START = ReadingPlace()

        fun of(stored: DocumentPlace): ReadingPlace {
            val zoom = stored.zoom.coerceIn(Camera.MIN_ZOOM, Camera.MAX_ZOOM)
            val anchor = CameraAnchor(stored.page, stored.pageOffset, stored.centerX, stored.topY, zoom)
            return ReadingPlace(anchor, stored.layout?.let(LayoutWords::read))
        }
    }
}

/**
 * A [LayoutMode] as words, such as "paged two-pages cover-alone", for the database and saved state: names rather than
 * numbers, so reordering or adding to the enums never changes what a stored layout means.
 */
internal object LayoutWords {
    private const val CONTINUOUS = "continuous"
    private const val PAGED = "paged"
    private const val TWO_PAGES = "two-pages"
    private const val COVER_ALONE = "cover-alone"
    private const val RIGHT_TO_LEFT = "right-to-left"
    private const val FIT_PAGE = "fit-page"

    fun write(mode: LayoutMode): String = listOfNotNull(
        if (mode.flow == Flow.Paged) PAGED else CONTINUOUS,
        TWO_PAGES.takeIf { mode.twoPages },
        COVER_ALONE.takeIf { mode.coverAlone },
        RIGHT_TO_LEFT.takeIf { mode.rightToLeft },
        FIT_PAGE.takeIf { mode.fit == ZoomFit.Page },
    ).joinToString(" ")

    fun read(words: String): LayoutMode {
        val set = words.split(' ').toSet()
        return LayoutMode(
            flow = if (PAGED in set) Flow.Paged else Flow.Continuous,
            twoPages = TWO_PAGES in set,
            coverAlone = COVER_ALONE in set,
            rightToLeft = RIGHT_TO_LEFT in set,
            fit = if (FIT_PAGE in set) ZoomFit.Page else ZoomFit.Width,
        )
    }

    /** Saves the reader's chosen mode (null: the default for the screen) across configuration changes. */
    val ChosenSaver: Saver<LayoutMode?, String> = Saver(
        save = { mode -> mode?.let(::write).orEmpty() },
        restore = { saved -> saved.takeIf { it.isNotEmpty() }?.let(::read) },
    )
}
