// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.AssetFileDescriptor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.SyncFailedException
import java.security.MessageDigest
import java.util.UUID

/**
 * A document file as it was at one moment: its [size], its last change time if its provider gives one, and a hash of
 * its first and last bytes. Another app that changes the file almost always changes one of them, and reading them costs
 * two small reads whatever the file's size (docs/adr/0036-saving.md).
 */
data class FileFingerprint(val size: Long, val lastModified: Long?, val edges: String)

/** Another app changed the document since it was opened; nothing was written. */
class OriginalChangedException : IOException("The document changed since it was opened")

/**
 * Writes saved documents into the reader's files, only from a complete, checked file (docs/adr/0036-saving.md).
 * Documents are named by their content URIs, as [RecentDocuments] names them. Every call to a provider goes through
 * [askProvider].
 */
interface DocumentFiles {
    /**
     * Whether the app may write [uri]. Providers' own flags cannot tell: Android's media documents, which its picker
     * gives for files in Downloads, take writes without `FLAG_SUPPORTS_WRITE`. A provider that refuses fails [replace]
     * when it opens the file, before it changes.
     */
    suspend fun canWrite(uri: String): Boolean

    /** The name [uri]'s provider shows, or null if it gives none. */
    suspend fun nameOf(uri: String): String?

    /** What [uri] holds now; throws [IOException] or [SecurityException] if it cannot be read. */
    suspend fun fingerprint(uri: String): FileFingerprint

    /** A new empty file in private storage that a save writes into; it is kept until [remove]. */
    fun newSaveFile(): File

    /** Removes the name of [saved], a file [newSaveFile] made. */
    fun remove(saved: File)

    /**
     * Writes [saved] over [uri] if [uri] still is as [expected], reads it back to compare, and returns what [uri] holds
     * then. Throws [OriginalChangedException] if another app changed it (nothing written), or [IOException] or
     * [SecurityException] if it cannot be read or written ([uri] may then hold part of [saved], which is complete).
     */
    suspend fun replace(uri: String, saved: File, expected: FileFingerprint): FileFingerprint

    /** Writes [saved] into [uri], a document the reader just created, reads it back to compare, and returns what it holds. */
    suspend fun copy(saved: File, uri: String): FileFingerprint
}

/**
 * [DocumentFiles] of the documents providers give this app, with saves in `noBackupFilesDir/saving`, each named after
 * the object that made it, one per process: [removeLeftovers] removes those of processes that ended.
 */
class ContentDocumentFiles(context: Context, private val io: CoroutineDispatcher = Dispatchers.IO) : DocumentFiles {
    private val context = context.applicationContext
    private val resolver = context.contentResolver
    private val saving = File(context.noBackupFilesDir, SAVING_DIRECTORY)

    /** What the names of this object's saves start with. */
    private val prefix = "${UUID.randomUUID()}-"

    /**
     * Removes the saves no longer in use: those of a process that ended before it could remove them, as when Android
     * stops the app in the background while a save waits for the reader's file (docs/adr/0036-saving.md).
     */
    suspend fun removeLeftovers() = withContext(io) {
        saving.listFiles()?.filterNot { it.name.startsWith(prefix) }?.forEach { it.delete() }
        Unit
    }

    override suspend fun canWrite(uri: String): Boolean = withContext(io) { uri.toUri().let { isGranted(it) || isOwn(it) } }

