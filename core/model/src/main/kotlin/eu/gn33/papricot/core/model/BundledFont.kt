// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.model

/** A font family that comes with the app, for text written on pages (docs/adr/0078-fonts-for-added-text.md). */
enum class BundledFont(val family: String) {
    Sans("Noto Sans"),
    Serif("Noto Serif"),
    Mono("Noto Sans Mono"),
}
