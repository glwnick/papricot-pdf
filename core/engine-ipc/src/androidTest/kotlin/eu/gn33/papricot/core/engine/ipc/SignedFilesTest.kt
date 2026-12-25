// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.engine.api.SignaturePlace
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.signing.PadesSigner
import eu.gn33.papricot.core.signing.SigningIdentity
import eu.gn33.papricot.core.testing.engine.FormsDocument
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.TestCertificates
import eu.gn33.papricot.core.testing.engine.TestPictures
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.runBlocking
import org.junit.AfterClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/**
 * Documents signed by the isolated engine with real keys, left for tools/interop/check-signed.py, which has pdfsig and
 * pyHanko validate each (docs/adr/0059-digital-signing.md): the fixtures in every way a document is signed, and files of
 * the corpus. `NAME.json` says who signed `NAME.pdf`, what it was before, and whether it was edited as well.
 */
@RunWith(AndroidJUnit4::class)
class SignedFilesTest {
    private val ana by lazy { identity(TestCertificates.LEGACY) }
    private val dan by lazy { identity(TestCertificates.EC_LEGACY) }

    private fun identity(asset: String): SigningIdentity {
        val (key, chain) = TestCertificates.load(instrumentation.context.assets.open(asset))
        return SigningIdentity(key, chain)
    }

    @Test
    fun everyWayOfSigningIsInAFileOfItsOwn() = withEngine { engine ->
        val forms = asset(FormsDocument.ASSET)
        val smoke = asset(SmokeDocument.ASSET)
        val field = SignaturePlace.Field(PAGE, FormsDocument.SIGNATURE.id)
        engine.write("field-rsa", forms, listOf(ana to field))
        engine.write("field-ec", forms, listOf(dan to field))
        engine.write("filled-then-signed", forms, listOf(ana to field)) { session ->
            session.edit(DocumentEdit.FillField(PAGE, FormsDocument.NAME.id, "Ana Pop"))
        }
        engine.write("new-field-wide", smoke, listOf(ana to SignaturePlace.NewField(PAGE, WIDE)))
        engine.write("new-field-tall", smoke, listOf(ana to SignaturePlace.NewField(PAGE, TALL)))
        engine.write("two-signatures", forms, listOf(ana to SignaturePlace.NewField(PageIndex(1), WIDE), dan to field))
        engine.write("certified-before", asset(FormsDocument.CERTIFIED_ASSET), listOf(dan to field))
        engine.write("repaired", asset(SmokeDocument.DAMAGED_ASSET), listOf(ana to SignaturePlace.NewField(PAGE, WIDE)))
        val place = SignaturePlace.NewField(PAGE, WIDE)
        engine.write("encrypted", asset(SmokeDocument.PROTECTED_ASSET), listOf(ana to place), SmokeDocument.PASSWORD)
    }