    /** Android's check knows only grants, such as the picker's and those other apps send with a document. */
    private fun isGranted(uri: Uri): Boolean =
        context.checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) ==
            PackageManager.PERMISSION_GRANTED

    /** A provider of this app's own needs no grant. */
    private fun isOwn(uri: Uri): Boolean {
        val authority = uri.authority ?: return false
        return context.packageManager.resolveContentProvider(authority, 0)?.applicationInfo?.uid == Process.myUid()
    }

    override suspend fun nameOf(uri: String): String? = withContext(io) { resolver.documentName(uri.toUri()) }

    override suspend fun fingerprint(uri: String): FileFingerprint = withContext(io) { fingerprintOf(uri.toUri()) }

    private fun fingerprintOf(uri: Uri): FileFingerprint {
        val lastModified = lastModifiedOf(uri)
        val descriptor = askProvider { resolver.openAssetFileDescriptor(uri, "r") } ?: throw FileNotFoundException("No content for $uri")
        val (size, edges) = descriptor.use(::edgesOf)
        return FileFingerprint(size, lastModified, edges)
    }

    private fun lastModifiedOf(uri: Uri): Long? = try {
        askProvider {
            resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
            }
        }
    } catch (expected: IOException) {
        null
    } catch (expected: SecurityException) {
        null
    } catch (expected: IllegalArgumentException) {
        // A provider that has no such column.
        null
    }

    override fun newSaveFile(): File {
        if (!saving.isDirectory && !saving.mkdirs()) throw IOException("Cannot make $saving")
        return File(saving, "$prefix${UUID.randomUUID()}.pdf").also { if (!it.createNewFile()) throw IOException("Cannot make $it") }
    }

    override fun remove(saved: File) {
        val _ = saved.delete()
    }

    override suspend fun replace(uri: String, saved: File, expected: FileFingerprint): FileFingerprint = withContext(io) {
        val document = uri.toUri()
        if (fingerprintOf(document) != expected) throw OriginalChangedException()
        writeAndCompare(saved, document)
    }

    override suspend fun copy(saved: File, uri: String): FileFingerprint = withContext(io) { writeAndCompare(saved, uri.toUri()) }

    private fun writeAndCompare(saved: File, uri: Uri): FileFingerprint {
        val expected = FileInputStream(saved).use(::sha256)
        write(saved, uri)
        val read = askProvider { resolver.openFileDescriptor(uri, "r") } ?: throw FileNotFoundException("Cannot read $uri back")
        val actual = read.use { ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(it.fileDescriptor)).use(::sha256) }
        if (!actual.contentEquals(expected)) throw IOException("$uri does not hold what was written")
        return fingerprintOf(uri)
    }

    /** Writes what [saved] holds into [uri], replacing what it held, and flushes it to storage where it is a file. */
    private fun write(saved: File, uri: Uri) {
        val descriptor = askProvider { resolver.openFileDescriptor(uri, "rwt") } ?: throw FileNotFoundException("Cannot write $uri")
        descriptor.use { written ->
            FileOutputStream(written.fileDescriptor).let { output ->
                FileInputStream(saved).use { input -> input.copyTo(output, COPY_CHUNK_BYTES) }
                output.flush()
                try {
                    written.fileDescriptor.sync()
                } catch (expected: SyncFailedException) {
                    // Not a file on this device (a pipe to the provider): the provider stores it when it is closed.
                }
            }
        }
    }

    internal companion object {
        /** Where saves are written, in storage that is not backed up. */
        const val SAVING_DIRECTORY = "saving"

        /** How many bytes at each end of a file its fingerprint hashes. */
        const val EDGE_BYTES = 64 * 1024

        private const val COPY_CHUNK_BYTES = 64 * 1024

        private fun sha256(input: InputStream): ByteArray {
            val digest = MessageDigest.getInstance("SHA-256")
            val chunk = ByteArray(COPY_CHUNK_BYTES)
            while (true) {
                val count = input.read(chunk)
                if (count < 0) return digest.digest()
                digest.update(chunk, 0, count)
            }
        }

        /**
         * The size of what [descriptor] holds and a hash of its first and last [EDGE_BYTES]: read where they are in a
         * regular file, else by reading it all, as a pipe can only be.
         */
        fun edgesOf(descriptor: AssetFileDescriptor): Pair<Long, String> {
            val digest = MessageDigest.getInstance("SHA-256")
            val size = if (isWholeFile(descriptor)) {
                val size = descriptor.parcelFileDescriptor.statSize
                val first = readAt(descriptor.parcelFileDescriptor, 0, minOf(size, EDGE_BYTES.toLong()).toInt())
                val lastStart = maxOf(0L, size - EDGE_BYTES)
                val last = readAt(descriptor.parcelFileDescriptor, lastStart, (size - lastStart).toInt())
                digest.update(first)
                digest.update(last)
                size
            } else {
                streamedEdges(descriptor.createInputStream(), digest)
            }
            return size to digest.digest().joinToString("") { "%02x".format(it) }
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

        private fun readAt(descriptor: ParcelFileDescriptor, position: Long, length: Int): ByteArray {
            val bytes = ByteArray(length)
            var done = 0
            while (done < length) {
                val count = try {
                    Os.pread(descriptor.fileDescriptor, bytes, done, length - done, position + done)
                } catch (e: ErrnoException) {
                    throw IOException("Cannot read the document", e)
                }
                if (count <= 0) throw IOException("The document ended early")
                done += count
            }
            return bytes
        }

        /** Reads [input] to its end, hashing its first and last [EDGE_BYTES] as [edgesOf] does; returns its size. */
        private fun streamedEdges(input: InputStream, digest: MessageDigest): Long = input.use {
            val first = ByteArray(EDGE_BYTES)
            var firstCount = 0
            // The last EDGE_BYTES read, as a ring that starts at size % EDGE_BYTES once full.
            val last = ByteArray(EDGE_BYTES)
            var size = 0L
            val chunk = ByteArray(COPY_CHUNK_BYTES)
            var count = it.read(chunk)
            while (count >= 0) {
                val toFirst = minOf(count, EDGE_BYTES - firstCount)
                System.arraycopy(chunk, 0, first, firstCount, toFirst)
                firstCount += toFirst
                for (i in 0 until count) last[((size + i) % EDGE_BYTES).toInt()] = chunk[i]
                size += count
                count = it.read(chunk)
            }
            digest.update(first, 0, firstCount)
            val lastCount = minOf(size, EDGE_BYTES.toLong()).toInt()
            val start = ((size - lastCount) % EDGE_BYTES).toInt()
            for (i in 0 until lastCount) digest.update(last[(start + i) % EDGE_BYTES])
            size
        }
    }
}

/** What [document] holds now; null if it cannot be read. */
suspend fun DocumentFiles.fingerprintOrNull(document: String): FileFingerprint? = try {
    fingerprint(document)
} catch (expected: IOException) {
    null
} catch (expected: SecurityException) {
    null
}
