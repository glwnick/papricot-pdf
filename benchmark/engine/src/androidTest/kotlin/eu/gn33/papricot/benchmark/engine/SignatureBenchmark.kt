// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.engine

import android.os.ParcelFileDescriptor
import androidx.benchmark.junit4.BenchmarkRule
import androidx.benchmark.junit4.measureRepeated
import androidx.test.platform.app.InstrumentationRegistry
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import eu.gn33.papricot.benchmark.engine.EngineBenchmark.EngineKind
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.LaterChanges
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.SignatureAppearance
import eu.gn33.papricot.core.engine.api.SignaturePlace
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.signing.CertificateStore
import eu.gn33.papricot.core.signing.CheckedSignature
import eu.gn33.papricot.core.signing.PadesSigner
import eu.gn33.papricot.core.signing.SignatureChecker
import eu.gn33.papricot.core.signing.SignatureIntegrity
import eu.gn33.papricot.core.signing.SigningIdentity
import eu.gn33.papricot.core.signing.TrustedCertificates
import eu.gn33.papricot.core.testing.engine.TestCertificates
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.io.RandomAccessFile

/**
 * Signing the 1,000-page document and checking its signature as the app does once it opened
 * (docs/adr/0059-digital-signing.md, docs/adr/0062-signature-validation.md), in the isolated engine process and in-process.
 */
@RunWith(Parameterized::class)
class SignatureBenchmark(private val kind: EngineKind) {
    @get:Rule
    val benchmark = BenchmarkRule()

    private val context = InstrumentationRegistry.getInstrumentation().context
    private val engine: DocumentEngine = kind.create()
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(target.cacheDir, "signatures").apply { mkdirs() }
    private val signer = PadesSigner(
        TestCertificates.load(context.assets.open(TestCertificates.LEGACY)).let { (key, chain) -> SigningIdentity(key, chain) },
    )
    private val checker =
        SignatureChecker(TrustedCertificates(File(folder, "trusted")), CertificateStore(target, File(folder, "own"), prefix = "benchmark-"))
    private val open = mutableListOf<AutoCloseable>()

    @After
    fun closeEverything() {
        open.asReversed().forEach(AutoCloseable::close)
        (engine as? AutoCloseable)?.close()
        folder.deleteRecursively()
    }

    @Test
    fun signLargeDocument() {
        val session = open(BenchmarkDocument.Text.file(context))
        benchmark.measureRepeated {
            val file = runWithMeasurementDisabled { newFile("signed.pdf") }
            runBlocking { session.sign(SIGNATURE, signer, file) }
            runWithMeasurementDisabled { file.close() }
        }
    }

    /** All of the file is digested, and the certificates and the signature are checked. */
    @Test
    fun checkSignedLargeDocument() {
        val session = open(signed())
        check(LaterChanges.None) { checker.check(session) }
    }

    /** The version that was signed is compared with the document as it is now too: all its pages, and what they refer to. */
    @Test
    fun checkLargeDocumentChangedAfterSigning() {
        val changed = newFile("changed.pdf")
        val before = open(signed())
        runBlocking {
            val _ = before.edit(EditBenchmark.ADD)
            // The session owns the file it saved into.
            check(before.save(changed).incremental) { "The signed document was written anew" }
        }
        val session = open(File(folder, "changed.pdf"))
        check(LaterChanges.Other) { checker.check(session) }
    }

    private fun check(expected: LaterChanges, check: suspend () -> List<CheckedSignature>) {
        var found = emptyList<CheckedSignature>()
        benchmark.measureRepeated { found = runBlocking { check() } }
        val signature = found.single()
        check(signature.integrity == SignatureIntegrity.Intact && signature.signature.later == expected) { "Checked wrongly: $signature" }
    }

    private fun signed(): File {
        val session = open(BenchmarkDocument.Text.file(context))
        newFile("signed.pdf").use { runBlocking { session.sign(SIGNATURE, signer, it) } }
        return File(folder, "signed.pdf")
    }

    private fun newFile(name: String): FileDescriptorFile {
        val access = RandomAccessFile(File(folder, name).apply { delete() }, "rw")
        return FileDescriptorFile(name, access.fd, access)
    }

    private fun open(file: File): DocumentSession {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val source = FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).also { open += it }
        val result = runBlocking { engine.open(source) }
        check(result is OpenResult.Opened) { "${file.name} did not open: $result" }
        return result.session.also { open += it }
    }

    companion object {
        private val SIGNATURE = NewSignature(
            SignaturePlace.NewField(PageIndex(0), Rect(100f, 500f, 340f, 560f)),
            SignatureAppearance(picture = null, listOf("Digitally signed by Ana Pop", "25 Dec 2026")),
            signerName = "Ana Pop",
        )

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun engines(): List<EngineKind> = EngineKind.entries
    }
}
