// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DigestAlgorithm
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSigner
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.LaterChanges
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.engine.api.SignatureFormat
import eu.gn33.papricot.core.engine.api.SignaturePlace
import eu.gn33.papricot.core.engine.api.SignedBytes
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * What every [DocumentEngine] tells about the signatures in a document (docs/adr/0062-signature-validation.md), checked
 * with made up signatures on the fixtures of [DocumentSigningContract]. Subclass it once per engine, like that one.
 */
@Suppress("TooManyFunctions")
abstract class SignatureReadingContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** One of the fixtures, by its asset's name. */
    protected abstract fun source(asset: String): DocumentSource

    /** A private directory for the files signing writes; emptied after each test. */
    protected abstract fun scratchDirectory(): File

    /** Runs after each test once its sources are closed; the fake checks for leaked sessions here. */
    protected open fun verifyAfterTest() = Unit

    private val engine: DocumentEngine by lazy { createEngine() }
    private val closeables = mutableListOf<AutoCloseable>()
    private val files = mutableListOf<File>()

    private fun <T : AutoCloseable> kept(closeable: T): T = closeable.also(closeables::add)

    @After
    fun closeAndVerify() {
        closeables.asReversed().forEach { it.close() }
        files.forEach { it.delete() }
        verifyAfterTest()
    }

    private suspend fun open(asset: String, password: DocumentPassword? = null) = kept(engine.openOrFail(kept(source(asset)), password))

    private suspend fun open(path: File, password: DocumentPassword? = null): DocumentSession {
        val access = RandomAccessFile(path, "r")
        return kept(engine.openOrFail(kept(FileDescriptorSource(path.name, access.fd, access)), password))
    }

    private fun newFile(): Pair<FileDescriptorFile, File> {
        val path = File.createTempFile("signed-", ".pdf", scratchDirectory()).also(files::add)
        val access = RandomAccessFile(path, "rw")
        return kept(FileDescriptorFile(path.name, access.fd, access)) to path
    }

    /** What [session] holds, signed at [place], and the digest that was signed. */
    private suspend fun signed(session: DocumentSession, place: SignaturePlace): Pair<File, ByteArray> {
        val (file, path) = newFile()
        val signer = MadeUpSigner()
        val _ = session.sign(NewSignature(place, LOOK, SIGNER, REASON, LOCATION), signer, file)
        return path to checkNotNull(signer.digest)
    }

    private suspend fun saved(session: DocumentSession): File {
        val (file, path) = newFile()
        val _ = session.save(file)
        return path
    }

    @Test
    fun aDocumentWithoutSignaturesHasNone() = runTest {
        // One has an empty signature field.
        assertThat(open(FormsDocument.ASSET).signatures()).isEmpty()
        assertThat(open(SmokeDocument.ASSET).signatures()).isEmpty()
    }

    @Test
    fun aSignatureSaysWhatItIsAndCoversTheWholeFile() = runTest {
        val (path, digest) = signed(open(FormsDocument.ASSET), IN_FIELD)
        val session = open(path)
        val signature = session.signatures().single()
        assertThat(signature.fieldName).isEqualTo(FormsDocument.SIGNATURE.name)
        assertThat(signature.format).isEqualTo(SignatureFormat.Cms)
        assertThat(signature.contents.copyOf(MadeUpSigner.SIGNATURE.size)).isEqualTo(MadeUpSigner.SIGNATURE)
        assertThat(signature.claims.name).isEqualTo(SIGNER)
        assertThat(signature.claims.reason).isEqualTo(REASON)
        assertThat(signature.claims.location).isEqualTo(LOCATION)
        assertThat(signature.claims.time).startsWith("D:20")
        assertThat(signature.claims.certification).isNull()
        assertThat(signature.later).isEqualTo(LaterChanges.None)

        val covered = checkNotNull(signature.covered)
        assertThat(session.digestOf(covered, DigestAlgorithm.Sha256)).isEqualTo(digest)
        assertThat(session.digestOf(covered, DigestAlgorithm.Sha512)).hasLength(64)
    }

    @Test
    fun fillingTheFormInIsTold() = runTest {
        val (path, digest) = signed(open(FormsDocument.ASSET), IN_FIELD)
        val session = open(path)
        val _ = session.edit(DocumentEdit.FillField(PAGE, FormsDocument.NAME.id, "Ana"))
        // The file is as it was until it is saved.
        assertThat(session.signatures().single().later).isEqualTo(LaterChanges.None)

        val written = open(saved(session))
        for (reader in listOf(session, written)) {
            val signature = reader.signatures().single()
            assertThat(signature.later).isEqualTo(LaterChanges.Forms)
            assertThat(reader.digestOf(checkNotNull(signature.covered), DigestAlgorithm.Sha256)).isEqualTo(digest)
        }
    }

    @Test
    fun anAnnotationAddedLaterIsTold() = runTest {
        val (path, _) = signed(open(FormsDocument.ASSET), IN_FIELD)
        val session = open(path)
        val _ = session.edit(DocumentEdit.AddAnnotation(PAGE, SQUARE))
        assertThat(open(saved(session)).signatures().single().later).isEqualTo(LaterChanges.Other)
    }

    @Test
    fun aSecondSignatureComesAfterTheFirst() = runTest {
        val (once, first) = signed(open(FormsDocument.ASSET), SignaturePlace.NewField(PageIndex(1), BOX))
        val (twice, second) = signed(open(once), IN_FIELD)
        val session = open(twice)
        val signatures = session.signatures()
        assertThat(signatures.map { it.later }).containsExactly(LaterChanges.Forms, LaterChanges.None).inOrder()
        assertThat(signatures.last().fieldName).isEqualTo(FormsDocument.SIGNATURE.name)
        val digests = signatures.map { session.digestOf(checkNotNull(it.covered), DigestAlgorithm.Sha256) }
        assertThat(digests.first()).isEqualTo(first)
        assertThat(digests.last()).isEqualTo(second)
    }

    @Test
    fun aSignatureInAnEncryptedDocumentIsRead() = runTest {
        val password = DocumentPassword(SmokeDocument.PASSWORD)
        val (path, digest) = signed(open(SmokeDocument.PROTECTED_ASSET, password), SignaturePlace.NewField(PAGE, BOX))
        val session = open(path, password)
        val _ = session.edit(DocumentEdit.AddAnnotation(PAGE, SQUARE))
        val written = open(saved(session), password)
        val signature = written.signatures().single()
        assertThat(signature.later).isEqualTo(LaterChanges.Other)
        assertThat(signature.claims.location).isEqualTo(LOCATION)
        assertThat(signature.contents.copyOf(MadeUpSigner.SIGNATURE.size)).isEqualTo(MadeUpSigner.SIGNATURE)
        assertThat(written.digestOf(checkNotNull(signature.covered), DigestAlgorithm.Sha256)).isEqualTo(digest)
    }

    @Test
    fun bytesTheFileDoesNotHaveHaveNoDigest() = runTest {
        val (path, _) = signed(open(SmokeDocument.ASSET), SignaturePlace.NewField(PAGE, BOX))
        val session = open(path)
        val beyond = SignedBytes(firstEnd = 10, secondStart = 20, end = path.length() + 1)
        assertThrowsSuspending<IllegalArgumentException> { session.digestOf(beyond, DigestAlgorithm.Sha256) }
    }

    @Test
    fun aClosedSessionTellsNothing() = runTest {
        val (path, _) = signed(open(SmokeDocument.ASSET), SignaturePlace.NewField(PAGE, BOX))
        val session = open(path)
        session.close()
        assertThrowsSuspending<IllegalStateException> { session.signatures() }
        assertThrowsSuspending<IllegalStateException> { session.digestOf(SignedBytes(1, 2, 3), DigestAlgorithm.Sha256) }
    }

    /** Signs with bytes that are no real signature, and remembers what it was asked to sign. */
    private class MadeUpSigner : DocumentSigner {
        var digest: ByteArray? = null
            private set

        override val maxBytes = 3000

        override fun sign(digest: ByteArray): ByteArray {
            this.digest = digest
            return SIGNATURE
        }

        companion object {
            val SIGNATURE = ByteArray(200) { (it + 1).toByte() }
        }
    }

    private companion object {
        val PAGE = PageIndex(0)
        const val SIGNER = "Ana Pop"
        const val REASON = "Agreed"
        const val LOCATION = "Iași"
        val LOOK = SignatureAppearance(null, listOf(SIGNER))
        val IN_FIELD = SignaturePlace.Field(PAGE, FormsDocument.SIGNATURE.id)
        val BOX = Rect(100f, 500f, 300f, 560f)
        val SQUARE = AnnotationContent(kind = AnnotationKind.Square, bounds = Rect(100f, 400f, 200f, 450f), color = 0xFF0000)
    }
}
