// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSigner
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.SignReport
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.engine.api.SignaturePlace
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.Certification
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.WidgetId
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * How every [DocumentEngine] signs documents digitally (docs/adr/0059-digital-signing.md), checked with made up signatures
 * on `forms.pdf` ([FormsDocument]) and `smoke.pdf` with its protected and damaged copies ([SmokeDocument]). Real ones, by
 * real certificates, are checked by other programs.
 *
 * Subclass it once per engine, like [DocumentSavingContract].
 */
@Suppress("TooManyFunctions")
abstract class DocumentSigningContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** One of the fixtures, by its asset's name. */
    protected abstract fun source(asset: String): DocumentSource

    /** A private directory for the files signing writes; emptied after each test. */
    protected abstract fun scratchDirectory(): File

    /** Whether the engine writes PDF files, whose bytes are checked then. */
    protected open val writesPdfFiles: Boolean = true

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

    private suspend fun open(path: File, password: DocumentPassword? = null) = kept(engine.openOrFail(sourceOf(path), password))

    private fun sourceOf(path: File): DocumentSource {
        val access = RandomAccessFile(path, "r")
        return kept(FileDescriptorSource(path.name, access.fd, access))
    }

    private fun newFile(): Pair<WritableDocumentFile, File> {
        val path = File.createTempFile("signed-", ".pdf", scratchDirectory()).also(files::add)
        val access = RandomAccessFile(path, "rw")
        return kept(FileDescriptorFile(path.name, access.fd, access)) to path
    }

    /** Signs what [session] holds, checks the file against what was signed, and returns both. */
    private suspend fun signed(session: DocumentSession, signature: NewSignature): Pair<SignReport, File> {
        val signer = MadeUpSigner()
        val (file, path) = newFile()
        val report = session.sign(signature, signer, file)
        assertThat(report.size).isEqualTo(path.length())
        assertThat(signer.digests).hasSize(1)
        if (writesPdfFiles) {
            val bytes = path.readBytes()
            assertThat(SignedFileBytes.digestOfLast(bytes)).isEqualTo(signer.digests.single())
            assertThat(SignedFileBytes.contentsOfLast(bytes).copyOf(MadeUpSigner.SIGNATURE.size)).isEqualTo(MadeUpSigner.SIGNATURE)
            assertThat(String(bytes, Charsets.ISO_8859_1)).contains("/ETSI.CAdES.detached")
        }
        return report to path
    }

    private suspend fun signatureFields(session: DocumentSession, page: PageIndex = PAGE): List<FormWidget> =
        session.formWidgets(page).filter { it.kind == FieldKind.Signature }

    @Test
    fun aSignatureFieldIsSignedInTheWrittenFileAlone() = runTest {
        val session = open(FormsDocument.ASSET)
        val (report, path) = signed(session, signatureIn(SignaturePlace.Field(PAGE, FormsDocument.SIGNATURE.id)))
        assertThat(report.fieldName).isEqualTo(FormsDocument.SIGNATURE.name)

        assertThat(session.editState()).isEqualTo(EditState.Unchanged)
        assertThat(signatureFields(session).single().isSigned).isFalse()

        val written = open(path)
        assertThat(signatureFields(written).single()).isEqualTo(FormsDocument.SIGNATURE.copy(isSigned = true))
        assertThat(written.info.signatureCount).isEqualTo(FormsDocument.SIGNATURE_FIELDS)
        assertThat(written.info.signableWidgetCount).isEqualTo(0)
        assertThat(session.info.signedCount).isEqualTo(0)
        assertThat(written.info.signedCount).isEqualTo(1)
        assertThat(written.info.certification).isNull()
        assertThat(written.info.repaired).isFalse()
        // The rest of the form is as it was, and can still be filled in.
        assertThat(written.formWidgets(PAGE).filter { it.kind != FieldKind.Signature })
            .isEqualTo(session.formWidgets(PAGE).filter { it.kind != FieldKind.Signature })
    }

    @Test
    fun aNewFieldIsMadeWhereThereIsNone() = runTest {
        val session = open(SmokeDocument.ASSET)
        val (report, path) = signed(session, signatureIn(SignaturePlace.NewField(PageIndex(1), BOX)))
        assertThat(session.info.signatureCount).isEqualTo(0)
        assertThat(signatureFields(session, PageIndex(1))).isEmpty()

        val written = open(path)
        val field = signatureFields(written, PageIndex(1)).single()
        assertThat(field.name).isEqualTo(report.fieldName)
        assertThat(field.name).isNotEmpty()
        assertThat(field.isSigned).isTrue()
        assertThat(field.bounds.coversNear(BOX, POINT_TOLERANCE)).isTrue()
        assertThat(BOX.coversNear(field.bounds, POINT_TOLERANCE)).isTrue()
        assertThat(written.info.signatureCount).isEqualTo(1)
    }

    @Test
    fun aSecondSignatureLeavesTheFirstAsItWas() = runTest {
        val (_, once) = signed(open(FormsDocument.ASSET), signatureIn(SignaturePlace.NewField(PageIndex(1), BOX)))
        // Signing never keeps others from signing after.
        val session = open(once)
        assertThat(signatureFields(session).single().isSignable).isTrue()
        val (_, twice) = signed(session, signatureIn(SignaturePlace.Field(PAGE, FormsDocument.SIGNATURE.id)))
        if (writesPdfFiles) assertThat(twice.readBytes().copyOf(once.length().toInt())).isEqualTo(once.readBytes())

        val (last, thrice) = signed(open(twice), signatureIn(SignaturePlace.NewField(PageIndex(1), BOX.copy(top = 600f, bottom = 640f))))
        if (writesPdfFiles) assertThat(thrice.readBytes().copyOf(twice.length().toInt())).isEqualTo(twice.readBytes())
        val written = open(thrice)
        assertThat(signatureFields(written).single().isSigned).isTrue()
        val names = signatureFields(written, PageIndex(1)).onEach { assertThat(it.isSigned).isTrue() }.map { it.name }
        assertThat(names).hasSize(2)
        assertThat(names.toSet()).hasSize(2)
        assertThat(names).contains(last.fieldName)
    }

    @Test
    fun unsavedEditsAreSignedAndStayUnsaved() = runTest {
        val session = open(SmokeDocument.ASSET)
        session.edit(DocumentEdit.AddAnnotation(PAGE, SQUARE))
        val (_, path) = signed(session, signatureIn(SignaturePlace.NewField(PAGE, BOX)))

        assertThat(session.editState()).isEqualTo(EditState(canUndo = true, canRedo = false, hasUnsavedChanges = true))
        assertThat(open(path).annotations(PAGE).map { it.content.kind }).containsExactly(AnnotationKind.Square)
        session.undo()
        assertThat(session.annotations(PAGE)).isEmpty()
        session.redo()
        // And what is signed then is what the session holds then.
        val (_, again) = signed(session, signatureIn(SignaturePlace.NewField(PAGE, BOX)))
        assertThat(open(again).annotations(PAGE)).hasSize(1)
    }

    @Test
    fun anEncryptedDocumentIsSignedAndStaysEncrypted() = runTest {
        val password = DocumentPassword(SmokeDocument.PASSWORD)
        val (_, path) = signed(open(SmokeDocument.PROTECTED_ASSET, password), signatureIn(SignaturePlace.NewField(PAGE, BOX)))
        assertThat(engine.open(sourceOf(path))).isEqualTo(OpenResult.PasswordRequired)
        val written = open(path, password)
        assertThat(signatureFields(written).single().isSigned).isTrue()
        assertThat(written.info.security).isEqualTo(SmokeDocument.PROTECTED_SECURITY)
    }

    @Test
    fun aDocumentThatNeededRepairIsWrittenWholeThenSigned() = runTest {
        val (_, path) = signed(open(SmokeDocument.DAMAGED_ASSET), signatureIn(SignaturePlace.NewField(PAGE, BOX)))
        val written = open(path)
        assertThat(written.info.repaired).isFalse()
        assertThat(signatureFields(written).single().isSigned).isTrue()
    }

    @Test
    fun placesThatCannotBeSignedAreRefused() = runTest {
        val session = open(FormsDocument.ASSET)
        val places = listOf(
            SignaturePlace.Field(PAGE, FormsDocument.NAME.id),
            SignaturePlace.Field(PAGE, WidgetId(NO_WIDGET)),
            SignaturePlace.Field(PageIndex(1), FormsDocument.SIGNATURE.id),
            SignaturePlace.NewField(PageIndex(2), BOX),
        )
        for (place in places) refused(session, signatureIn(place))
        val noPicture = SignatureAppearance("Not a picture".encodeToByteArray(), emptyList())
        refused(session, NewSignature(SignaturePlace.NewField(PAGE, BOX), noPicture, SIGNER))

        val (_, path) = signed(session, signatureIn(SignaturePlace.Field(PAGE, FormsDocument.SIGNATURE.id)))
        refused(open(path), signatureIn(SignaturePlace.Field(PAGE, FormsDocument.SIGNATURE.id)))
    }

    /** One more field would break the certification; filling in one of its own does not. */
    @Test
    fun aCertifiedDocumentIsSignedOnlyInItsOwnFields() = runTest {
        val session = open(FormsDocument.CERTIFIED_ASSET)
        assertThat(session.info.certification).isEqualTo(Certification.Forms)
        assertThat(session.info.signatureCount).isEqualTo(FormsDocument.SIGNATURE_FIELDS + 1)
        assertThat(session.info.signedCount).isEqualTo(1)
        assertThat(session.info.signableWidgetCount).isEqualTo(1)
        refused(session, signatureIn(SignaturePlace.NewField(PAGE, BOX)))

        val (_, path) = signed(session, signatureIn(SignaturePlace.Field(PAGE, FormsDocument.SIGNATURE.id)))
        val written = open(path)
        assertThat(written.info.signedCount).isEqualTo(2)
        assertThat(written.info.certification).isEqualTo(Certification.Forms)
    }

    private suspend fun refused(session: DocumentSession, signature: NewSignature) {
        val signer = MadeUpSigner()
        assertThrowsSuspending<IllegalArgumentException> { session.sign(signature, signer, newFile().first) }
        assertThat(signer.digests).isEmpty()
    }

    @Test
    fun whatTheSignerThrowsComesBackAndTheSessionGoesOn() = runTest {
        val session = open(SmokeDocument.ASSET)
        session.edit(DocumentEdit.AddAnnotation(PAGE, SQUARE))
        val signature = signatureIn(SignaturePlace.NewField(PAGE, BOX))
        val refusing = object : DocumentSigner {
            override val maxBytes = MadeUpSigner.ROOM

            override fun sign(digest: ByteArray): ByteArray = throw KeyLockedException()
        }
        assertThrowsSuspending<KeyLockedException> { session.sign(signature, refusing, newFile().first) }
        // More than the room it asked for is the signer's mistake.
        val careless = object : DocumentSigner {
            override val maxBytes = 1

            override fun sign(digest: ByteArray): ByteArray = ByteArray(2)
        }
        assertThrowsSuspending<IllegalArgumentException> { session.sign(signature, careless, newFile().first) }

        assertThat(session.annotations(PAGE)).hasSize(1)
        session.undo()
        val (_, path) = signed(session, signature)
        assertThat(open(path).annotations(PAGE)).isEmpty()
    }

    @Test
    fun aPreviewShowsTheSignatureOnWhitePaper() = runTest {
        val session = open(FormsDocument.ASSET)
        val look = SignatureAppearance(null, listOf("Ana Pop", "Signed digitally"))
        session.previewSignature(look, width = 100.5f, height = 40f, zoom = 2f).use { image ->
            assertThat(image.width).isEqualTo(201)
            assertThat(image.height).isEqualTo(80)
            fun pixel(x: Int, y: Int) = image.pixels.getInt(y * image.rowBytes + x * Int.SIZE_BYTES)
            assertThat(pixel(0, 0)).isEqualTo(-1)
            assertThat(pixel(200, 79)).isEqualTo(-1)
            val written = (0 until 80).sumOf { y -> (0 until 201).count { x -> pixel(x, y) != -1 } }
            assertThat(written).isGreaterThan(100)
        }
        // Nothing was signed.
        assertThat(session.editState()).isEqualTo(EditState.Unchanged)
    }

    @Test
    fun aPreviewThatCannotBeDrawnIsRefused() = runTest {
        val session = open(FormsDocument.ASSET)
        val look = SignatureAppearance(null, listOf("Ana Pop"))
        val attempts = listOf<suspend () -> Unit>(
            { session.previewSignature(look, width = 4f, height = 40f, zoom = 2f).close() },
            { session.previewSignature(look, width = 100f, height = 40f, zoom = 0f).close() },
            { session.previewSignature(look, width = 1_000f, height = 1_000f, zoom = 5f).close() },
            { session.previewSignature(SignatureAppearance(ByteArray(9), emptyList()), width = 100f, height = 40f, zoom = 1f).close() },
        )
        for ((index, attempt) in attempts.withIndex()) {
            val refused = try {
                attempt()
                false
            } catch (expected: IllegalArgumentException) {
                true
            }
            assertWithMessage("attempt $index").that(refused).isTrue()
        }
    }

    @Test
    fun aClosedSessionCannotSign() = runTest {
        val session = engine.openOrFail(kept(source(SmokeDocument.ASSET)))
        session.close()
        assertThrowsSuspending<IllegalStateException> {
            session.sign(signatureIn(SignaturePlace.NewField(PAGE, BOX)), MadeUpSigner(), newFile().first)
        }
    }

    private class KeyLockedException : RuntimeException("The key is locked")

    /** Signs with bytes that are no real signature, and remembers what it was asked to sign. */
    private class MadeUpSigner : DocumentSigner {
        val digests = mutableListOf<ByteArray>()

        override val maxBytes = ROOM

        override fun sign(digest: ByteArray): ByteArray {
            digests += digest
            return SIGNATURE
        }

        companion object {
            const val ROOM = 3000
            val SIGNATURE = ByteArray(200) { (it + 1).toByte() }
        }
    }

    private companion object {
        val PAGE = PageIndex(0)
        const val SIGNER = "Ana Pop"
        const val NO_WIDGET = 9_999
        const val POINT_TOLERANCE = 0.05f
        val BOX = Rect(100f, 500f, 300f, 560f)
        val SQUARE = AnnotationContent(
            kind = AnnotationKind.Square,
            bounds = Rect(100f, 400f, 200f, 450f),
            color = 0xFF0000,
            interiorColor = 0xFF0000,
        )

        fun signatureIn(place: SignaturePlace) = NewSignature(
            place,
            SignatureAppearance(TestPictures.png(40, 20, 0x1565C0), listOf(SIGNER, "25 Dec 2026", "Agreed")),
            SIGNER,
            reason = "Agreed",
            location = "Iași",
        )
    }
}

