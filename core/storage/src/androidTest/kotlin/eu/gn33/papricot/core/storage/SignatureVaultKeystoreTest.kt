// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.app.KeyguardManager
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.KeyStore

/** The vault of handwritten signatures with real keys of the Android Keystore (docs/adr/0057-signature-vault.md). */
@RunWith(AndroidJUnit4::class)
class SignatureVaultKeystoreTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val directory = File(context.noBackupFilesDir, "vault-test")
    private val keys = KeystoreVaultKeys(PREFIX, usableSeconds = 1)
    private val vault = SignatureVault(directory, keys)

    @Before
    @After
    fun startEmpty() {
        shell("locksettings clear --old $PIN")
        directory.deleteRecursively()
        VaultKey.entries.forEach(keys::delete)
    }

    @Test
    fun aSignatureIsReadableOnlyWithItsKey() = runBlocking<Unit> {
        vault.add(SignatureKind.Signature, PICTURE)

        val stored = directory.listFiles().orEmpty().single().readBytes()
        assertThat(stored.toString(Charsets.ISO_8859_1)).doesNotContain(PICTURE.bytes.toString(Charsets.ISO_8859_1))
        assertThat(vault.contents().signatures.single().picture.bytes).isEqualTo(PICTURE.bytes)
        val key = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.getKey("$PREFIX-open", null)
        assertWithMessage("The key itself, which must not leave the Keystore").that(key.encoded).isNull()

        keys.delete(VaultKey.Open)
        assertThat(vault.contents().signatures).isEmpty()
        assertThat(vault.contents().unreadable).isEqualTo(1)
    }

    @Test
    fun theSameSignatureIsNeverSealedTheSameWayTwice() = runBlocking<Unit> {
        repeat(2) { vault.add(SignatureKind.Signature, PICTURE) }

        assertThat(directory.listFiles().orEmpty().map { it.readBytes().toList() }.toSet()).hasSize(2)
    }

    @Test
    fun withoutAScreenLockTheVaultCannotBeLockedAndLosesNothing() = runBlocking<Unit> {
        vault.add(SignatureKind.Signature, PICTURE)

        assertThrows(IOException::class.java) { runBlocking { vault.setLocked(true) } }

        assertThat(vault.isLocked()).isFalse()
        assertThat(vault.contents().signatures).hasSize(1)
    }

    @Test
    fun theLockedKeyWaitsForTheUserAndIsLostWithTheScreenLock() {
        shell("locksettings set-pin $PIN")
        assertThat(context.getSystemService(KeyguardManager::class.java).isDeviceSecure).isTrue()

        // Android may count setting the PIN as confirming it: past that, the key does nothing.
        Thread.sleep(PAST_USABLE_MS)
        assertThrows(VaultLockedException::class.java) { keys.seal(VaultKey.Locked, PICTURE.bytes, ByteArray(0)) }

        shell("locksettings clear --old $PIN")
        assertThat(keys.open(VaultKey.Locked, ByteArray(SEALED_BYTES) { if (it == 0) 12 else 1 }, ByteArray(0))).isNull()
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.readBytes().decodeToString()
        }

    private companion object {
        const val PREFIX = "vault-test"
        const val PIN = "1357"
        const val SEALED_BYTES = 60
        const val PAST_USABLE_MS = 2_500L
        val PICTURE = StampPicture(ByteArray(500) { (it % 50).toByte() }, 20, 10)
    }
}
