// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DigestAlgorithm
import eu.gn33.papricot.core.engine.api.DocumentSignature
import eu.gn33.papricot.core.engine.api.LaterChanges
import eu.gn33.papricot.core.engine.api.SignatureFormat
import eu.gn33.papricot.core.engine.api.SignedBytes
import eu.gn33.papricot.core.model.Certification
import eu.gn33.papricot.core.testing.engine.TestCertificates
import kotlinx.coroutines.test.runTest
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.time.Instant
import kotlin.random.Random

/**
 * What the checker makes of the signatures in the validation fixtures (`tools/fixtures/make_validation.py`), read from the
 * files as text; with the engine they are checked in `:core:engine-ipc`.
 */
class SignatureCheckerTest {
    private val root = certificate("root.pem")
    private val byUser = TrustAnchors(system = emptyList(), user = listOf(root), own = emptyList())
    private val nobody = TrustAnchors(emptyList(), emptyList(), emptyList())

    private fun certificate(name: String): X509Certificate =
        checkNotNull(TrustedCertificates.readCertificate(File(ASSETS, "certificates/$name").readBytes()))

    /** The signatures in the validation fixture [name], checked with [anchors] trusted. */
    private suspend fun checked(name: String, anchors: TrustAnchors = byUser, now: Instant = NOW): List<CheckedSignature> {
        val file = File(ASSETS, "validation/$name.pdf").readBytes()
        return signaturesIn(file).map { signature -> check(signature, anchors, now) { digest(file, it.first, it.second) } }
    }

    private suspend fun check(
        signature: DocumentSignature,
        anchors: TrustAnchors,
        now: Instant = NOW,
        digestOf: (Pair<SignedBytes, DigestAlgorithm>) -> ByteArray,
    ) = SignatureChecker.checkOne(signature, anchors, now) { covered, algorithm -> digestOf(covered to algorithm) }

    private fun digest(file: ByteArray, covered: SignedBytes, algorithm: DigestAlgorithm): ByteArray =
        MessageDigest.getInstance(algorithm.javaName).run {
            update(file, 0, covered.firstEnd.toInt())
            update(file, covered.secondStart.toInt(), (covered.end - covered.secondStart).toInt())
            digest()
        }

    @Test
    fun rightSignaturesOfTrustedPeopleAreValid() = runTest {
        for (name in listOf("valid", "valid-old-format", "timestamped")) {
            val signature = checked(name).single()
            assertWithMessage(name).that(signature.integrity).isEqualTo(SignatureIntegrity.Intact)
            assertWithMessage(name).that(signature.trust).isEqualTo(CertificateTrust.ByUser)
            assertWithMessage(name).that(signature.verdict).isEqualTo(SignatureVerdict.Valid)
            assertThat(signature.signer?.subjectName?.name).isEqualTo("Ana Pop")
            assertThat(signature.chain).hasSize(3)
        }
        val (first, second) = checked("two")
        assertThat(first.signer?.subjectName?.name).isEqualTo("Ana Pop")
        assertThat(second.signer?.subjectName?.name).isEqualTo("Dan Stan")
        assertThat(listOf(first, second).verdict()).isEqualTo(SignatureVerdict.Valid)
    }

    @Test
    fun trustComesFromTheSystemTheUserOrTheirOwnCertificates() = runTest {
        assertThat(checked("valid", nobody).single().trust).isEqualTo(CertificateTrust.Unknown)
        assertThat(checked("valid", nobody).single().verdict).isEqualTo(SignatureVerdict.NotTrusted)
        val bySystem = TrustAnchors(listOf(root), emptyList(), emptyList())
        assertThat(checked("valid", bySystem).single().trust).isEqualTo(CertificateTrust.BySystem)

        val signer = checkNotNull(checked("valid").single().signer)
        // The certificate itself, trusted or the user's own, needs nobody to vouch for it.
        assertThat(
            checked("valid", TrustAnchors(emptyList(), listOf(signer), emptyList())).single().trust
        ).isEqualTo(CertificateTrust.ByUser)
        assertThat(checked("valid", TrustAnchors(emptyList(), emptyList(), listOf(signer))).single().trust).isEqualTo(CertificateTrust.Own)
        assertThat(checked("self-signed").single().trust).isEqualTo(CertificateTrust.Unknown)
        // It vouches for nobody: it is no authority.
        val other = TrustAnchors(emptyList(), listOf(signer), emptyList())
        assertThat(checked("two", other).last().trust).isEqualTo(CertificateTrust.Unknown)
    }

