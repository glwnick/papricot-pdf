// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.gn33.papricot.core.settings.ReadingColors
import eu.gn33.papricot.core.settings.ReadingColorsStore
import eu.gn33.papricot.core.settings.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

/**
 * The colors the reader has pages drawn in (ADR 0025), changed in the reading mode sheet. Belongs to the activity, like
 * the viewer's ViewModel, and starts reading the settings when it is created, so the colors are known before a document
 * shows: its first page is drawn in them.
 */
@HiltViewModel
class ReadingColorsViewModel internal constructor(private val store: ReadingColorsStore) : ViewModel() {
    @Inject
    constructor(settings: SettingsRepository) : this(settings.readingColors)

    /** Null until read from the settings; settings that cannot be read leave the document's own colors. */
    val colors: StateFlow<ReadingColors?> = store.colors
        .catch { emit(ReadingColors()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * Keeps the colors the reader chose, as [change] makes them of the kept ones; pages already rendered are only drawn
     * again in them.
     */
    fun choose(change: (ReadingColors) -> ReadingColors) {
        viewModelScope.launch {
            try {
                store.change(change)
            } catch (@Suppress("SwallowedException") unwritable: IOException) {
                // The settings stay as they were, and so do the pages: the reader sees that the choice did not take.
            }
        }
    }
}
