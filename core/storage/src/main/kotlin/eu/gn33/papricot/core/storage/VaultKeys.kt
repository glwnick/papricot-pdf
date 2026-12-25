// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.UserNotAuthenticatedException
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The vault's keys: [Open] always works for the app, [Locked] only shortly after the user confirmed it is them. */
enum class VaultKey(internal val code: Byte) { Open(1), Locked(2) }

/** Seals and opens the vault's files. [seal] and [open] throw [VaultLockedException] until the user confirms it is them. */
interface VaultKeys {
    /** [plain] encrypted with [key], made if there is none, and authenticated together with [context]. */
    fun seal(key: VaultKey, plain: ByteArray, context: ByteArray): ByteArray

    /** What [sealed] holds; null if it can never be read again: changed, or its key is gone. */
    fun open(key: VaultKey, sealed: ByteArray, context: ByteArray): ByteArray?

    fun delete(key: VaultKey)
}

/**
 * AES-256 keys in GCM mode made in the Android Keystore under [prefix], which gives no app the keys themselves. The
 * locked one is tied to the device's screen lock: it works for [usableSeconds] after the user confirmed it is them with
 * it or with their fingerprint or face, and Android destroys it when the screen lock is removed.
 */
class KeystoreVaultKeys(
    private val prefix: String = "signatures",
    private val usableSeconds: Int = USABLE_SECONDS,
) : VaultKeys {
    override fun seal(key: VaultKey, plain: ByteArray, context: ByteArray): ByteArray = guarded {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        try {
            cipher.init(Cipher.ENCRYPT_MODE, find(key) ?: make(key))
        } catch (expected: KeyPermanentlyInvalidatedException) {
            // The key is there but lost for good, as after the screen lock was removed: what it sealed is lost anyway.
            cipher.init(Cipher.ENCRYPT_MODE, make(key))
        }
        cipher.updateAAD(context)
        byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + cipher.doFinal(plain)
    }

    override fun open(key: VaultKey, sealed: ByteArray, context: ByteArray): ByteArray? = guarded {
        val secret = find(key)
        val ivSize = sealed.firstOrNull()?.toInt() ?: 0
        if (secret == null || ivSize != IV_BYTES || sealed.size < 1 + IV_BYTES + TAG_BITS / Byte.SIZE_BITS) return@guarded null
        try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(TAG_BITS, sealed, 1, IV_BYTES))
            cipher.updateAAD(context)
            cipher.doFinal(sealed, 1 + IV_BYTES, sealed.size - 1 - IV_BYTES)
        } catch (expected: KeyPermanentlyInvalidatedException) {
            null
        } catch (expected: AEADBadTagException) {
            null
        }
    }

    override fun delete(key: VaultKey) = guarded { keystore().deleteEntry(aliasOf(key)) }

    private fun find(key: VaultKey): SecretKey? = try {
        keystore().getKey(aliasOf(key), null) as SecretKey?
    } catch (expected: UnrecoverableKeyException) {
        null
    }

    private fun make(key: VaultKey): SecretKey {
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        val spec = KeyGenParameterSpec.Builder(aliasOf(key), purposes)
            .setKeySize(KEY_BITS)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        if (key == VaultKey.Locked) spec.usableOnlyAfterConfirming()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(spec.build())
            generateKey()
        }
    }

    private fun KeyGenParameterSpec.Builder.usableOnlyAfterConfirming() {
        setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setUserAuthenticationParameters(
                usableSeconds,
                KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL,
            )
        } else {
            @Suppress("DEPRECATION")
            setUserAuthenticationValidityDurationSeconds(usableSeconds)
        }
    }

    private fun aliasOf(key: VaultKey) = "$prefix-${key.name.lowercase()}"

    private fun keystore() = KeyStore.getInstance(PROVIDER).apply { load(null) }

    /** Runs [block], with the Keystore's many ways of failing told apart: not confirmed yet, or it does not work now. */
    private fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: UserNotAuthenticatedException) {
        throw VaultLockedException(e)
    } catch (e: GeneralSecurityException) {
        throw IOException("The Android Keystore refused", e)
    } catch (e: ProviderException) {
        throw IOException("The Android Keystore failed", e)
    }

    companion object {
        /** How long the locked key works after the user confirmed it is them: enough to read or save signatures. */
        const val USABLE_SECONDS: Int = 60
        private const val PROVIDER = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val TAG_BITS = 128
        private const val IV_BYTES = 12
    }
}
