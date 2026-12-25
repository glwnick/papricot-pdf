// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.content.res.Resources
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.gn33.papricot.core.engine.api.NewSignature
import eu.gn33.papricot.core.signing.CertificateStore
import eu.gn33.papricot.core.signing.DocumentToSign
import eu.gn33.papricot.core.signing.PadesSigner
import eu.gn33.papricot.core.signing.SavedCertificate
import eu.gn33.papricot.core.signing.SignatureDetails
import eu.gn33.papricot.core.signing.SigningProblem
import eu.gn33.papricot.core.signing.subjectName
import eu.gn33.papricot.core.storage.StampPicture
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.Instant
import java.util.Date
import javax.inject.Inject

/** What is being chosen in a sheet over the signing screen. */
internal enum class SigningSheet { Certificate, Picture }

/** What the signing screen shows: the [certificates] there are, null while they are read, and what the user chose. */
internal data class SignDocumentUiState(
    val certificates: List<SavedCertificate>? = null,
    val chosen: SavedCertificate? = null,
    val picture: StampPicture? = null,
    val sheet: SigningSheet? = null,
    /** The document is being signed or written. */
    val busy: Boolean = false,
)

/** Something the signing screen does once. */
internal sealed interface SignDocumentEvent {
    data class Say(val message: Int) : SignDocumentEvent

    /** The document is signed: the user says where the copy goes, then [SignDocumentViewModel.copyInto] is called. */
    data object ChooseCopy : SignDocumentEvent

    /** The signed document is in [copy], or in the document's own file if null. */
    data class Done(val copy: String?) : SignDocumentEvent
}

/**
 * Signing a document digitally (docs/adr/0061-signing-flow.md): what the user chose for the signature, and signing with it.
 * Only what they chose for the document at hand is here: the next one starts empty.
 */
@HiltViewModel
class SignDocumentViewModel @Inject constructor(private val store: CertificateStore) : ViewModel() {
    private val shown = MutableStateFlow(SignDocumentUiState())
    internal val state: StateFlow<SignDocumentUiState> = shown.asStateFlow()

    private val sent = Channel<SignDocumentEvent>(Channel.BUFFERED)
    internal val events: Flow<SignDocumentEvent> = sent.receiveAsFlow()

    internal val reason = TextFieldState()
    internal val location = TextFieldState()

    private var document: DocumentToSign? = null

    /** Starts with [document], unless it is the one being signed already. */
    internal fun start(document: DocumentToSign) {
        if (this.document === document) return
        this.document = document
        reason.clearText()
        location.clearText()
        shown.value = SignDocumentUiState(certificates = shown.value.certificates, chosen = shown.value.chosen)
    }

    /** Reads the certificates again, as the user may have added one: it is the one chosen then. */
    internal fun load() {
        val _ = viewModelScope.launch {
            val before = shown.value.certificates
            val now = try {
                store.all()
            } catch (expected: IOException) {
                sent.send(SignDocumentEvent.Say(R.string.sign_certificates_unreadable))
                before.orEmpty()
            }
            val added = if (before == null) null else now.firstOrNull { new -> before.none { it.id == new.id } }
            val kept = now.firstOrNull { it.id == shown.value.chosen?.id }
            val chosen = added ?: kept ?: now.firstOrNull { it.isValidAt(Instant.now()) } ?: now.firstOrNull()
            shown.value = shown.value.copy(certificates = now, chosen = chosen)
        }
    }

    internal fun open(sheet: SigningSheet?) {
        shown.value = shown.value.copy(sheet = sheet)
    }

    internal fun choose(certificate: SavedCertificate) {
        shown.value = shown.value.copy(chosen = certificate, sheet = null)
    }

    /** Shows [picture], a handwritten signature, beside the name; none if null. */
    internal fun show(picture: StampPicture?) {
        shown.value = shown.value.copy(picture = picture, sheet = null)
    }

    /** Signs the document, into its own file or, with [asCopy], one the user chooses next; [resources] have the words it shows. */
    internal fun sign(asCopy: Boolean, resources: Resources) = working { document ->
        val certificate = shown.value.chosen ?: return@working
        val identity = try {
            store.identity(certificate)
        } catch (expected: IOException) {
            null
        }
        if (identity == null) {
            sent.send(SignDocumentEvent.Say(R.string.sign_problem_key_gone))
            load()
            return@working
        }
        val look = SignatureWords(certificate, reason.text.trim().toString(), location.text.trim().toString(), Date())
        val details = SignatureDetails(
            signerName = certificate.certificate.subjectName.shown.trim().take(NewSignature.MAX_TEXT),
            reason = look.reason,
            location = look.location,
            look = look.appearance(shown.value.picture, resources),
        )
        when {
            told(document.sign(details, PadesSigner(identity))) -> Unit
            asCopy -> sent.send(SignDocumentEvent.ChooseCopy)
            !told(document.saveAsFile()) -> sent.send(SignDocumentEvent.Done(null))
        }
    }

    /** The user created [uri] for the signed copy, or did not (null): then the document is as it was. */
    internal fun copyInto(uri: String?) = working { document ->
        if (uri == null) document.forget() else if (!told(document.saveCopy(uri))) sent.send(SignDocumentEvent.Done(uri))
    }

    /** There is no app to choose where the copy goes with. */
    internal fun noPicker(message: Int) = working { document ->
        document.forget()
        sent.send(SignDocumentEvent.Say(message))
    }

    /** Tells the user of [problem], if there is one; returns whether there is. */
    private suspend fun told(problem: SigningProblem?): Boolean {
        val message = when (problem) {
            null -> return false
            SigningProblem.KeyRefused -> R.string.sign_problem_key
            SigningProblem.NotSigned -> R.string.sign_problem_not_signed
            SigningProblem.FileChanged -> R.string.sign_problem_file_changed
            SigningProblem.NotWritten -> R.string.sign_problem_not_written
        }
        document?.forget()
        sent.send(SignDocumentEvent.Say(message))
        return true
    }

    /** One thing at a time, so a second tap signs nothing twice. */
    private fun working(action: suspend (DocumentToSign) -> Unit) {
        val current = document
        if (current == null || shown.value.busy) return
        shown.value = shown.value.copy(busy = true)
        val _ = viewModelScope.launch {
            try {
                action(current)
            } finally {
                shown.value = shown.value.copy(busy = false)
            }
        }
    }
}

/** Whether the certificate counts at [time]: other apps call a signature made outside its dates invalid. */
internal fun SavedCertificate.isValidAt(time: Instant): Boolean =
    time >= certificate.notBefore.toInstant() && time <= certificate.notAfter.toInstant()
