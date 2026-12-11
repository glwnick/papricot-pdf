// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.settings

/** Whether the app's own screens are light or dark; documents keep their colors either way (docs/design.md section 3.3). */
enum class Theme {
    /** As the system is set. */
    System,
    Light,
    Dark,
}

/** How the app itself looks. */
data class Appearance(
    val theme: Theme = Theme.System,
    /** Colors from the wallpaper on Android 12 and newer, rather than the app's own. */
    val wallpaperColors: Boolean = true,
)
