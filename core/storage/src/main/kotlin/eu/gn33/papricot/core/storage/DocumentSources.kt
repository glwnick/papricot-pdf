// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.openUninterruptibly
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileDescriptor
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile

/** Turns a document the user chose into a [DocumentSource] for the engine. */
fun interface DocumentSources {
    /**
     * Opens [uri] for reading. The caller closes the result.
     * Throws [IOException] (including [FileNotFoundException]) or [SecurityException] if it cannot be read.
     */
    suspend fun open(uri: Uri): DocumentSource
}

/**
 * Opens `content://` URIs from any provider: the system picker's, and other apps' own. Nothing is copied when the
 * provider returns a regular file; anything else (a pipe, or a part of a larger file) is copied into a private temporary
 * file first, because the engine needs random access. That file loses its name before anything is written to it, so no
 * copy outlives the document, even if the app is stopped half way; and the copy ends when the caller is cancelled, as
 * when the user leaves a document that another app streams slowly or without end.
 */
class ContentDocumentSources(context: Context, private val io: CoroutineDispatcher = Dispatchers.IO) : DocumentSources {
    private val context = context.applicationContext

    // Calls to the provider cannot be interrupted; if the caller is cancelled meanwhile, the descriptor is closed
    // instead of leaked. Copying a stream can take long, so it looks for a cancellation itself.
    override suspend fun open(uri: Uri): DocumentSource {
        val caller = currentCoroutineContext()
        return openUninterruptibly(io, close = DocumentSource::close) {
            val name = displayName(uri)
            val descriptor = askProvider { context.contentResolver.openAssetFileDescriptor(uri, "r") }
                ?: throw FileNotFoundException("No content for $name")
            sourceOf(name, descriptor, context.cacheDir, ensureWanted = caller::ensureActive)
        }
    }

    private fun displayName(uri: Uri): String {
        val queried = try {
            askProvider {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
            }
        } catch (expected: SecurityException) {
            null
        } catch (expected: IOException) {
            null
        }
        return queried?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: FALLBACK_NAME
    }

    internal companion object {
        const val FALLBACK_NAME = "document.pdf"

        private const val COPY_CHUNK_BYTES = 64 * 1024

        /** How long a copy waits for a stream that sends nothing before it looks again whether it is still wanted. */
        private const val STREAM_WAIT_MS = 100

        /**
         * Uses [descriptor] directly if it is a regular file, otherwise copies it into [scratchDirectory], for as long
         * as [ensureWanted] does not throw. Takes ownership.
         */
        fun sourceOf(
            name: String,
            descriptor: AssetFileDescriptor,
            scratchDirectory: File,
            ensureWanted: () -> Unit = {},
        ): DocumentSource {
            if (isWholeFile(descriptor)) return FileDescriptorSource(name, descriptor.fileDescriptor, descriptor)
            return descriptor.use {
                val (writer, reader) = namelessFile(scratchDirectory)
                try {
                    writer.use { copy(descriptor, it, ensureWanted) }
                    FileDescriptorSource(name, reader.fd, reader)
                } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                    reader.close()
                    throw e
                }
            }
        }

        /** An empty file in [directory] for writing and reading, whose name is gone already: it ends with its handles. */
        private fun namelessFile(directory: File): Pair<RandomAccessFile, RandomAccessFile> {
            val file = File.createTempFile("open-", ".tmp", directory)
            try {
                val writer = RandomAccessFile(file, "rw")
                try {
                    // The engine gets this one, and can only read it.
                    return writer to RandomAccessFile(file, "r")
                } catch (e: IOException) {
                    writer.close()
                    throw e
                }
            } finally {
                file.delete()
            }
        }

        private fun copy(descriptor: AssetFileDescriptor, target: RandomAccessFile, ensureWanted: () -> Unit) {
            val chunk = ByteArray(COPY_CHUNK_BYTES)
            descriptor.createInputStream().use { input ->
                while (true) {
                    ensureWanted()
                    if (!hasInput(descriptor.fileDescriptor)) continue
                    val count = input.read(chunk)
                    if (count < 0) return
                    target.write(chunk, 0, count)
                }
            }
        }

        /** Waits a moment until reading [stream] would not wait: there is something to read, or it ended. */
        private fun hasInput(stream: FileDescriptor): Boolean {
            val poll = StructPollfd().apply {
                fd = stream
                events = OsConstants.POLLIN.toShort()
            }
            return try {
                Os.poll(arrayOf(poll), STREAM_WAIT_MS) > 0
            } catch (e: ErrnoException) {
                throw IOException("Cannot wait for the document's content", e)
            }
        }

        /** A regular file, of which [descriptor] is not only a part. */
        private fun isWholeFile(descriptor: AssetFileDescriptor): Boolean = try {
            val file = Os.fstat(descriptor.fileDescriptor)
            val length = descriptor.declaredLength
            OsConstants.S_ISREG(file.st_mode) && descriptor.startOffset == 0L &&
                (length == AssetFileDescriptor.UNKNOWN_LENGTH || length == file.st_size)
        } catch (expected: ErrnoException) {
            false
        }
    }
}

/**
 * Runs [block], a call into the app that provides a document. Whatever goes wrong there comes back to the caller, and
 * providers throw all sorts of exceptions for a document they no longer have; none of them may stop this app, so they
 * become an [IOException]. A [SecurityException] stays one: the app may not read the document (any more).
 */
internal fun <T> askProvider(block: () -> T): T = try {
    block()
} catch (e: SecurityException) {
    throw e
} catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
    throw IOException("The document's provider failed", e)
}
