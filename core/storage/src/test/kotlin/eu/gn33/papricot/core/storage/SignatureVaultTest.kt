// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The vault of handwritten signatures (docs/adr/0057-signature-vault.md), with keys in memory instead of the Keystore's. */
class SignatureVaultTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val keys = MemoryKeys()
    private var time = 0L
    private val directory get() = File(folder.root, "signatures")
    private val vault by lazy { SignatureVault(directory, keys) { ++time } }

    @Test
    fun signaturesComeBackNewestFirstAsTheyWere() = runBlocking<Unit> {
        vault.add(SignatureKind.Signature, picture(1))
        vault.add(SignatureKind.Initials, picture(2))

        val saved = SignatureVault(directory, keys).contents()

        assertThat(saved.unreadable).isEqualTo(0)
        assertThat(saved.signatures.map { it.kind }).containsExactly(SignatureKind.Initials, SignatureKind.Signature).inOrder()
        assertThat(saved.signatures.map { it.picture.bytes[0].toInt() }).containsExactly(2, 1).inOrder()
        assertThat(saved.signatures[0].picture.width to saved.signatures[0].picture.height).isEqualTo(30 to 10)
        assertThat(vault.count.value).isEqualTo(2)
    }

    @Test
    fun aFileSaysNothingOfItsSignature() = runBlocking<Unit> {
        vault.add(SignatureKind.Signature, picture(7))

        val file = directory.listFiles().orEmpty().single()

        assertThat(file.readBytes().toString(Charsets.ISO_8859_1)).doesNotContain(picture(7).bytes.toString(Charsets.ISO_8859_1))
    }

    @Test
    fun aRemovedSignatureCanGoBackWithoutItsKey() = runBlocking<Unit> {
        val signature = vault.add(SignatureKind.Signature, picture(1))
        vault.setLocked(true)
        keys.confirmed = false

        val removed = checkNotNull(vault.remove(signature.id))
        assertThat(vault.count.value).isEqualTo(0)
        vault.restore(removed)

        keys.confirmed = true
        assertThat(vault.contents().signatures.map { it.id }).containsExactly(signature.id)
    }

    @Test
    fun aLockedVaultGivesAndTakesNothingUntilTheUserConfirms() = runBlocking<Unit> {
        vault.add(SignatureKind.Signature, picture(1))
        vault.setLocked(true)
        assertThat(vault.isLocked()).isTrue()
        assertThat(keys.held).containsExactly(VaultKey.Locked)
        keys.confirmed = false

        assertThrows(VaultLockedException::class.java) { runBlocking { vault.contents() } }
        assertThrows(VaultLockedException::class.java) { runBlocking { vault.add(SignatureKind.Signature, picture(2)) } }
        assertThrows(VaultLockedException::class.java) { runBlocking { vault.setLocked(false) } }
        assertThat(vault.isLocked()).isTrue()

        keys.confirmed = true
        vault.setLocked(false)
        keys.confirmed = false
        assertThat(vault.isLocked()).isFalse()
        assertThat(vault.contents().signatures).hasSize(1)
        assertThat(keys.held).containsExactly(VaultKey.Open)
    }

    @Test
    fun anEmptyVaultStaysLocked() = runBlocking<Unit> {
        vault.setLocked(true)

        assertThat(SignatureVault(directory, keys).isLocked()).isTrue()
        vault.add(SignatureKind.Signature, picture(1))
        assertThat(keys.held).containsExactly(VaultKey.Locked)
    }

    @Test
    fun aLockCutShortIsFinishedWhenTheVaultIsRead() = runBlocking<Unit> {
        vault.add(SignatureKind.Signature, picture(1))
        val open = directory.listFiles().orEmpty().single().readBytes()
        vault.add(SignatureKind.Signature, picture(2))
        val name = directory.listFiles().orEmpty().first { it.readBytes().contentEquals(open) }.name
        keys.keepDeleted = true
        vault.setLocked(true)
        // As if the app had been stopped before it wrote the first one again.
        File(directory, name).writeBytes(open)
        keys.keepDeleted = false

        assertThat(vault.contents().signatures).hasSize(2)
        assertThat(keys.held).containsExactly(VaultKey.Locked)
    }

    @Test
    fun withoutItsKeyASignatureIsCountedAsUnreadableAndKept() = runBlocking<Unit> {
        vault.add(SignatureKind.Signature, picture(1))
        keys.delete(VaultKey.Open)

        val contents = vault.contents()

        assertThat(contents.signatures).isEmpty()
        assertThat(contents.unreadable).isEqualTo(1)
        assertThat(vault.count.value).isEqualTo(1)
        vault.clear()
        assertThat(vault.contents().unreadable).isEqualTo(0)
        assertThat(directory.listFiles().orEmpty()).isEmpty()
    }

    @Test
    fun aVaultWhoseLockedKeyIsLostIsUnlockedAndTakesNewSignatures() = runBlocking<Unit> {
        vault.add(SignatureKind.Signature, picture(1))
        vault.setLocked(true)
        keys.delete(VaultKey.Locked)

        vault.setLocked(false)
        assertThat(vault.isLocked()).isFalse()
        vault.add(SignatureKind.Initials, picture(2))

        assertThat(vault.contents().signatures.map { it.kind }).containsExactly(SignatureKind.Initials)
        assertThat(vault.contents().unreadable).isEqualTo(1)
        assertThat(keys.held).containsExactly(VaultKey.Open)
    }

    @Test
    fun aDamagedOrRenamedFileIsUnreadable() = runBlocking<Unit> {
        vault.add(SignatureKind.Signature, picture(1))
        val file = directory.listFiles().orEmpty().single()
        file.copyTo(File(directory, "0" + file.name))
        for (size in listOf(0, 3, 6, 7, 20)) File(directory, "short$size.signature").writeBytes(file.readBytes().copyOf(size))
        file.writeBytes(file.readBytes().also { it[it.size - 1] = (it.last() + 1).toByte() })

        assertThat(vault.contents().signatures).isEmpty()
        assertThat(vault.contents().unreadable).isEqualTo(7)
    }

    private fun picture(first: Int) = StampPicture(ByteArray(64) { if (it == 0) first.toByte() else 9 }, 30, 10)

    private class MemoryKeys : VaultKeys {
        private val keys = mutableMapOf<VaultKey, SecretKey>()
        var confirmed = true
        var keepDeleted = false
        val held get() = keys.keys.toSet()

        override fun seal(key: VaultKey, plain: ByteArray, context: ByteArray): ByteArray {
            check(key)
            val secret = keys.getOrPut(key) { KeyGenerator.getInstance("AES").generateKey() }
            return cipher(Cipher.ENCRYPT_MODE, secret, null, context).run { iv + doFinal(plain) }
        }

        override fun open(key: VaultKey, sealed: ByteArray, context: ByteArray): ByteArray? {
            check(key)
            val secret = keys[key]
            if (secret == null || sealed.size < IV) return null
            return try {
                cipher(Cipher.DECRYPT_MODE, secret, sealed, context).doFinal(sealed, IV, sealed.size - IV)
            } catch (expected: GeneralSecurityException) {
                null
            }
        }

        override fun delete(key: VaultKey) {
            if (!keepDeleted) keys -= key
        }

        private fun check(key: VaultKey) {
            if (key == VaultKey.Locked && !confirmed) throw VaultLockedException()
        }

        private fun cipher(mode: Int, key: SecretKey, sealed: ByteArray?, context: ByteArray) =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                if (sealed == null) init(mode, key) else init(mode, key, GCMParameterSpec(128, sealed, 0, IV))
                updateAAD(context)
            }

        private companion object {
            const val IV = 12
        }
    }
}
