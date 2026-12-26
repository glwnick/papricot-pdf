// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentSource
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The logs of unsaved edits (docs/adr/0037-unsaved-edits.md) in [directory], in app-private storage outside backups,
 * one per document, named after a hash of its URI (never its name), in [EditLogFormat], and beside each the files whose
 * pages its steps put in, as the reader's may be gone when the steps are made again. [appVersion] tells the
 * installed app apart from any other, before or after an update: the engine of another may number new objects
 * otherwise, so its logs are not replayed. It is asked for once, when a log is first read or written, off the main
 * thread.
 *
 * Steps are added only to a log started in this process, so nothing is ever added after a step a crash cut short.
 * Reading and writing happen on one thread at a time; [delete] and [clear] may come from another.
 */
class UnsavedEditStore(private val directory: File, appVersion: () -> Long) {
    private val appVersion by lazy(appVersion)

    /** The documents whose logs this process started, and may add to. */
    private val started: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** The edits kept for [uri], or null if there are none or they cannot be read. */
    fun read(uri: String): KeptEdits? {
        val file = fileFor(uri)
        val log = try {
            file.inputStream().use { input -> EditLogFormat.read(input, ::held) }
        } catch (expected: IOException) {
            null
        } ?: return null
        // Two URIs with one hash would be a wonder, but a log of another document is never one of this.
        if (log.header.uri != uri) return null
        return KeptEdits(log.header.fingerprint, sameVersion = log.header.appVersion == appVersion, log.steps)
    }

    /** Whether there is a log for [uri]. */
    fun holds(uri: String): Boolean = fileFor(uri).isFile

    /**
     * Starts the log of [uri], made to the file whose content has [fingerprint], with [steps], replacing any; on a failure
     * (the storage is full) the old one is gone and there is none.
     */
    fun start(uri: String, fingerprint: FileFingerprint, steps: List<EditStep>) {
        val target = fileFor(uri)
        val partial = File(directory, target.name + PARTIAL_SUFFIX)
        val before = heldFor(uri)
        started += uri
        try {
            if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot make $directory")
            FileOutputStream(partial).use { output ->
                output.write(EditLogFormat.header(EditLogFormat.Header(uri, fingerprint, appVersion)))
                for (step in steps) output.write(EditLogFormat.step(step) { hold(uri, it) })
                output.fd.sync()
            }
            if (!partial.renameTo(target)) throw IOException("Cannot name $target")
            before.forEach { it.delete() }
        } catch (expected: IOException) {
            partial.delete()
            delete(uri)
        }
    }

    /** Adds [step] to the log of [uri] that this process started; nothing if there is none. */
    fun add(uri: String, step: EditStep) {
        val file = fileFor(uri)
        if (uri !in started || !file.isFile) return
        try {
            FileOutputStream(file, true).use { output ->
                output.write(EditLogFormat.step(step) { hold(uri, it) })
                output.fd.sync()
            }
        } catch (expected: IOException) {
            // A log that misses a step would restore something else: none is better.
            delete(uri)
        }
    }

    fun delete(uri: String) {
        started -= uri
        fileFor(uri).delete()
        heldFor(uri).forEach { it.delete() }
    }

    fun clear() {
        started.clear()
        directory.listFiles()?.forEach { it.delete() }
    }

    /** Copies [source] beside the log of [uri], and returns the copy's name. */
    private fun hold(uri: String, source: DocumentSource): String {
        val copy = File(directory, "${hashOf(uri)}-${UUID.randomUUID()}$HELD_EXTENSION")
        FileOutputStream(copy).use { output ->
            val chunk = ByteArray(COPY_CHUNK_BYTES)
            var position = 0L
            while (position < source.size) {
                val count = source.read(position, chunk, 0, chunk.size)
                if (count <= 0) throw IOException("${source.name} ended early")
                output.write(chunk, 0, count)
                position += count
            }
            output.fd.sync()
        }
        return copy.name
    }

    /** The file held as [name]; one that is gone is empty, so the step that needs it cannot be made again. */
    private fun held(name: String): DocumentSource = try {
        SharedFile(File(directory, name))
    } catch (expected: IOException) {
        ByteArraySource(name, ByteArray(0))
    }

    private fun heldFor(uri: String): List<File> {
        val start = "${hashOf(uri)}-"
        return directory.listFiles { file -> file.name.startsWith(start) }.orEmpty().toList()
    }

    private fun fileFor(uri: String): File = File(directory, hashOf(uri) + EXTENSION)

    private fun hashOf(uri: String): String =
        MessageDigest.getInstance("SHA-256").digest(uri.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        /** The folder in no-backup storage that holds the logs. */
        const val FOLDER: String = "unsaved-edits"
        private const val EXTENSION = ".edits"
        private const val PARTIAL_SUFFIX = ".partial"
        private const val HELD_EXTENSION = ".pdf"
        private const val COPY_CHUNK_BYTES = 64 * 1024
    }
}
