// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.signing.CertificateStore
import eu.gn33.papricot.core.signing.CheckedSignature
import eu.gn33.papricot.core.signing.SignatureChecker
import eu.gn33.papricot.core.signing.SignatureIntegrity
import eu.gn33.papricot.core.signing.SignatureVerdict
import eu.gn33.papricot.core.signing.TrustedCertificates
import eu.gn33.papricot.core.testing.engine.ValidationFixtures
import eu.gn33.papricot.core.testing.engine.copyAssetToFile
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * What the app says of signatures (docs/adr/0062-signature-validation.md), read through the isolated engine and checked as
 * the app checks them, is what pyHanko says of the same files.
 */
@RunWith(AndroidJUnit4::class)
class SignatureValidationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val engine = RemoteDocumentEngine(context)
    private val folder = File(context.cacheDir, "validation")
    private val trusted = TrustedCertificates(File(folder, "trusted"))
    private val checker = SignatureChecker(trusted, CertificateStore(context, File(folder, "own"), prefix = "validation-test-"))

    @Before
    fun startWithNothingTrusted() {
        folder.deleteRecursively()
    }

    @After
    fun tearDown() {
        engine.close()
        folder.deleteRecursively()
    }

    private suspend fun check(file: File): List<CheckedSignature> {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).use { source ->
            engine.openOrFail(source).use { checker.check(it) }
        }
    }

    private suspend fun trustRoot() {
        val bytes = instrumentation.context.assets.open(ROOT).use { it.readBytes() }
        assertThat(trusted.add(checkNotNull(TrustedCertificates.readCertificate(bytes)))).isTrue()
    }

    @Test
    fun testDocumentsAreJudgedAsPyHankoJudgesThem() = runTest {
        trustRoot()
        for ((name, expected) in ValidationFixtures.expected(instrumentation.context)) {
            val found = check(instrumentation.context.copyAssetToFile(ValidationFixtures.assetOf(name), context.cacheDir))
            assertWithMessage(name).that(found).hasSize(expected.size)
            for ((signature, told) in found.zip(expected)) {
                val what = "$name, ${told.field}"
                val integrity = when {
                    !told.isReadable -> SignatureIntegrity.Unreadable
                    told.isIntact && told.isValid && !told.isUnclear -> SignatureIntegrity.Intact
                    else -> SignatureIntegrity.Broken
                }
                assertWithMessage(what).that(signature.integrity).isEqualTo(integrity)
                if (integrity == SignatureIntegrity.Intact) {
                    assertWithMessage(what).that(signature.trust.isTrusted).isEqualTo(told.isTrusted)
                }
            }
        }
    }

    @Test
    fun nothingIsTrustedThatNobodyTrusts() = runTest {
        val file = instrumentation.context.copyAssetToFile(ValidationFixtures.assetOf("valid"), context.cacheDir)
        assertThat(check(file).single().verdict).isEqualTo(SignatureVerdict.NotTrusted)
        trustRoot()
        assertThat(check(file).single().verdict).isEqualTo(SignatureVerdict.Valid)
        trusted.clear()
        assertThat(check(file).single().verdict).isEqualTo(SignatureVerdict.NotTrusted)
    }

    @Test
    fun signedCorpusFilesAreJudgedAsPyHankoJudgesThem() = runTest {
        assumeTrue("No corpus at $CORPUS; run tools/corpus/push.sh first", File(CORPUS).canRead())
        for ((path, expected) in SIGNED) {
            val found = check(File(CORPUS, path))
            found.forEach { Log.i("SignatureValidation", "$path: ${it.integrity} ${it.signature.later} ${it.trust} ${it.verdict}") }
            assertWithMessage(path).that(found.map { it.integrity }).isEqualTo(expected)
        }
    }

    private companion object {
        const val ROOT = "papricot-fixtures/certificates/root.pem"
        const val CORPUS = "/data/local/tmp/papricot-corpus"
        const val VERA = "verapdf/PDF_A-2b/6.1 File structure/6.1.12 Permissions/veraPDF test suite 6-1-12-t02-"
        const val VERA_4 = "verapdf/PDF_A-4/6.1 File structure/6.1.11 Permissions/veraPDF test suite 6-1-11-t01-pass-a.pdf"

        /** Every signed file of the corpus, with what pyHanko 0.38.2 says of it; the unreadable ones it cannot read either. */
        val SIGNED = mapOf(
            "forms/gpo-public-law-118-1.pdf" to listOf(SignatureIntegrity.Intact),
            "forms/gpo-public-law-118-2.pdf" to listOf(SignatureIntegrity.Intact),
            "qpdf/qpdf/digitally-signed.pdf" to listOf(SignatureIntegrity.Intact),
            VERA_4 to listOf(SignatureIntegrity.Broken),
            "${VERA}pass-a.pdf" to listOf(SignatureIntegrity.Broken),
            "${VERA}fail-a.pdf" to listOf(SignatureIntegrity.Broken),
            "${VERA}fail-b.pdf" to listOf(SignatureIntegrity.Broken),
            "${VERA}fail-c.pdf" to listOf(SignatureIntegrity.Broken),
            "pdfium/two_signatures.pdf" to listOf(SignatureIntegrity.Unreadable, SignatureIntegrity.Unreadable),
            "pdfium/signature_reason.pdf" to listOf(SignatureIntegrity.Unreadable),
        )
    }
}
