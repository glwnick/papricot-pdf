// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.signing

import android.content.Context
import android.os.RemoteException
import android.security.KeyChain
import android.security.KeyChainException
import java.io.File
import java.io.IOException
import java.security.PrivateKey
import java.security.cert.X509Certificate

/**
 * Android's own certificates ([KeyChain]) that the user allowed this app to sign with. They and their keys stay in Android;
 * a file in [directory] keeps their names. Every call may wait for Android, so none is for the main thread.
 */
internal class AndroidCertificates(
    private val context: Context,
    private val directory: File,
    private val chainOf: (name: String) -> Array<X509Certificate>? = { KeyChain.getCertificateChain(context, it) },
) {
    private val file = File(directory, "android")

    val count: Int get() = names().size

    /** Those Android still has and gives this app; the others are forgotten, but for those it does not answer for just now. */
    fun all(): List<SavedCertificate> {
        val gone = mutableListOf<String>()
        val found = names().mapNotNull { name ->
            try {
                read(name).also { if (it == null) gone += name }
            } catch (@Suppress("SwallowedException") expected: IOException) {
                null
            }
        }
        if (gone.isNotEmpty()) write(names() - gone)
        return found
    }

    /** Null if Android does not give [name], or it cannot sign documents. */
    fun add(name: String): SavedCertificate? = read(name)?.takeIf { SigningIdentity.isSupported(it.certificate) }?.also {
        val names = names()
        if (name !in names) write(names + name)
    }

    fun keyOf(certificate: SavedCertificate): PrivateKey? = given { KeyChain.getPrivateKey(context, nameOf(certificate)) }

    fun forget(certificate: SavedCertificate) = write(names() - nameOf(certificate))

    fun clear() {
        if (file.exists() && !file.delete()) throw IOException("The certificates could not be forgotten")
    }

    private fun read(name: String): SavedCertificate? {
        val chain = given { chainOf(name) }.orEmpty().take(SigningIdentity.MAX_CHAIN)
        return if (chain.isEmpty()) null else SavedCertificate(CertificateSource.Android.prefix + name, CertificateSource.Android, chain)
    }

    /** What [ask] gets; null once the user removed the certificate in Android, or took it from this app. Throws if Android fails. */
    private fun <T> given(ask: () -> T?): T? = try {
        ask()
    } catch (e: KeyChainException) {
        if (e.cause is RemoteException) throw IOException("Android's certificates did not answer", e)
        null
    } catch (e: InterruptedException) {
        throw IOException("Android's certificates did not answer", e)
    }

    private fun names(): List<String> = if (file.exists()) file.readLines().filter { it.isNotEmpty() } else emptyList()

    private fun write(names: List<String>) {
        directory.mkdirs()
        val partial = File(directory, file.name + ".partial")
        partial.outputStream().use {
            it.write(names.joinToString("\n").encodeToByteArray())
            it.fd.sync()
        }
        if (!partial.renameTo(file)) throw IOException("The certificates could not be saved")
    }

    companion object {
        /** What Android calls [certificate]. */
        fun nameOf(certificate: SavedCertificate): String = certificate.id.removePrefix(CertificateSource.Android.prefix)
    }
}
