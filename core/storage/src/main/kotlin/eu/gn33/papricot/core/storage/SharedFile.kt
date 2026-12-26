// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger

/**
 * A file with pages put into a document (docs/adr/0067-copying-pages-between-documents.md), read by several that finish at
 * different times: the document, which may take a step back and make it again, and the log of its unsaved edits, written
 * later. It stays open, even once its name is gone, until each that [share]d it and the one that made it closed it.
 */
class SharedFile private constructor(name: String, access: RandomAccessFile) : FileDescriptorSource(name, access.fd, access) {
    private val holders = AtomicInteger(1)

    /** Opens [file]; throws [java.io.IOException] if it cannot be read. */
    constructor(file: File) : this(file.name, RandomAccessFile(file, "r"))

    /** This file for one more, who closes it too; only while it is open. */
    fun share(): SharedFile {
        val before = holders.getAndUpdate { if (it == 0) 0 else it + 1 }
        check(before > 0) { "$name is closed" }
        return this
    }

    override fun close() {
        if (holders.decrementAndGet() == 0) super.close()
    }
}
