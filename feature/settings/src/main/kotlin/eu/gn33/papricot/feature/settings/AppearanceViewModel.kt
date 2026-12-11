// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.gn33.papricot.core.settings.Appearance
import eu.gn33.papricot.core.settings.SettingsRepository
import eu.gn33.papricot.core.settings.Theme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/**
 * How the app looks, for the activity's theme. Belongs to the activity and starts reading the settings when it is
 * created, so the first frame can wait for it and never shows the app in the wrong theme
 * (docs/adr/0030-settings-about-licenses.md).
 */
@HiltViewModel
class AppearanceViewModel internal constructor(appearance: Flow<Appearance>) : ViewModel() {
    @Inject
    constructor(settings: SettingsRepository) : this(settings.appearance)

    /** Null until read; settings that cannot be read leave the shipped appearance. */
    val appearance: StateFlow<Appearance?> = appearance
        .catch { emit(Appearance()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
}

/** Whether the app is dark in this [Theme], where the system is dark if [systemIsDark]. */
fun Theme.isDark(systemIsDark: Boolean): Boolean = when (this) {
    Theme.System -> systemIsDark
    Theme.Light -> false
    Theme.Dark -> true
}
