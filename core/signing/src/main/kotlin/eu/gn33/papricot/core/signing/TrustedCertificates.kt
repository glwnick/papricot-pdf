// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * The certificates the user trusts to sign documents, or to vouch for who signs them, besides those Android does
 * (docs/adr/0062-signature-validation.md). They are public, and kept as they are in [directory], a file for each. Calls
 * take turns, leave the main thread by themselves, and throw [IOException] when the storage fails.
 */
class TrustedCertificates(private val directory: File, private val io: CoroutineDispatcher = Dispatchers.IO) {
    private val turns = Mutex()

    /** Android's own authorities, which do not change while the app runs but with an update of Android's. */
    private val system: List<X509Certificate> by lazy(::readSystem)

    /** All of them, by the name each is known by. */
    suspend fun all(): List<X509Certificate> = alone { files().mapNotNull(::read).sortedBy { it.subjectName.shown.lowercase() } }

    /** Trusts [certificate] from now on; false if it was trusted already. */
    suspend fun add(certificate: X509Certificate): Boolean = alone {
        val file = fileOf(certificate)
        if (file.exists()) return@alone false
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("There is no place for certificates")
        val partial = File(directory, file.name + ".partial")
        partial.outputStream().use {
            it.write(certificate.encoded)
            it.fd.sync()
        }
        if (!partial.renameTo(file)) throw IOException("The certificate could not be saved")
        true
    }

    /** Trusts [certificate] no longer. */
    suspend fun remove(certificate: X509Certificate) = alone { delete(fileOf(certificate)) }

    /** Trusts none any longer. */
    suspend fun clear() = alone { directory.listFiles().orEmpty().forEach(::delete) }

    /** Who to trust now, with the user's own certificates in [own]. */
    internal suspend fun anchors(own: CertificateStore): TrustAnchors {
        val mine = try {
            own.all().map { it.certificate }
        } catch (@Suppress("SwallowedException") expected: IOException) {
            // The keystore refuses: the others count all the same.
            emptyList()
        }
        val trusted = all()
        return withContext(io) { TrustAnchors(system, trusted, mine) }
    }

    private fun files(): List<File> = directory.listFiles { file -> file.name.endsWith(SUFFIX) }.orEmpty().toList()

    private fun fileOf(certificate: X509Certificate): File =
        File(directory, MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) } + SUFFIX)

    private fun read(file: File): X509Certificate? = readCertificate(file.readBytes())

    private fun delete(file: File) {
        if (file.exists() && !file.delete()) throw IOException("The certificate could not be removed")
    }

    private suspend fun <T> alone(block: () -> T): T = turns.withLock { withContext(io) { block() } }

    companion object {
        /** Their folder, in storage Android never backs up. */
        const val FOLDER: String = "trusted-certificates"

        /** Larger than any file with a certificate in it. */
        const val MAX_FILE_BYTES: Int = 256 * 1024
        private const val SUFFIX = ".cer"
        private const val SYSTEM = "system:"

        /** The first certificate in the file [bytes], in either of the usual formats; null if there is none. */
        fun readCertificate(bytes: ByteArray): X509Certificate? = try {
            CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(bytes)) as? X509Certificate
        } catch (@Suppress("SwallowedException") expected: CertificateException) {
            null
        }

        /** The authorities that come with Android, without those someone added to it, which vouch for websites alone. */
        private fun readSystem(): List<X509Certificate> = try {
            val store = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
            store.aliases().asSequence().filter {
                it.startsWith(
                    SYSTEM
                )
            }.mapNotNull { store.getCertificate(it) as? X509Certificate }.toList()
        } catch (@Suppress("SwallowedException") expected: GeneralSecurityException) {
            emptyList()
        } catch (@Suppress("SwallowedException") expected: IOException) {
            emptyList()
        }
    }
}
