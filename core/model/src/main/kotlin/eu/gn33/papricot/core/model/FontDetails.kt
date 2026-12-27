// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

/** What a font file says of itself: its [family] ("Noto Sans"), its [style] in it ("Bold Italic"), and how its letters look. */
data class FontDetails(val family: String, val style: String, val bold: Boolean = false, val italic: Boolean = false)
