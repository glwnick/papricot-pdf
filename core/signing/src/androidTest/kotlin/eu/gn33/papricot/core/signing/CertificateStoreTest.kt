// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.testing.engine.TestCertificates
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.time.Instant
import java.time.temporal.ChronoUnit

/** Certificates in the device's own keystore (docs/adr/0060-certificates.md). */
@RunWith(AndroidJUnit4::class)
class CertificateStoreTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val directory = File(instrumentation.targetContext.cacheDir, "certificates-test")
    private val store = newStore()

    /** As the app has it after it starts again. */
    private fun newStore() = CertificateStore(instrumentation.targetContext, directory, prefix = PREFIX)

    @After
    fun clear() {
        runBlocking { store.clear() }
        directory.deleteRecursively()
    }

    private fun asset(name: String) = instrumentation.context.assets.open(name).use { it.readBytes() }

    private suspend fun import(asset: String, password: String = TestCertificates.PASSWORD) =
        store.import(asset(asset), password.toCharArray())

    @Test
    fun importedCertificatesSignAndTheirKeysCannotBeRead() = runBlocking {
        for ((asset, name) in listOf(TestCertificates.RSA to "Ana Pop", TestCertificates.EC to "Dan Stan")) {
            val imported = (import(asset) as ImportResult.Imported).certificate
            assertThat(imported.source).isEqualTo(CertificateSource.Imported)
            assertThat(
                imported.chain.map { it.subjectName.name }
            ).containsExactly(name, "Papricot Test Authority", "Papricot Test Root").inOrder()
            assertSigns(imported)
        }
        assertThat(store.count.value).isEqualTo(2)
        assertThat(newStore().all().map { it.certificate.subjectName.name }).containsExactly("Ana Pop", "Dan Stan")
        Unit
    }

    /** What the keystore gives for a key is only its name: nothing in memory or in the app's files holds the key. */
    private suspend fun assertSigns(certificate: SavedCertificate) {
        val identity = checkNotNull(newStore().identity(certificate))
        assertThat(identity.key.encoded).isNull()
        assertThat(identity.key.format).isNull()
        assertThat(directory.walkTopDown().filter { it.isFile }.toList()).isEmpty()
        val signer = PadesSigner(identity)
        val signature = signer.sign(MessageDigest.getInstance("SHA-256").digest(ByteArray(1)))
        assertThat(signature.size).isIn(1..signer.maxBytes)
    }

    @Test
    fun aWrongPasswordKeepsNothing() = runBlocking {
        assertThat(import(TestCertificates.RSA, "wrong")).isEqualTo(ImportResult.WrongPassword)
        assertThat(store.import("%PDF-1.7".encodeToByteArray(), CharArray(0))).isEqualTo(ImportResult.NotPkcs12)
        assertThat(store.all()).isEmpty()
        val aliases = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.aliases().toList()
        assertThat(aliases.filter { it.startsWith(PREFIX) }).isEmpty()
        assertThat(store.count.value).isEqualTo(0)
    }

    @Test
    fun theSameCertificateIsKeptOnce() = runBlocking {
        val first = (import(TestCertificates.RSA) as ImportResult.Imported).certificate
        val again = import(TestCertificates.LEGACY) as ImportResult.Known
        assertThat(again.certificate.id).isEqualTo(first.id)
        assertThat(store.all()).hasSize(1)
        Unit
    }

    /** Android 9 knows only the second a key was added in, so several added at once would come in any order. */
    @Test
    fun theNewestComesFirstEvenWithinASecond() = runBlocking {
        repeat(TIMES) {
            val added = listOf(TestCertificates.EXPIRED, TestCertificates.RSA, TestCertificates.EC).map { asset ->
                (import(asset) as ImportResult.Imported).certificate.id
            }
            assertThat(newStore().all().map { it.id }).containsExactlyElementsIn(added.reversed()).inOrder()
            store.clear()
        }
    }

    @Test
    fun aCertificateMadeHereNamesItsOwnerAndSigns() = runBlocking {
        val now = Instant.now()
        val made = store.make(CertificateOwner("Ioana Știrbu", "ioana@example.com", "Atelier Știrbu"), now)
        assertThat(made.source).isEqualTo(CertificateSource.Made)
        val certificate = made.certificate
        assertThat(certificate.subjectName).isEqualTo(CertificateName("Ioana Știrbu", "Atelier Știrbu", "ioana@example.com", ""))
        assertThat(certificate.isSelfSigned).isTrue()
        certificate.verify(certificate.publicKey)
        certificate.checkValidity()
        assertThat(ChronoUnit.DAYS.between(now, certificate.notAfter.toInstant())).isIn(1825L..1827L)
        assertThat(certificate.basicConstraints).isEqualTo(-1)
        assertSigns(made)
    }

    @Test
    fun aDeletedCertificateIsGoneWithItsKey() = runBlocking {
        val imported = (import(TestCertificates.RSA) as ImportResult.Imported).certificate
        val made = store.make(CertificateOwner("Ana Pop"))
        store.delete(imported)
        assertThat(store.identity(imported)).isNull()
        assertThat(store.all().map { it.id }).containsExactly(made.id)
        assertThat(store.count.value).isEqualTo(1)
        store.clear()
        assertThat(store.all()).isEmpty()
        assertThat(store.identity(made)).isNull()
    }

    @Test
    fun aNameAndroidGivesNoCertificateForIsNotKept() = runBlocking {
        assertThat(store.addFromAndroid("no such certificate")).isNull()
        assertThat(store.all()).isEmpty()
    }

    private companion object {
        const val TIMES = 5
        const val PREFIX = "certificate-test-"
    }
}
