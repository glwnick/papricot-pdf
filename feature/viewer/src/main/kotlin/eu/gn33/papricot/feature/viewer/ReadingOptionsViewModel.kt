// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.gn33.papricot.core.settings.ReadingOptions
import eu.gn33.papricot.core.settings.ReadingOptionsStore
import eu.gn33.papricot.core.settings.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

/**
 * The reader's options while a document is shown (ADR 0029): volume keys, the screen staying on, and its orientation,
 * changed in the reading options sheet. Belongs to the activity and starts reading the settings when it is created, so
 * a locked orientation is known before a document shows.
 */
@HiltViewModel
class ReadingOptionsViewModel internal constructor(private val store: ReadingOptionsStore) : ViewModel() {
    @Inject
    constructor(settings: SettingsRepository) : this(settings.readingOptions)

    /** The options the app ships with until the settings are read, and if they cannot be. */
    val options: StateFlow<ReadingOptions> = store.options
        .catch { emit(ReadingOptions()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ReadingOptions())

    /**
     * Keeps the options [change] makes of the ones kept, as the reader changed them; a change made before the one
     * before it is saved builds on it.
     */
    fun change(change: (ReadingOptions) -> ReadingOptions) {
        viewModelScope.launch {
            try {
                store.change(change)
            } catch (@Suppress("SwallowedException") unwritable: IOException) {
                // The settings stay as they were, and so does the sheet: the reader sees that the choice did not take.
            }
        }
    }
}