    /**
     * Every form of the corpus with a signature field to sign, there, and one in [EVERY] of the other files, in a new field.
     * A file the engine cannot save is one it cannot sign either.
     */
    @Test
    fun filesOfTheCorpusAreSigned() = withEngine { engine ->
        val all = CorpusForms.files()
        var signedFields = 0
        var index = 0
        val unsigned = mutableListOf<String>()
        for ((name, file) in all) {
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).use { source ->
                val opened = opened(engine, source) ?: return@use
                opened.use { session ->
                    val field = if (session.info.signableWidgetCount > 0) signableField(session) else null
                    if (field == null && index++ % EVERY != 0) return@use
                    val place = field ?: SignaturePlace.NewField(PAGE, boxOn(session) ?: return@use)
                    if (field != null) signedFields++
                    val output = "corpus-" + name.removeSuffix(".pdf").replace(Regex("[^A-Za-z0-9.-]"), "_")
                    try {
                        session.signInto(File(files, "$output.pdf"), ana, place)
                        // Bytes before it are the original's only where it could be appended to.
                        val original = if (session.info.savedInFull) "" else ", \"original\": \"$name\""
                        describe(output, listOf(ana), "$original, \"corpus\": \"$name\"")
                    } catch (expected: EngineException) {
                        unsigned += "$name: $expected"
                    }
                }
            }
        }
        File(files, "unsigned.txt").writeText(unsigned.joinToString("\n"))
        assertThat(signedFields).isAtLeast(MIN_CORPUS_FIELDS)
        assertWithMessage("Not signed: $unsigned").that(unsigned.size).isAtMost(MAX_UNSIGNED)
    }

    private suspend fun opened(engine: RemoteDocumentEngine, source: FileDescriptorSource): DocumentSession? = try {
        (engine.open(source) as? OpenResult.Opened)?.session
    } catch (@Suppress("SwallowedException") expected: EngineException) {
        null
    }

    private suspend fun signableField(session: DocumentSession): SignaturePlace.Field? {
        for (page in 0 until session.info.pageCount) {
            val widget = session.formWidgets(PageIndex(page)).firstOrNull { it.isSignable }
            if (widget != null) return SignaturePlace.Field(PageIndex(page), widget.id)
        }
        return null
    }

    /** A box in the middle of the first page; null if the page cannot be loaded, or has no room. */
    private suspend fun boxOn(session: DocumentSession): Rect? {
        val size = session.pageSizes(PAGE, 1).single() ?: return null
        if (size.width < MIN_PAGE || size.height < MIN_PAGE) return null
        return Rect(size.width / 4, size.height / 2, size.width * 3 / 4, size.height / 2 + size.width / 8)
    }

    private suspend fun RemoteDocumentEngine.write(
        name: String,
        original: ByteArray,
        signatures: List<Pair<SigningIdentity, SignaturePlace>>,
        password: String? = null,
        edit: (suspend (DocumentSession) -> Unit)? = null,
    ) {
        val target = File(files, "$name.pdf")
        var before = original
        signatures.forEachIndexed { index, (signer, place) ->
            openOrFail(ByteArraySource(name, before), password?.let(::DocumentPassword)).use { session ->
                if (index == 0) edit?.invoke(session)
                session.signInto(target, signer, place)
                if (!session.info.savedInFull) File(files, "$name.before").writeBytes(before)
            }
            before = target.readBytes()
        }
        val edited = if (edit != null) ", \"edited\": true" else ""
        describe(name, signatures.map { it.first }, password?.let { ", \"password\": \"$it\"" }.orEmpty() + edited)
    }

    private suspend fun DocumentSession.signInto(target: File, signer: SigningIdentity, place: SignaturePlace) {
        val name = nameOf(signer)
        val look = SignatureAppearance(PICTURE, listOf("Digitally signed by $name", "25 Dec 2026", "Reason: I agree"))
        target.delete()
        RandomAccessFile(target, "rw").use { access ->
            val signature = NewSignature(place, look, name, reason = "I agree", location = "Iași")
            val _ = sign(signature, PadesSigner(signer), FileDescriptorFile(target.name, access.fd, access))
        }
    }

    private fun describe(name: String, signers: List<SigningIdentity>, more: String) =
        File(files, "$name.json").writeText("{\"signers\": [${signers.joinToString { "\"${nameOf(it)}\"" }}]$more}")

    private fun nameOf(identity: SigningIdentity): String =
        identity.certificate.subjectX500Principal.name.split(',').first { it.startsWith("CN=") }.removePrefix("CN=")

    private fun asset(name: String): ByteArray = instrumentation.context.assets.open(name).use { it.readBytes() }

    private fun withEngine(block: suspend (RemoteDocumentEngine) -> Unit) =
        RemoteDocumentEngine(instrumentation.targetContext).use { runBlocking { block(it) } }

    companion object {
        private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
        private val files by lazy { CorpusForms.results("signed") }

        /** Where tools/interop/check-signed.py finds the files. */
        private const val FOR_HOST = "/data/local/tmp/papricot-signed"
        private const val EVERY = 20
        private const val MIN_CORPUS_FIELDS = 7
        private const val MAX_UNSIGNED = 3
        private const val MIN_PAGE = 100f
        private val PAGE = PageIndex(0)
        private val WIDE = Rect(100f, 500f, 340f, 560f)
        private val TALL = Rect(100f, 500f, 200f, 640f)
        private val PICTURE = TestPictures.png(120, 40, 0x1565C0)

        @JvmStatic
        @AfterClass
        fun handFilesToTheHost() = CorpusForms.handToHost(files, FOR_HOST)
    }
}
