// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.gn33.papricot.core.signing.CertificateOwner
import eu.gn33.papricot.core.signing.CertificateSource
import eu.gn33.papricot.core.signing.CertificateStore
import eu.gn33.papricot.core.signing.ImportResult
import eu.gn33.papricot.core.signing.Pkcs12File
import eu.gn33.papricot.core.signing.SavedCertificate
import eu.gn33.papricot.core.signing.TrustedCertificates
import eu.gn33.papricot.core.storage.PickedFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.cert.X509Certificate
import javax.inject.Inject

/** What the certificates screens show: the saved [certificates], null while they are read, and what is under way. */
internal data class CertificatesUiState(
    val certificates: List<SavedCertificate>? = null,
    /** Other people's, which the user trusts (docs/adr/0062-signature-validation.md). */
    val trusted: List<X509Certificate> = emptyList(),
    /** The file picked needs its password. */
    val password: PasswordQuestion? = null,
    /** A certificate is being made or a file read. */
    val busy: Boolean = false,
)

/** Asks for the password of a certificate's file; [attempt] counts the times, from 0. */
internal data class PasswordQuestion(val attempt: Int, val checking: Boolean = false)

/** Something the certificates screens say or do once. */
internal sealed interface CertificatesEvent {
    data class Say(val message: Int) : CertificatesEvent

    /** A certificate was made: its screen is done. */
    data object Made : CertificatesEvent

    /** One of Android's own is off the list, and can be put back. */
    data class Removed(val certificate: SavedCertificate) : CertificatesEvent

    /** A certificate is trusted no longer, and can be again. */
    data class Distrusted(val certificate: X509Certificate) : CertificatesEvent
}

/**
 * The certificates documents are signed with (docs/adr/0060-certificates.md). A picked file's bytes are here, in memory
 * alone, only until its password was right or the question dismissed; the password goes to the store and nowhere else.
 */
