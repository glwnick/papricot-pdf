// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FontReader
import eu.gn33.papricot.core.engine.api.FontReading
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.model.FontDetails
import java.io.IOException

/** A [FontReader] without fonts: it reads the files [fileOf] makes, small ones in one go, and refuses others as the engine does. */
class FakeFontReader : FontReader {
    /** Thrown for every file, if set. */
    var failure: Exception? = null

    override suspend fun readFont(source: DocumentSource, target: WritableDocumentFile): FontReading {
        failure?.let { throw it }
        val file = ByteArray(source.size.toInt())
        try {
            val _ = source.read(0, file, 0, file.size)
        } catch (expected: IOException) {
            return FontReading.ReadError
        }
        val lines = file.decodeToString().lines()
        if (lines.first() != MARK) return FontReading.NoFont
        target.write(0, file, 0, file.size)
        return FontReading.Usable(FontDetails(lines[1], lines[2], lines[3].toBoolean(), lines[4].toBoolean()))
    }

    companion object {
        private const val MARK = "a font"

        fun fileOf(details: FontDetails): ByteArray =
            listOf(MARK, details.family, details.style, details.bold, details.italic).joinToString("\n").encodeToByteArray()
    }
}
