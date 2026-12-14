// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.gn33.papricot.core.settings.Annotating
import eu.gn33.papricot.core.settings.AnnotatingStore
import eu.gn33.papricot.core.settings.SettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

/**
 * How the reader annotates (docs/adr/0038-annotate-mode.md): with a stylus only or fingers too, and how each tool draws,
 * changed from annotate mode's tool bar. Belongs to the activity, like the reading options.
 */
@HiltViewModel
class AnnotatingViewModel internal constructor(private val store: AnnotatingStore) : ViewModel() {
    @Inject
    constructor(settings: SettingsRepository) : this(settings.annotating)

    /** What the app ships with until the settings are read, and if they cannot be. */
    val annotating: StateFlow<Annotating> = store.annotating
        .catch { emit(Annotating()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Annotating())

    /** Keeps what [change] makes of what is kept; a change made before the one before it is saved builds on it. */
    fun change(change: (Annotating) -> Annotating) {
        viewModelScope.launch {
            try {
                store.change(change)
            } catch (@Suppress("SwallowedException") unwritable: IOException) {
                // The settings stay as they were, and so does the tool bar: the reader sees that the choice did not take.
            }
        }
    }
}
