// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import androidx.lifecycle.ViewModel

/**
 * Belongs to one viewer screen (its navigation entry) and tells when that screen is gone for good: [onCleared] runs
 * when the entry leaves the back stack, but not when the activity is recreated (ADR 0013).
 */
class ViewerScreenViewModel : ViewModel() {
    /** Runs once, when the screen is gone. */
    internal var onLeft: (() -> Unit)? = null

    override fun onCleared() {
        onLeft?.invoke()
        onLeft = null
    }
}
