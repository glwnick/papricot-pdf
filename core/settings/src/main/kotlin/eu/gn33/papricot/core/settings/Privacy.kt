// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.settings

/** The privacy settings the whole app follows (docs/adr/0031-privacy-controls.md). */
data class Privacy(
    /** Nothing is added to the history, and the keyboard learns nothing typed. */
    val incognito: Boolean = false,
    /** The app's windows are kept out of screenshots, screen recordings and the recents screen. */
    val hideFromScreenshots: Boolean = false,
)
