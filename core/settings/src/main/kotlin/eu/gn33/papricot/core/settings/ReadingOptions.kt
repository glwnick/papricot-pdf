// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.settings

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/**
 * Conveniences while a document is shown (ADR 0029): the volume keys turn pages ([volumeKeysTurnPages]), the screen
 * stays on ([keepScreenOn]), and the screen keeps one orientation ([orientationLock]).
 */
data class ReadingOptions(
    val volumeKeysTurnPages: Boolean = false,
    val keepScreenOn: Boolean = false,
    val orientationLock: OrientationLock = OrientationLock.Off,
)

/** The orientation the screen keeps while a document is shown, as the reader saw it when they locked it. */
enum class OrientationLock { Off, Portrait, Landscape, ReversePortrait, ReverseLandscape }

/** Where the viewer reads and keeps the reader's [ReadingOptions]: the settings, or memory in tests. */
interface ReadingOptionsStore {
    val options: Flow<ReadingOptions>

    /** Keeps the options [change] makes of the ones kept now, so changes made one after the other all stay. */
    suspend fun change(change: (ReadingOptions) -> ReadingOptions)

    /** Kept in memory only, starting from [initial]. */
    class InMemory(initial: ReadingOptions = ReadingOptions()) : ReadingOptionsStore {
        override val options = MutableStateFlow(initial)

        override suspend fun change(change: (ReadingOptions) -> ReadingOptions) {
            options.update(change)
        }
    }
}
