// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.gn33.papricot.core.settings.Privacy
import eu.gn33.papricot.core.settings.SettingsRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

/**
 * The privacy settings the activity applies to every screen: incognito and hiding the app from screenshots
 * (docs/adr/0031-privacy-controls.md). Belongs to the activity and starts reading when it is created, so the first
 * frame waits for it, as for the appearance.
 */
@HiltViewModel
class PrivacyViewModel internal constructor(
    privacy: Flow<Privacy>,
    private val setIncognito: suspend (Boolean) -> Unit,
) : ViewModel() {
    @Inject
    constructor(settings: SettingsRepository) : this(settings.privacy, settings::setIncognito)

    /** Null until read; settings that cannot be read leave the shipped ones, as everywhere else. */
    val privacy: StateFlow<Privacy?> = privacy
        .catch { emit(Privacy()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun turnOffIncognito() {
        viewModelScope.launch {
            try {
                setIncognito(false)
            } catch (@Suppress("SwallowedException") unwritable: IOException) {
                // The indicator stays, which says incognito is still on.
            }
        }
    }
}
