// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Thumbnails of recent documents' first pages (ADR 0017): JPEG images in [directory], in app-private storage, each
 * named after a hash of its document's URI (never its name), at most [maxBytes] together. The least recently used
 * go first when a new one does not fit; reading one counts as using it. Android may clear the directory when it is in
 * the cache; thumbnails then come back as documents are opened. Used from one thread at a time (the IO dispatcher).
 */
class ThumbnailStore(
    private val directory: File,
    private val maxBytes: Long = MAX_BYTES,
    /** How many pixels the longer side of a thumbnail should have. */
    val imageSize: Int = DEFAULT_IMAGE_SIZE,
) {
    /** The thumbnail of [uri], if there is one; marks it as used. */
    fun find(uri: String): File? = fileFor(uri).takeIf { it.isFile }?.also { it.setLastModified(System.currentTimeMillis()) }

    /**
     * Stores [encoded] as the thumbnail of [uri], replacing an older one, then keeps the store within its size; false
     * if it cannot be written (the storage is full), leaving no part of it behind.
     */
    fun save(uri: String, encoded: ByteArray): Boolean {
        directory.mkdirs()
        val target = fileFor(uri)
        val partial = File(directory, target.name + PARTIAL_SUFFIX)
        val written = try {
            partial.writeBytes(encoded)
            partial.renameTo(target)
        } catch (expected: IOException) {
            false
        }
        if (!written) {
            partial.delete()
            return false
        }
        trim()
        return true
    }

    fun delete(uri: String) {
        fileFor(uri).delete()
    }

    fun clear() {
        directory.listFiles()?.forEach { it.delete() }
    }

    private fun trim() {
        val thumbnails = directory.listFiles { file -> file.isFile && file.name.endsWith(EXTENSION) }.orEmpty()
        val files = thumbnails.sortedByDescending { it.lastModified() }
        var total = 0L
        for (file in files) {
            total += file.length()
            if (total > maxBytes) file.delete()
        }
    }

    private fun fileFor(uri: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(uri.encodeToByteArray()).joinToString("") { "%02x".format(it) }
        return File(directory, hash + EXTENSION)
    }

    companion object {
        /** For a density of 3: a home list thumbnail fits a 56 dp square. */
        const val DEFAULT_IMAGE_SIZE: Int = 168

        /** About 400 thumbnails of a phone list's size. */
        const val MAX_BYTES: Long = 16L * 1024 * 1024
        const val EXTENSION: String = ".jpg"
        private const val PARTIAL_SUFFIX = ".partial"
    }
}