    @Test
    fun certificatesCountOnlyInTheirTime() = runTest {
        assertThat(checked("expired").single().trust).isEqualTo(CertificateTrust.Expired)
        assertThat(checked("expired").single().verdict).isEqualTo(SignatureVerdict.NotTrusted)
        assertThat(checked("valid", now = Instant.parse("2025-01-01T00:00:00Z")).single().trust).isEqualTo(CertificateTrust.NotYetValid)
        assertThat(checked("valid", now = Instant.parse("2100-01-01T00:00:00Z")).single().trust).isEqualTo(CertificateTrust.Expired)
    }

    @Test
    fun whatWasChangedOrForgedIsInvalid() = runTest {
        for (name in listOf("tampered", "forged")) {
            val signature = checked(name).single()
            assertWithMessage(name).that(signature.integrity).isEqualTo(SignatureIntegrity.Broken)
            assertWithMessage(name).that(signature.verdict).isEqualTo(SignatureVerdict.Invalid)
            assertWithMessage(name).that(signature.timestamp).isNull()
        }
    }

    @Test
    fun aWayToSignThatCanBeForgedIsNotTrusted() = runTest {
        val signature = checked("sha1").single()
        assertThat(signature.integrity).isEqualTo(SignatureIntegrity.Intact)
        assertThat(signature.trust).isEqualTo(CertificateTrust.Outdated)
        assertThat(signature.verdict).isEqualTo(SignatureVerdict.NotTrusted)
    }

    @Test
    fun aTimestampTellsATimeOnlyByOneWhoMayGiveIt() = runTest {
        val timestamp = checkNotNull(checked("timestamped").single().timestamp)
        assertThat(timestamp.time).isEqualTo(NOW)
        // Ana's certificate is not one of a timestamp service.
        assertThat(timestamp.trust).isEqualTo(CertificateTrust.NotForSigning)
        assertThat(checked("valid").single().timestamp).isNull()

        val (signed, stamped) = checked("document-timestamp")
        assertThat(signed.verdict).isEqualTo(SignatureVerdict.Valid)
        assertThat(stamped.isTimestamp).isTrue()
        assertThat(stamped.integrity).isEqualTo(SignatureIntegrity.Intact)
        assertThat(stamped.timestamp?.time).isEqualTo(NOW)
        assertThat(stamped.verdict).isEqualTo(SignatureVerdict.NotTrusted)
        // It takes nothing from Ana's signature.
        assertThat(listOf(signed, stamped).verdict()).isEqualTo(SignatureVerdict.Valid)
        assertThat(listOf(stamped).verdict()).isEqualTo(SignatureVerdict.NotTrusted)
    }

    @Test
    fun whatIsNoSignatureIsNotChecked() = runTest {
        assertThat(checked("garbage").single().verdict).isEqualTo(SignatureVerdict.NotChecked)
        val good = signaturesIn(File(ASSETS, "validation/valid.pdf").readBytes()).single()
        // Nested without end, cut short, empty, and of a format given up.
        val nested = ByteArray(200_000) { if (it % 2 == 0) 0x30 else 0x80.toByte() }
        for (contents in listOf(nested, good.contents.copyOf(900), ByteArray(0), byteArrayOf(5, 0))) {
            val checked = check(good.with(contents = contents), byUser) { error("Nothing to digest for") }
            assertThat(checked.verdict).isEqualTo(SignatureVerdict.NotChecked)
            assertThat(checked.chain).isEmpty()
        }
        val old = check(good.with(format = SignatureFormat.Other), byUser) { error("Nothing to digest for") }
        assertThat(old.verdict).isEqualTo(SignatureVerdict.NotChecked)
    }

    /** Every byte of a real signature with a timestamp turned into others, and it cut short anywhere: nothing may throw. */
    @Test
    fun aSignatureDamagedAnywhereNeverStopsTheApp() = runTest {
        val file = File(ASSETS, "validation/timestamped.pdf").readBytes()
        val good = signaturesIn(file).single()
        val length = good.contents.indexOfLast { it != 0.toByte() } + 1
        val random = Random(SEED)
        val verdicts = mutableSetOf<SignatureVerdict>()
        for (index in 0 until length) {
            val damaged = good.contents.copyOf()
            damaged[index] = (damaged[index] + random.nextInt(1, BYTE_VALUES)).toByte()
            verdicts += check(good.with(contents = damaged), byUser) { digest(file, it.first, it.second) }.verdict
        }
        assertThat(verdicts).containsAtLeast(SignatureVerdict.Invalid, SignatureVerdict.NotChecked)
        for (cut in 0 until length step CUT_STEP) {
            val checked = check(good.with(contents = good.contents.copyOf(cut)), byUser) { digest(file, it.first, it.second) }
            assertWithMessage("$cut bytes").that(checked.verdict).isEqualTo(SignatureVerdict.NotChecked)
        }
    }

