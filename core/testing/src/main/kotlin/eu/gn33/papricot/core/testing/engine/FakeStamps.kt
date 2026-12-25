// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.Stamp
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind

/**
 * Stamps as the fake makes them: over the whole box they are placed in, which is as large as fits, whatever their
 * proportions; a picture only if its bytes start as a PNG's or a JPEG's do.
 */
internal object FakeStamps {
    fun contentOf(edit: DocumentEdit.AddStamp): AnnotationContent {
        val stamp = edit.stamp
        val (color, text) = when (stamp) {
            is Stamp.Words -> stamp.color to listOf(stamp.title, stamp.detail).filter { it.isNotEmpty() }.joinToString("\n")
            is Stamp.Picture -> {
                requirePicture(stamp.image)
                null to ""
            }
            is Stamp.Signature -> {
                requirePicture(stamp.image)
                null to listOf(stamp.title, stamp.date).filter { it.isNotEmpty() }.joinToString("\n")
            }
        }
        return AnnotationContent(AnnotationKind.Stamp, edit.bounds, color = color, text = text, author = edit.author).normalized()
    }

    private fun requirePicture(image: ByteArray) =
        require(image.startsWith(PNG) || image.startsWith(JPEG)) { "Not a picture" }

    private fun ByteArray.startsWith(prefix: ByteArray) = size > prefix.size && prefix.indices.all { this[it] == prefix[it] }

    private val PNG = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)
    private val JPEG = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
}
