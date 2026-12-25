// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.engine.TestCertificates
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore

/** PKCS#12 files as programs of every age write them, and files that are none. */
class Pkcs12FileTest {
    private val password = TestCertificates.PASSWORD.toCharArray()

    private fun bytes(asset: String) = File("../testing/src/main/assets", asset).readBytes()

    @Test
    fun filesOfEveryAgeOpenWithTheirWholeChain() {
        val names = mapOf(
            TestCertificates.RSA to "Ana Pop",
            TestCertificates.EC to "Dan Stan",
            TestCertificates.LEGACY to "Ana Pop",
            TestCertificates.EC_LEGACY to "Dan Stan",
            TestCertificates.OLDEST to "Ana Pop",
            TestCertificates.BARE to "Ana Pop",
            TestCertificates.EXPIRED to "Old Stamp",
        )
        for ((asset, name) in names) {
            val opened = Pkcs12File.open(bytes(asset), password)
            assertWithMessage(asset).that(opened).isInstanceOf(Pkcs12Result.Opened::class.java)
            opened as Pkcs12Result.Opened
            assertWithMessage(asset).that(opened.chain.map { it.subjectName.name })
                .containsExactly(name, "Papricot Test Authority", "Papricot Test Root").inOrder()
            assertWithMessage(asset).that(KeyPairs.match(opened.key, opened.chain.first().publicKey)).isTrue()
        }
    }

    @Test
    fun aWrongPasswordIsSaidToBeOne() {
        for (asset in listOf(TestCertificates.RSA, TestCertificates.LEGACY, TestCertificates.OLDEST, TestCertificates.BARE)) {
            for (wrong in listOf("", "Papricot", "papricot ", "паприка")) {
                assertWithMessage("$asset with '$wrong'").that(Pkcs12File.open(bytes(asset), wrong.toCharArray()))
                    .isEqualTo(Pkcs12Result.WrongPassword)
            }
        }
    }

    @Test
    fun anEmptyPasswordOpensAFileWithNone() {
        val opened = Pkcs12File.open(bytes(TestCertificates.RSA), password) as Pkcs12Result.Opened
        val store = KeyStore.getInstance("PKCS12").apply { load(null) }
        store.setKeyEntry("ana", opened.key, CharArray(0), opened.chain.toTypedArray())
        val written = ByteArrayOutputStream().also { store.store(it, CharArray(0)) }.toByteArray()
        assertThat(Pkcs12File.open(written, CharArray(0))).isInstanceOf(Pkcs12Result.Opened::class.java)
    }

    @Test
    fun certificatesAloneAreNoKey() {
        val opened = Pkcs12File.open(bytes(TestCertificates.RSA), password) as Pkcs12Result.Opened
        val store = KeyStore.getInstance("PKCS12").apply { load(null) }
        store.setCertificateEntry("root", opened.chain.last())
        val written = ByteArrayOutputStream().also { store.store(it, password) }.toByteArray()
        assertThat(Pkcs12File.open(written, password)).isEqualTo(Pkcs12Result.NoKey)
    }

    @Test
    fun whatIsNoSuchFileIsSaidToBeNone() {
        val whole = bytes(TestCertificates.LEGACY)
        for (other in listOf(ByteArray(0), ByteArray(100), "%PDF-1.7".encodeToByteArray(), whole.copyOf(whole.size / 2))) {
            assertThat(Pkcs12File.open(other, password)).isEqualTo(Pkcs12Result.NotPkcs12)
        }
    }

    /** A file with any byte changed is refused, or opens as it was where the byte means nothing; it never throws. */
    @Test
    fun aDamagedFileNeverStopsTheApp() {
        val whole = bytes(TestCertificates.LEGACY)
        for (index in whole.indices step DAMAGE_STEP) {
            for (change in listOf(0x01, 0x80, 0xFF)) {
                val damaged = whole.copyOf().also { it[index] = (it[index].toInt() xor change).toByte() }
                val result = Pkcs12File.open(damaged, password)
                if (result is Pkcs12Result.Opened) assertThat(KeyPairs.match(result.key, result.chain.first().publicKey)).isTrue()
            }
        }
    }

    private companion object {
        const val DAMAGE_STEP = 7
    }
}