    @Test
    fun laterChangesCountAsTheCertificationSays() = runTest {
        val file = File(ASSETS, "validation/valid.pdf").readBytes()
        val good = signaturesIn(file).single()
        suspend fun verdict(later: LaterChanges, certification: Certification?) =
            check(good.with(later = later, certification = certification), byUser) { digest(file, it.first, it.second) }.verdict
        for (certification in listOf(null, Certification.Forms, Certification.FormsAndAnnotations)) {
            assertThat(verdict(LaterChanges.Forms, certification)).isEqualTo(SignatureVerdict.Valid)
            assertThat(verdict(LaterChanges.Other, certification)).isEqualTo(SignatureVerdict.ChangedLater)
        }
        assertThat(verdict(LaterChanges.Details, Certification.NoChanges)).isEqualTo(SignatureVerdict.Valid)
        assertThat(verdict(LaterChanges.Forms, Certification.NoChanges)).isEqualTo(SignatureVerdict.ChangedLater)
        assertThat(verdict(LaterChanges.Unknown, null)).isEqualTo(SignatureVerdict.NotChecked)
    }

    @Test
    fun aSignatureThatDoesNotCoverAllButItselfIsInvalid() = runTest {
        val good = signaturesIn(File(ASSETS, "validation/valid.pdf").readBytes()).single()
        val checked = check(good.with(covered = null, later = LaterChanges.Unknown), byUser) { error("Nothing to digest") }
        assertThat(checked.verdict).isEqualTo(SignatureVerdict.Invalid)
    }

    /** What the app makes itself is right to it as well, by either kind of key. */
    @Test
    fun theAppsOwnSignaturesAreValid() = runTest {
        for (asset in listOf(TestCertificates.RSA, TestCertificates.EC)) {
            val (key, chain) = TestCertificates.load(File(ASSETS.parentFile, asset).inputStream())
            val digest = MessageDigest.getInstance("SHA-256").digest(byteArrayOf(1, 2, 3))
            val signer = PadesSigner(SigningIdentity(key, chain))
            val made = DocumentSignature(
                "Signature",
                SignatureFormat.Cms,
                signer.sign(digest).copyOf(signer.maxBytes),
                COVERED,
                LaterChanges.None
            )
            assertThat(check(made, byUser) { digest }.verdict).isEqualTo(SignatureVerdict.Valid)
            val other = digest.clone().also { it[0]++ }
            assertThat(check(made, byUser) { other }.verdict).isEqualTo(SignatureVerdict.Invalid)
        }
    }

    /** One that vouches for itself ends a chain, however often it is there. */
    @Test
    fun aRootEndsAChain() {
        assertThat(CertificateChains.from(root, listOf(root, root))).containsExactly(root)
    }

    private fun DocumentSignature.with(
        contents: ByteArray = this.contents,
        format: SignatureFormat = this.format,
        covered: SignedBytes? = this.covered,
        later: LaterChanges = this.later,
        certification: Certification? = claims.certification,
    ) = DocumentSignature(fieldName, format, contents, covered, later, claims.copy(certification = certification))

    private companion object {
        const val SEED = 20261225
        const val BYTE_VALUES = 256
        const val CUT_STEP = 37
        val ASSETS = File("../testing/src/main/assets/papricot-fixtures")
        val NOW: Instant = Instant.parse("2026-12-25T12:00:00Z")
        val COVERED = SignedBytes(1, 2, 3)
        val RANGE = Regex("""/ByteRange\s*\[\s*0\s+(\d+)\s+(\d+)\s+(\d+)\s*]""")

        /** The signatures in the bytes of a PDF file, in the order of what they cover. */
        fun signaturesIn(file: ByteArray): List<DocumentSignature> {
            val text = String(file, Charsets.ISO_8859_1)
            return RANGE.findAll(text).map { match ->
                val (firstEnd, secondStart, length) = match.destructured.toList().map { it.toInt() }
                val contents = text.substring(firstEnd, secondStart).removeSurrounding("<", ">").chunked(2)
                val dictionary = text.lastIndexOf(" obj", firstEnd)..text.indexOf("endobj", secondStart)
                val isTimestamp = "/ETSI.RFC3161" in text.substring(dictionary)
                DocumentSignature(
                    fieldName = "",
                    format = if (isTimestamp) SignatureFormat.Timestamp else SignatureFormat.Cms,
                    contents = contents.map { it.toInt(16).toByte() }.toByteArray(),
                    covered = SignedBytes(firstEnd.toLong(), secondStart.toLong(), secondStart.toLong() + length),
                    later = LaterChanges.None,
                )
            }.sortedBy { it.covered?.end }.toList()
        }
    }
}
