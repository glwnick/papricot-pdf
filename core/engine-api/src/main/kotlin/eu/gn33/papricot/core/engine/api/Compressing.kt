// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.api

/** How a session makes its document smaller (docs/adr/0076-compressing.md). */
interface DocumentCompressing {
    /**
     * Copies the document with its edits into [work], an empty private file, to compress it there. The session goes on as before
     * and may be closed first. The caller owns [work] and keeps it until the [Compression] is closed.
     *
     * Throws [DocumentDamagedException] if writing fails, and [IllegalStateException] if the document is not a PDF.
     */
    suspend fun startCompressing(work: WritableDocumentFile): Compression
}

/** How much smaller a document is made. */
enum class CompressionLevel {
    /** Every page looks the very same. */
    Lossless,

    /** Pictures are as sharp as screens and most printers show them. */
    Balanced,

    /** Pictures are just good enough to read. */
    Smallest,
}

/**
 * A copy of a document on its way to become smaller. Whatever the level, text stays text, and pictures of two colors, as most
 * scanned letters are, keep every pixel. A call that is cancelled leaves it usable; after one that failed it can only be closed.
 *
 * Both throw [DocumentDamagedException] if the document cannot be read, [java.io.IOException] if a file cannot be written,
 * [EngineDiedException], and [IllegalStateException] once this is closed.
 */
interface Compression : AutoCloseable {
    /** About how many bytes the document will have at [level]. */
    suspend fun estimate(level: CompressionLevel): Long

    /**
     * Writes the document at [level] into [target], an empty private file, protected as it was, checks that it opens again,
     * and returns its size, which may be no smaller than it was. What signatures the document has are broken in it.
     * It can only be closed afterwards; cancelled, it is good for no other level.
     */
    suspend fun write(level: CompressionLevel, target: WritableDocumentFile): Long

    /** Gives up what it holds; the files stay the caller's. */
    override fun close()
}
