// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

/** Where the settings screen leads. */
class SettingsNavigation(
    val back: () -> Unit,
    val fonts: () -> Unit,
    val signatures: () -> Unit,
    val certificates: () -> Unit,
    val crashReports: () -> Unit,
    val about: () -> Unit,
)

/** Where About leads. */
class AboutNavigation(val back: () -> Unit, val license: () -> Unit, val thirdPartyLicenses: () -> Unit)
