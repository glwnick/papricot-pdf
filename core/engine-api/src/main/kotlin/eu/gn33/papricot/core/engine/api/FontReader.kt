// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

import eu.gn33.papricot.core.model.FontDetails

/**
 * Reads the font files people add (docs/adr/0078-fonts-for-added-text.md). They come from anywhere, as documents do, so
 * only the engine opens them, in its isolated process, and the app keeps what the engine wrote, never the file itself.
 */
interface FontReader {
    /**
     * Reads the font in [source] and writes it anew into [target], an empty private file: checked, and with only what
     * drawing its letters needs. Of a file with several fonts, the first is taken. The caller keeps both files.
     *
     * Throws [java.io.IOException] if [target] cannot be written, and [EngineDiedException].
     */
    suspend fun readFont(source: DocumentSource, target: WritableDocumentFile): FontReading
}

/** Outcome of [FontReader.readFont]; the target holds a font only if it is [Usable]. */
sealed interface FontReading {
    data class Usable(val details: FontDetails) : FontReading

    /** The file is no font, not one in a format known (TrueType or OpenType), or damaged. */
    data object NoFont : FontReading

    /** The font's maker does not allow it in documents. */
    data object NotAllowed : FontReading

    /** Reading from the source failed, for example because the file went away. */
    data object ReadError : FontReading
}