@HiltViewModel
class CertificatesViewModel @Inject constructor(
    private val store: CertificateStore,
    private val trusted: TrustedCertificates,
) : ViewModel() {
    private val shown = MutableStateFlow(CertificatesUiState())
    internal val state: StateFlow<CertificatesUiState> = shown.asStateFlow()

    private val sent = Channel<CertificatesEvent>(Channel.BUFFERED)
    internal val events: Flow<CertificatesEvent> = sent.receiveAsFlow()

    private var file: ByteArray? = null

    /** Reads the certificates again, as Android's own may have changed while the app was away. */
    internal fun load() = attempt(R.string.sign_certificates_unreadable) { show() }

    /** Imports the certificate in the file at [uri], asking for its password unless it has none. */
    internal fun import(resolver: ContentResolver, uri: Uri) = working(R.string.sign_certificate_unreadable) {
        val bytes = withContext(Dispatchers.IO) { PickedFiles.read(resolver, uri, Pkcs12File.MAX_BYTES) }
        val result = store.import(bytes, CharArray(0))
        if (result is ImportResult.WrongPassword) {
            file = bytes
            shown.value = shown.value.copy(password = PasswordQuestion(attempt = 0))
        } else {
            show(CertificatesEvent.Say(result.message))
        }
    }

    /** Trusts the certificate in the file at [uri], which has no key and so no password. */
    internal fun trust(resolver: ContentResolver, uri: Uri) = working(R.string.sign_certificate_unreadable) {
        val bytes = withContext(Dispatchers.IO) { PickedFiles.read(resolver, uri, TrustedCertificates.MAX_FILE_BYTES) }
        val certificate = withContext(Dispatchers.Default) { TrustedCertificates.readCertificate(bytes) }
        val message = when {
            certificate == null -> R.string.sign_trusted_not_one
            trusted.add(certificate) -> R.string.sign_trusted_added
            else -> R.string.sign_trusted_known
        }
        show(CertificatesEvent.Say(message))
    }

    /** Trusts [certificate] no longer, which can be taken back, or [again]. */
    internal fun distrust(certificate: X509Certificate, again: Boolean = false) = attempt(R.string.sign_not_saved) {
        if (again) {
            val _ = trusted.add(certificate)
        } else {
            trusted.remove(certificate)
        }
        show(if (again) null else CertificatesEvent.Distrusted(certificate))
    }

    /** The user typed [password] for the file; it is wiped once used. */
    internal fun answer(password: CharArray) {
        val bytes = file
        val question = shown.value.password
        if (bytes == null || question == null || question.checking) return
        shown.value = shown.value.copy(password = question.copy(checking = true))
        attempt(R.string.sign_not_saved) {
            val result = try {
                store.import(bytes, password)
            } finally {
                password.fill('\u0000')
            }
            if (result is ImportResult.WrongPassword) {
                shown.value = shown.value.copy(password = PasswordQuestion(question.attempt + 1))
            } else {
                forgetFile()
                show(CertificatesEvent.Say(result.message))
            }
        }
    }

    /** The user does not want to give the password; one being checked is waited for. */
    internal fun dismissPassword() {
        if (shown.value.password?.checking == false) forgetFile()
    }

    private fun forgetFile() {
        file?.fill(0)
        file = null
        shown.value = shown.value.copy(password = null)
    }

    /** Adds the certificate Android calls [name], which the user chose there; null if they chose none. */
    internal fun addFromAndroid(name: String?) = working(R.string.sign_not_saved) {
        val added = name?.let { store.addFromAndroid(it) }
        val message = when {
            name == null -> R.string.sign_certificate_android_none
            added == null -> R.string.sign_certificate_unsupported
            else -> R.string.sign_certificate_added
        }
        show(CertificatesEvent.Say(message))
    }

    internal fun make(owner: CertificateOwner) = working(R.string.sign_not_saved) {
        val _ = store.make(owner)
        show()
        sent.send(CertificatesEvent.Made)
        sent.send(CertificatesEvent.Say(R.string.sign_certificate_made))
    }

    /** Deletes [certificate] with its key; one of Android's own is only taken off the list. */
    internal fun delete(certificate: SavedCertificate) = attempt(R.string.sign_not_saved) {
        store.delete(certificate)
        show()
        if (certificate.source == CertificateSource.Android) {
            sent.send(CertificatesEvent.Removed(certificate))
        } else {
            sent.send(CertificatesEvent.Say(R.string.sign_certificate_deleted))
        }
    }

    internal fun putBack(certificate: SavedCertificate) = attempt(R.string.sign_not_saved) {
        val _ = store.restore(certificate)
        show()
    }

    /** Shows the certificates as they are now, and sends the screen [event]. */
    private suspend fun show(event: CertificatesEvent? = null) {
        shown.value = shown.value.copy(certificates = store.all(), trusted = trusted.all())
        event?.let { sent.send(it) }
    }

    /** One at a time, so a second tap makes no second certificate. */
    private fun working(problem: Int, action: suspend () -> Unit) {
        if (shown.value.busy) return
        shown.value = shown.value.copy(busy = true)
        attempt(problem) {
            try {
                action()
            } finally {
                shown.value = shown.value.copy(busy = false)
            }
        }
    }

    private fun attempt(problem: Int, action: suspend () -> Unit) {
        val _ = viewModelScope.launch {
            val isDone = try {
                action()
                true
            } catch (expected: SecurityException) {
                // The app that has the file does not let it be read any more.
                false
            } catch (expected: IOException) {
                false
            }
            if (!isDone) {
                // Nothing on screen waits for what failed.
                shown.value = shown.value.copy(certificates = shown.value.certificates.orEmpty())
                forgetFile()
                sent.send(CertificatesEvent.Say(problem))
            }
        }
    }

    override fun onCleared() = forgetFile()
}

private val ImportResult.message: Int
    get() = when (this) {
        is ImportResult.Imported -> R.string.sign_certificate_added
        is ImportResult.Known -> R.string.sign_certificate_known
        ImportResult.WrongPassword -> R.string.sign_certificate_password_wrong
        ImportResult.NotPkcs12 -> R.string.sign_certificate_not_one
        ImportResult.NoKey -> R.string.sign_certificate_no_key
        ImportResult.Unsupported -> R.string.sign_certificate_unsupported
    }
