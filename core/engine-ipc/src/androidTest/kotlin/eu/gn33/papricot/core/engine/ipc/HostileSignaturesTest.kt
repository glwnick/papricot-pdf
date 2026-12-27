// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentSignature
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.signing.CertificateStore
import eu.gn33.papricot.core.signing.CheckedSignature
import eu.gn33.papricot.core.signing.SignatureChecker
import eu.gn33.papricot.core.signing.SignatureIntegrity
import eu.gn33.papricot.core.signing.TrustedCertificates
import eu.gn33.papricot.core.testing.engine.TestPdf
import eu.gn33.papricot.core.testing.engine.assertThrowsSuspending
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Documents made to stop whoever checks their signatures, and an engine that answers anything for them
 * (docs/adr/0062-signature-validation.md): the app says that they cannot be checked or are not valid, in a moment, and the
 * engine goes on.
 */
@RunWith(AndroidJUnit4::class)
class HostileSignaturesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "hostile-signatures")
    private val engine = RemoteDocumentEngine(context)
    private val checker = SignatureChecker(
        TrustedCertificates(File(folder, "trusted")),
        CertificateStore(context, File(folder, "own"), prefix = "hostile-test-")
    )

    @After
    fun tearDown() {
        engine.close()
        folder.deleteRecursively()
    }

    /** A document whose form lists [fields], objects of its own from number 5 on. */
    private fun document(fields: List<String>): ByteArray = TestPdf.of(
        listOf(
            "<</Type/Catalog/Pages 2 0 R/AcroForm 4 0 R>>",
            "<</Type/Pages/Kids[3 0 R]/Count 1>>",
            "<</Type/Page/Parent 2 0 R/MediaBox[0 0 200 200]>>",
            "<</SigFlags 3/Fields[${fields.indices.joinToString(" ") { "${it + FIRST_FIELD} 0 R" }}]>>",
        ) + fields,
    )

    private fun field(value: String, more: String = "") = "<</FT/Sig/T(S)/V $value$more>>"

    private fun signature(range: String, contents: String = "<3080>", more: String = "") =
        "<</Type/Sig/Filter/Adobe.PPKLite/SubFilter/ETSI.CAdES.detached/ByteRange $range/Contents $contents$more>>"

    private suspend fun check(document: ByteArray): List<CheckedSignature> =
        engine.openOrFail(ByteArraySource("hostile.pdf", document)).use { checker.check(it) }

    /** Checks the document of [fields], within a time nobody minds, and that the engine opens others after it. */
    private fun checked(what: String, fields: List<String>): List<CheckedSignature> = runBlocking {
        val start = System.nanoTime()
        val found = check(document(fields))
        val took = (System.nanoTime() - start) / NANOS_PER_MS
        assertWithMessage("$what, in ms").that(took).isLessThan(LIMIT_MS)
        assertWithMessage(what).that(found.filter { it.integrity == SignatureIntegrity.Intact }).isEmpty()
        assertWithMessage(what).that(check(document(emptyList()))).isEmpty()
        found
    }

    @Test
    fun rangesThatMakeNoSenseCoverNothing() {
        val ranges = listOf(
            "[]", "[0 1 2]", "[0 10 20 30 40]", "[0 -1 5 10]", "[5 10 20 30]", "[0 50 10 30]", "[0 10 20 -30]", "[0 0 0 0]",
            "[0 2147483647 2147483647 2147483647]", "[0 10 20 99999999999999999999]", "[/A(b)null 1.5]", "7", "null", "[0 10 14 100000]",
            "[0 1 2147483647 2147483647]", "[1 0 R 1 0 R 1 0 R 1 0 R]", "[-2147483648 -2147483648 -2147483648 -2147483648]",
        )
        for (range in ranges) {
            val found = checked(range, listOf(field(signature(range))))
            assertWithMessage(range).that(found.map { it.signature.covered }).containsExactly(null)
        }
    }

    @Test
    fun aHugeSignatureIsLeftUnread() {
        val contents = "<" + "30".repeat(DocumentSignature.MAX_CONTENTS + 1) + ">"
        val found = checked("huge", listOf(field(signature("[0 10 20 30]", contents)))).single()
        assertThat(found.signature.contents).isEmpty()
        assertThat(found.integrity).isEqualTo(SignatureIntegrity.Unreadable)
    }

    @Test
    fun theLargestSignatureReadIsNestedWithoutEnd() {
        val contents = "<" + "3080".repeat(DocumentSignature.MAX_CONTENTS / 2) + ">"
        val found = checked("nested", listOf(field(signature("[0 10 20 30]", contents)))).single()
        assertThat(found.signature.contents).hasLength(DocumentSignature.MAX_CONTENTS)
        assertThat(found.integrity).isEqualTo(SignatureIntegrity.Unreadable)
    }

    @Test
    fun onlySoManySignaturesAreRead() {
        val found = checked("many", List(MANY) { field(signature("[0 ${it + 10} ${it + 16} 30]")) })
        assertThat(found).hasSize(DocumentSignature.MAX_IN_DOCUMENT)
    }

    @Test
    fun longTextsAreCutShort() {
        val long = "x".repeat(MANY * MANY)
        // One text for all of them: the document alone takes 64 MB of the test's memory.
        val field = field(signature("[0 10 20 30]", more = "/Name($long)/Reason($long)/Location($long)/M($long)"))
        val found = checked("texts", List(DocumentSignature.MAX_IN_DOCUMENT) { field })
        assertThat(found).hasSize(DocumentSignature.MAX_IN_DOCUMENT)
        assertThat(found.first().signature.claims.name).hasLength(DocumentSignature.MAX_TEXT)
    }

    @Test
    fun fieldsInACircleAndNoFieldsAtAllEnd() {
        val circle = listOf("<</FT/Sig/T(A)/Kids[6 0 R 5 0 R]>>", "<</T(B)/Kids[5 0 R 6 0 R]/V 6 0 R>>")
        assertThat(checked("circle", circle).size).isAtMost(1)
        for (value in listOf("5 0 R", "999 0 R", "(text)", "[]", "<<>>", "<</Contents 5 0 R/ByteRange 5 0 R/Reference 5 0 R>>")) {
            val _ = checked(value, listOf(field(value)))
        }
        val lock = "<</TransformMethod/FieldMDP/TransformParams<</Action/Include/Fields[5 0 R(S)null]>>>>"
        val _ = checked("references", listOf(field(signature("[0 10 20 30]", more = "/Reference[${lock.repeat(MANY)}]"))))
    }

    /** An engine a document took over, which says [reply] of its signatures and gives [bytes] of each. */
    private fun session(reply: SignaturesReply, bytes: (offset: Int) -> ByteArray? = { null }): RemoteSession {
        val remote = object : IEngineSession.Default() {
            override fun signatures(requestId: Long, first: Int) = reply
            override fun signatureContents(index: Int, offset: Int) = BytesReply().apply { this.bytes = bytes(offset) }
            override fun digestOf(requestId: Long, firstEnd: Long, secondStart: Long, end: Long, algorithm: Int) = BytesReply()
        }
        return RemoteSession(remote, DocumentInfo(pageCount = 1, metadata = DocumentMetadata()), SharedMemoryPool(0))
    }

    private fun reply(isEndless: Boolean = false, change: ReadSignatureParcel.() -> Unit = {}) = SignaturesReply().apply {
        val parcel = ReadSignatureParcel().apply {
            certification = -1
            change()
        }
        signatures = arrayOf(parcel)
        more = isEndless
    }

    @Test
    fun signaturesTheEngineMakesUpAreDamage() = runBlocking {
        val hostile = mapOf(
            "a format there is none of" to reply { format = 99 },
            "changes there are none of" to reply { later = -1 },
            "a certification there is none of" to reply { certification = 99 },
            "less than nothing" to reply { contentsSize = -1 },
            "more than fits" to reply { contentsSize = Int.MAX_VALUE },
            "contents that never come" to reply { contentsSize = 10 },
            "half a range" to reply { covered = longArrayOf(1, 2) },
            "a range that ends before it starts" to reply { covered = longArrayOf(10, 5, -1) },
            "a text longer than any" to reply { name = "x".repeat(DocumentSignature.MAX_TEXT + 1) },
        )
        for ((what, reply) in hostile) {
            val failure = runCatching { session(reply).signatures() }.exceptionOrNull()
            assertWithMessage(what).that(failure).isInstanceOf(DocumentDamagedException::class.java)
        }
        assertThrowsSuspending<DocumentDamagedException> { session(reply { contentsSize = 10 }) { ByteArray(11) }.signatures() }
        assertThat(session(reply(isEndless = true)).signatures()).hasSize(DocumentSignature.MAX_IN_DOCUMENT)
        assertThat(session(SignaturesReply().apply { more = true }).signatures()).isEmpty()
        val whole = session(reply { contentsSize = 10 }) { offset -> ByteArray(minOf(3, 10 - offset)) }
        assertThat(whole.signatures().single().contents).hasLength(10)
    }

    private companion object {
        const val FIRST_FIELD = 5
        const val MANY = 500
        const val LIMIT_MS = 10_000L
        const val NANOS_PER_MS = 1_000_000L
    }
}
