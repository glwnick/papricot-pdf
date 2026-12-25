// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.buildlogic

/**
 * Files of libraries that no package takes in, where several would clash: their licenses, which the app shows itself, and
 * BouncyCastle's module files and the texts of a part of it that is never used.
 */
internal val unpackagedResources = setOf(
    "/META-INF/{AL2.0,LGPL2.1}",
    "/META-INF/LICENSE*.md",
    "/META-INF/versions/*/OSGI-INF/MANIFEST.MF",
    "/org/bouncycastle/**.properties",
)