/** The digital signatures in the bytes of a PDF file, found as plain text. */
object SignedFileBytes {
    private val RANGE = Regex("""/ByteRange\s*\[\s*0\s+(\d+)\s+(\d+)\s+(\d+)\s*]""")
    private const val HEXADECIMAL = 16

    /** What a signature covers: the file up to [firstEnd], and [secondLength] bytes from [secondStart]. */
    private class Range(val firstEnd: Int, val secondStart: Int, val secondLength: Int)

    /** The SHA-256 digest of what the last signature in [file] covers, which must be all of it but the signature. */
    fun digestOfLast(file: ByteArray): ByteArray {
        val range = rangeOfLast(file)
        if (range.secondStart + range.secondLength != file.size) throw IOException("The last signature does not cover the whole file")
        return MessageDigest.getInstance("SHA-256").run {
            update(file, 0, range.firstEnd)
            update(file, range.secondStart, range.secondLength)
            digest()
        }
    }

    /** The last signature in [file], with the zeros after it. */
    fun contentsOfLast(file: ByteArray): ByteArray {
        val range = rangeOfLast(file)
        val written = String(file, range.firstEnd, range.secondStart - range.firstEnd, Charsets.US_ASCII)
        return written.removeSurrounding("<", ">").chunked(2).map { it.toInt(HEXADECIMAL).toByte() }.toByteArray()
    }

    private fun rangeOfLast(file: ByteArray): Range =
        RANGE.findAll(String(file, Charsets.ISO_8859_1))
            .map { match -> match.groupValues.drop(1).map { it.toInt() } }
            .map { (firstEnd, secondStart, secondLength) -> Range(firstEnd, secondStart, secondLength) }
            .maxBy { it.secondStart + it.secondLength }
}
