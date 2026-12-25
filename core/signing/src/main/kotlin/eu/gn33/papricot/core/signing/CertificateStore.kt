// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import android.content.Context
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.ProviderException
import java.security.cert.X509Certificate
import java.time.Instant

/** Where a certificate comes from: [Imported] from a file or [Made] here, its key in the app's own keystore, or [Android]'s own. */
enum class CertificateSource(internal val prefix: String) { Imported("imported-"), Made("made-"), Android("android-") }

/** A certificate documents can be signed with. [chain] has its own first, then who issued it, as far as known. */
class SavedCertificate internal constructor(val id: String, val source: CertificateSource, val chain: List<X509Certificate>) {
    val certificate: X509Certificate get() = chain.first()
}

/** What became of a PKCS#12 file: the certificate, now saved, or why there is none. */
sealed interface ImportResult {
    class Imported(val certificate: SavedCertificate) : ImportResult

    /** The same certificate is saved already. */
    class Known(val certificate: SavedCertificate) : ImportResult

    data object WrongPassword : ImportResult

    data object NotPkcs12 : ImportResult

    data object NoKey : ImportResult

    /** Its key is of a kind, or protected in a way, that this app or this device does not know. */
    data object Unsupported : ImportResult
}

/**
 * The certificates documents are signed with (docs/adr/0060-certificates.md). Private keys are only ever in Android's
 * keystore ([KeystoreCertificates]) or stay with Android's own certificates ([AndroidCertificates]), whose names are all that
 * [directory] keeps. Calls take turns and leave the main thread by themselves; they throw [IOException] when the keystore or
 * the storage fails.
 */
class CertificateStore(
    context: Context,
    directory: File,
    prefix: String = "certificate-",
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val own = KeystoreCertificates(prefix)
    private val android = AndroidCertificates(context, directory)
    private val turns = Mutex()
    private val counted = MutableStateFlow(0)

    /** How many certificates there are; up to date after [all] and every change. */
    val count: StateFlow<Int> = counted.asStateFlow()

    /** Counts the certificates without reading them, for [count]. */
    suspend fun refresh() = alone { }

    /** Every certificate that can be used, newest first, Android's own last. Those Android no longer has are forgotten. */
    suspend fun all(): List<SavedCertificate> = alone { own.all() + android.all() }

    /** Imports what the PKCS#12 file [bytes] holds under [password]; neither is kept. */
    suspend fun import(bytes: ByteArray, password: CharArray): ImportResult = alone {
        when (val opened = Pkcs12File.open(bytes, password)) {
            Pkcs12Result.WrongPassword -> ImportResult.WrongPassword
            Pkcs12Result.NotPkcs12 -> ImportResult.NotPkcs12
            Pkcs12Result.NoKey -> ImportResult.NoKey
            Pkcs12Result.Unsupported -> ImportResult.Unsupported
            is Pkcs12Result.Opened -> {
                val known = own.all().firstOrNull { it.certificate == opened.chain.first() }
                if (known != null) {
                    ImportResult.Known(known)
                } else {
                    own.import(opened.key, opened.chain)?.let { ImportResult.Imported(it) } ?: ImportResult.Unsupported
                }
            }
        }
    }

    /** Makes a certificate for [owner], signed by itself. */
    suspend fun make(owner: CertificateOwner, now: Instant = Instant.now()): SavedCertificate = alone { own.make(owner, now) }

    /**
     * Adds the certificate of Android's own that the user chose for this app, by the [name] Android gives it; null if it
     * cannot sign documents, or Android does not give it.
     */
    suspend fun addFromAndroid(name: String): SavedCertificate? = alone { android.add(name) }

    /** Takes [certificate] off the list, and its key out of the keystore; one of Android's own stays in Android. */
    suspend fun delete(certificate: SavedCertificate) = alone {
        if (certificate.source == CertificateSource.Android) android.forget(certificate) else own.delete(certificate)
    }

    /** Puts one of Android's own back that was taken off the list; null if Android no longer gives it. */
    suspend fun restore(certificate: SavedCertificate): SavedCertificate? {
        require(certificate.source == CertificateSource.Android) { "Its key is gone" }
        return addFromAndroid(AndroidCertificates.nameOf(certificate))
    }

    /** What to sign with as [certificate]; null if its key is gone, or Android no longer gives it to this app. */
    suspend fun identity(certificate: SavedCertificate): SigningIdentity? = alone {
        val key = if (certificate.source == CertificateSource.Android) android.keyOf(certificate) else own.keyOf(certificate)
        key?.let { SigningIdentity(it, certificate.chain) }
    }

    /** Deletes every certificate and key, and forgets Android's own. */
    suspend fun clear() = alone {
        own.clear()
        android.clear()
    }

    /** Runs [block], counts again, and gives the keystore's ways of failing as an [IOException]. */
    private suspend fun <T> alone(block: () -> T): T = turns.withLock {
        withContext(io) {
            try {
                block().also { counted.value = own.count + android.count }
            } catch (e: GeneralSecurityException) {
                throw IOException("The Android Keystore refused", e)
            } catch (e: ProviderException) {
                throw IOException("The Android Keystore failed", e)
            }
        }
    }

    companion object {
        /** The store's folder, in storage Android never backs up. */
        const val FOLDER: String = "certificates"
    }
}
