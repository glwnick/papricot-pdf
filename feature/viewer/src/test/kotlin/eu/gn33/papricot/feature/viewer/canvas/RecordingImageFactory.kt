// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import eu.gn33.papricot.core.engine.api.RenderedPixels

/** Makes each image a text with its size, and remembers how many were made and which were freed. */
internal class RecordingImageFactory : ImageFactory<String> {
    var made = 0
        private set
    val freed = mutableListOf<String>()

    /** Runs while an image is being made. */
    var whileMaking: () -> Unit = {}

    override fun create(pixels: RenderedPixels): String {
        made++
        whileMaking()
        return "${pixels.width}x${pixels.height}"
    }

    override fun free(image: String) {
        freed += image
    }
}
