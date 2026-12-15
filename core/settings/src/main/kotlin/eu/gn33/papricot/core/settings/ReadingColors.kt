// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** How the pages of documents are colored for reading (ADR 0025); the app's own theme is a separate choice. */
enum class ReadingMode {
    /** The document's own colors. */
    Original,
    Night,
    Sepia,

    /** The reader's own [CustomColors]. */
    Custom,
}

/** The paper and ink of the custom reading mode, as opaque ARGB colors. */
data class CustomColors(val paper: Int, val ink: Int) {
    init {
        require(paper ushr ALPHA_SHIFT == OPAQUE && ink ushr ALPHA_SHIFT == OPAQUE) { "Colors must be opaque: $this" }
    }

    private companion object {
        const val ALPHA_SHIFT = 24
        const val OPAQUE = 0xFF
    }
}

/** The reader's reading mode, and the colors of the custom one; null [custom] colors are the app's default ones. */
data class ReadingColors(val mode: ReadingMode = ReadingMode.Original, val custom: CustomColors? = null)

/** Where the viewer reads and keeps the reader's [ReadingColors]: the settings, or memory in tests. */
interface ReadingColorsStore {
    val colors: Flow<ReadingColors>

    /** Keeps what [change] makes of what is kept now, so changes made one after the other all stay. */
    suspend fun change(change: (ReadingColors) -> ReadingColors)

    /** Kept in memory only, starting from [initial]. */
    class InMemory(initial: ReadingColors = ReadingColors()) : ReadingColorsStore {
        override val colors = MutableStateFlow(initial)

        override suspend fun change(change: (ReadingColors) -> ReadingColors) {
            colors.update(change)
        }
    }
}
