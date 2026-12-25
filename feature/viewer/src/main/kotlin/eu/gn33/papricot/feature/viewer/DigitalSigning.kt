// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSigner
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.engine.api.RenderedPixels
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.engine.api.SignaturePlace
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.signing.DocumentToSign
import eu.gn33.papricot.core.signing.SignatureDetails
import eu.gn33.papricot.core.signing.SigningFailedException
import eu.gn33.papricot.core.signing.SigningProblem
import eu.gn33.papricot.core.storage.DocumentFiles
import eu.gn33.papricot.core.storage.FileFingerprint
import eu.gn33.papricot.core.storage.OriginalChangedException
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * The document called [name] on its way to be signed at [place] (docs/adr/0061-signing-flow.md): with every one of its
 * [changes], into a file of its own that [files] makes, then into the reader's file or a copy.
 * The open document stays as it was; the signed one is opened in its place. [engineStopped] is told if the engine stopped.
 */
internal class DigitalSigning(
    private val changes: DocumentChanges,
    private val files: DocumentFiles,
    override val name: String,
    private val place: SigningPlace,
    private val engineStopped: () -> Unit,
) : DocumentToSign {
    override val width: Float get() = place.area.width
    override val height: Float get() = place.area.height
    override val canReplaceFile: Boolean get() = changes.writable
    override val hasUnsavedChanges: Boolean get() = changes.hasUnsavedChanges

    /** The signed document, until it reached the reader's file or was given up. */
    private var signed: File? = null

    override suspend fun preview(look: SignatureAppearance, zoom: Float): RenderedPixels? = try {
        changes.session.previewSignature(look, width, height, zoom)
    } catch (expected: DocumentDamagedException) {
        null
    } catch (expected: IllegalArgumentException) {
        // A field too small to show anything in.
        null
    } catch (expected: EngineDiedException) {
        engineStopped()
        null
    }

    override suspend fun sign(details: SignatureDetails, signer: DocumentSigner): SigningProblem? {
        forget()
        val at = if (place.widget == null) {
            SignaturePlace.NewField(PageIndex(place.page), place.area)
        } else {
            SignaturePlace.Field(PageIndex(place.page), place.widget)
        }
        val signature = NewSignature(at, details.look, details.signerName, details.reason, details.location)
        return changes.turns.withLock {
            try {
                signed = written { changes.session.sign(signature, signer, it) }
                null
            } catch (expected: SigningFailedException) {
                SigningProblem.KeyRefused
            } catch (expected: DocumentDamagedException) {
                SigningProblem.NotSigned
            } catch (expected: IllegalStateException) {
                // Larger than a signed file can be.
                SigningProblem.NotSigned
            } catch (expected: IllegalArgumentException) {
                // The field was signed or went meanwhile.
                SigningProblem.NotSigned
            } catch (expected: IOException) {
                SigningProblem.NotSigned
            } catch (expected: EngineDiedException) {
                engineStopped()
                SigningProblem.NotSigned
            }
        }
    }

    /** A new private file with what [write] wrote; whatever stops it, no file is left behind. */
    private suspend fun written(write: suspend (FileDescriptorFile) -> Unit): File {
        val made = withContext(changes.work) { files.newSaveFile() }
        var isWritten = false
        try {
            val access = withContext(changes.work) { RandomAccessFile(made, "rw") }
            FileDescriptorFile(made.name, access.fd, access).use { write(it) }
            isWritten = true
            return made
        } finally {
            if (!isWritten) files.remove(made)
        }
    }

    override suspend fun saveAsFile(): SigningProblem? {
        val document = changes.uri ?: return SigningProblem.NotWritten
        return save(document) { files.replace(document, it, changes.fingerprint ?: throw OriginalChangedException()) }
    }

    override suspend fun saveCopy(uri: String): SigningProblem? = save(uri) { files.copy(it, uri) }

    private suspend fun save(target: String, write: suspend (File) -> FileFingerprint): SigningProblem? {
        val file = signed ?: return SigningProblem.NotSigned
        return changes.turns.withLock {
            try {
                changes.reached(target, write(file))
                forget()
                null
            } catch (expected: OriginalChangedException) {
                SigningProblem.FileChanged
            } catch (expected: IOException) {
                SigningProblem.NotWritten
            } catch (expected: SecurityException) {
                SigningProblem.NotWritten
            }
        }
    }

    override fun forget() {
        signed?.let(files::remove)
        signed = null
    }
}
