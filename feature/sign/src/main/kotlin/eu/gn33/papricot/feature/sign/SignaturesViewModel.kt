// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.gn33.papricot.core.storage.RemovedSignature
import eu.gn33.papricot.core.storage.SavedSignature
import eu.gn33.papricot.core.storage.SignatureKind
import eu.gn33.papricot.core.storage.SignatureVault
import eu.gn33.papricot.core.storage.StampPicture
import eu.gn33.papricot.core.storage.VaultLockedException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject

/** What the signatures screen shows. */
internal sealed interface SignaturesUiState {
    data object Loading : SignaturesUiState

    /** The lock is on, and the user has not confirmed it is them. */
    data object Locked : SignaturesUiState

    /** The saved [signatures], newest first, how many can no longer be read, and whether the lock is on. */
    data class Open(val signatures: List<SavedSignature>, val unreadable: Int, val locked: Boolean) : SignaturesUiState
}

/** Something the signatures screens must act on once. */
internal sealed interface SignaturesEvent {
    /** Ask the user to confirm it is them, then call [SignaturesViewModel.answered]. */
    data object Confirm : SignaturesEvent

    /** The signature being made is ready: saved, or for a document [SignaturesViewModel.made]. */
    data object Made : SignaturesEvent

    /** A change could not be stored. */
    data object NotSaved : SignaturesEvent
}

/** A signature made for a document: its [picture], and what it signs as. */
internal class MadeSignature(val picture: StampPicture, val kind: SignatureKind)

/**
 * The saved signatures and the one being made (docs/adr/0057-signature-vault.md). What the vault refuses until the user
 * confirms it is them waits in [waiting] and runs once they have. Pictures of a locked vault are let go when the screens
 * are left ([leave]).
 */
@HiltViewModel
class SignaturesViewModel @Inject constructor(private val vault: SignatureVault) : ViewModel() {
    private val shown = MutableStateFlow<SignaturesUiState>(SignaturesUiState.Loading)
    internal val state: StateFlow<SignaturesUiState> = shown.asStateFlow()

    private val sent = Channel<SignaturesEvent>(Channel.BUFFERED)
    internal val events: Flow<SignaturesEvent> = sent.receiveAsFlow()

    internal var draft = SignatureDraft(viewModelScope)
        private set

    /** The signature just made for a document, until it is placed there. */
    internal var made: MadeSignature? by mutableStateOf(null)

    private var waiting: (suspend () -> Unit)? = null

    /** Shows what is saved, or that it is locked. With [canConfirm] false, the device's screen lock is gone, and so is the vault's. */
    internal fun load(canConfirm: Boolean) = attempt {
        when {
            !vault.isLocked() -> show()
            canConfirm -> if (shown.value !is SignaturesUiState.Open) shown.value = SignaturesUiState.Locked
            else -> {
                vault.setLocked(false)
                show()
            }
        }
    }

    internal fun unlock() = confirmed { show() }

    /** The user confirmed it is them, or did not. */
    internal fun answered(confirmed: Boolean) {
        val action = waiting ?: return
        waiting = null
        if (confirmed) attempt(action)
    }

    internal fun setLocked(locked: Boolean) = confirmed {
        vault.setLocked(locked)
        show()
    }

    /** Lets the pictures go once no signature screen shows them, if the vault is locked. */
    internal fun leave() {
        val current = shown.value
        if (current is SignaturesUiState.Open && current.locked) shown.value = SignaturesUiState.Locked
    }

    /**
     * Starts making a signature: to be saved, or [forDocument], to be placed there and saved too if [keep], which the user
     * may change.
     */
    internal fun startDraft(forDocument: Boolean = false, keep: Boolean = true) {
        made = null
        draft = SignatureDraft(viewModelScope, forDocument = forDocument, keep = keep)
    }

    /** Finishes the signature being made: saves it, unless it is only for a document; [SignaturesEvent.Made] says when. */
    internal fun save(context: Context) {
        val saved = draft
        if (saved.isSaved) return
        saved.isSaved = true
        val kind = saved.kind
        val keep = saved.keep || !saved.forDocument
        val _ = viewModelScope.launch {
            val picture = try {
                saved.picture(context)
            } catch (expected: IOException) {
                null
            }
            if (picture == null) {
                saved.isSaved = false
                sent.send(SignaturesEvent.NotSaved)
            } else {
                attempt { finish(saved, picture, kind, keep) }
            }
        }
    }

    /** Keeps the [picture] of [draft], if it is to be; one the vault does not take can be saved again. */
    private suspend fun finish(draft: SignatureDraft, picture: StampPicture, kind: SignatureKind, keep: Boolean) {
        draft.isSaved = true
        var isDone = false
        try {
            if (keep) {
                val saved = vault.add(kind, picture)
                val current = shown.value
                if (current is SignaturesUiState.Open) shown.value = current.copy(signatures = listOf(saved) + current.signatures)
            }
            isDone = true
        } finally {
            draft.isSaved = isDone
        }
        if (draft.forDocument) made = MadeSignature(picture, kind)
        sent.send(SignaturesEvent.Made)
    }

    /** Takes a signature off the list; [restore] puts what comes back in again. */
    internal suspend fun remove(signature: SavedSignature): RemovedSignature? = try {
        val removed = vault.remove(signature.id)
        val current = shown.value
        if (current is SignaturesUiState.Open) shown.value = current.copy(signatures = current.signatures - signature)
        removed
    } catch (expected: IOException) {
        sent.send(SignaturesEvent.NotSaved)
        null
    }

    internal fun restore(signature: SavedSignature, removed: RemovedSignature) = attempt {
        vault.restore(removed)
        val current = shown.value
        if (current is SignaturesUiState.Open) {
            shown.value = current.copy(signatures = (current.signatures + signature).sortedByDescending { it.createdAt })
        }
    }

    internal fun deleteAll() = attempt {
        vault.clear()
        val current = shown.value
        if (current is SignaturesUiState.Open) shown.value = current.copy(signatures = emptyList(), unreadable = 0)
    }

    private suspend fun show() {
        val contents = vault.contents()
        shown.value = SignaturesUiState.Open(contents.signatures, contents.unreadable, vault.isLocked())
    }

    private fun confirmed(action: suspend () -> Unit) {
        waiting = action
        val _ = sent.trySend(SignaturesEvent.Confirm)
    }

    /** Runs [action]; if the vault turns out locked, once the user has confirmed it is them. */
    private fun attempt(action: suspend () -> Unit) {
        val _ = viewModelScope.launch {
            try {
                action()
            } catch (expected: VaultLockedException) {
                confirmed(action)
            } catch (expected: IOException) {
                sent.send(SignaturesEvent.NotSaved)
            }
        }
    }
}
