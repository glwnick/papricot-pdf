// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FontReader
import eu.gn33.papricot.core.engine.api.FontReading
import eu.gn33.papricot.core.model.FontDetails
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.DigestInputStream
import java.security.MessageDigest

/** A font the user added. Its [id] is made of the font itself, so the same one always has the same. */
data class ImportedFont(val id: String, val details: FontDetails)

/** Outcome of [ImportedFonts.add]. */
sealed interface FontAdded {
    /** It is among the fonts now; [isNew] if it was not before. */
    data class Kept(val font: ImportedFont, val isNew: Boolean) : FontAdded

    /** It is not, for this reason, which is never [FontReading.Usable]. */
    data class Refused(val reason: FontReading) : FontAdded
}

/**
 * The fonts the user added for text written on pages (docs/adr/0078-fonts-for-added-text.md), in the private [folder]. What
 * is kept is what the engine's [reader] wrote, never the file that was picked. A font counts once its details are written,
 * the last step of adding it, so an app stopped half way leaves only a file that [load] removes.
 */
class ImportedFonts(
    private val folder: File,
    private val reader: FontReader,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val turns = Mutex()
    private var isTidied = false
    private val shown = MutableStateFlow<List<ImportedFont>?>(null)

    /** The fonts by name, null until [load]ed. */
    val all: StateFlow<List<ImportedFont>?> = shown.asStateFlow()

    /** Reads which fonts there are. The first time, also removes what was left of others. */
    suspend fun load() = change {
        if (!isTidied) tidy()
        isTidied = true
    }

    /** Adds the font in [source]. Throws [IOException] if it cannot be stored, and what [FontReader.readFont] does. */
    suspend fun add(source: DocumentSource): FontAdded = change {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("No folder for fonts")
        val written = File.createTempFile("adding", TEMPORARY, folder)
        try {
            val access = RandomAccessFile(written, "rw")
            val reading = FileDescriptorFile(written.name, access.fd, access).use { reader.readFont(source, it) }
            if (reading is FontReading.Usable) keep(written, reading.details) else FontAdded.Refused(reading)
        } finally {
            written.delete()
        }
    }

    /** Takes the font [id] off the list, and says whether it was there; it can be [restore]d until the app starts anew. */
    suspend fun remove(id: String): Boolean = change {
        val isThere = fileOf(id, DETAILS).exists()
        if (isThere) rename(fileOf(id, DETAILS), fileOf(id, REMOVED))
        isThere
    }

    suspend fun restore(id: String) = change { rename(fileOf(id, REMOVED), fileOf(id, DETAILS)) }

    /** The file of the font [id], whether or not there is one. */
    fun fileOf(id: String): File = fileOf(id, FONT)

    private suspend fun <T> change(block: suspend () -> T): T = turns.withLock {
        withContext(io) { block().also { shown.value = read() } }
    }

    private fun keep(written: File, details: FontDetails): FontAdded {
        val id = idOf(written)
        val isNew = !fileOf(id, DETAILS).exists()
        if (isNew) {
            rename(written, fileOf(id))
            describe(id, details)
            fileOf(id, REMOVED).delete()
        }
        return FontAdded.Kept(ImportedFont(id, details), isNew)
    }

    /** Writes the [details] of the font [id], whole or not at all. */
    private fun describe(id: String, details: FontDetails) {
        val written = File.createTempFile("adding", TEMPORARY, folder)
        try {
            FileOutputStream(written).use { stream ->
                val data = DataOutputStream(stream)
                data.writeUTF(details.family)
                data.writeUTF(details.style)
                data.writeBoolean(details.bold)
                data.writeBoolean(details.italic)
                stream.fd.sync()
            }
            rename(written, fileOf(id, DETAILS))
        } finally {
            written.delete()
        }
    }

    private fun idOf(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(file.inputStream(), digest).use { input ->
            val chunk = ByteArray(CHUNK_BYTES)
            do {
                val read = input.read(chunk)
            } while (read >= 0)
        }
        return digest.digest().take(ID_BYTES).joinToString("") { "%02x".format(it) }
    }

    private fun read(): List<ImportedFont> = folder.listFiles().orEmpty()
        .filter { it.name.endsWith(DETAILS) }
        .mapNotNull { file -> describedIn(file)?.let { ImportedFont(file.name.removeSuffix(DETAILS), it) } }
        .filter { fileOf(it.id).exists() }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { font: ImportedFont -> font.details.family }.thenBy { it.order })

    /** Upright before slanted, and regular before bold. */
    private val ImportedFont.order get() = (if (details.italic) "1" else "0") + (if (details.bold) "1" else "0") + details.style

    private fun describedIn(file: File): FontDetails? = try {
        DataInputStream(file.inputStream()).use { FontDetails(it.readUTF(), it.readUTF(), it.readBoolean(), it.readBoolean()) }
    } catch (expected: IOException) {
        null
    }

    private fun tidy() {
        val files = folder.listFiles().orEmpty()
        val kept = files.filter { it.name.endsWith(DETAILS) && describedIn(it) != null }.map { it.name.removeSuffix(DETAILS) }
        files.filterNot { it.name.substringBeforeLast('.') in kept && (it.name.endsWith(DETAILS) || it.name.endsWith(FONT)) }
            .forEach { it.delete() }
    }

    private fun rename(from: File, to: File) {
        if (!from.renameTo(to)) throw IOException("${from.name} could not become ${to.name}")
    }

    private fun fileOf(id: String, kind: String) = File(folder, id + kind)

    companion object {
        /** The name of the folder among the app's files. */
        const val FOLDER = "fonts"

        private const val FONT = ".font"
        private const val DETAILS = ".details"
        private const val REMOVED = ".removed"
        private const val TEMPORARY = ".tmp"
        private const val ID_BYTES = 16
        private const val CHUNK_BYTES = 64 * 1024
    }
}
