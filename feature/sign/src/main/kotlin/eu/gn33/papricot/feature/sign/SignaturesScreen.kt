// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.gn33.papricot.core.storage.SavedSignature
import eu.gn33.papricot.core.storage.SignatureKind
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.FilledButton
import eu.gn33.papricot.core.ui.IconButtonWithTooltip
import eu.gn33.papricot.core.ui.LinkRow
import eu.gn33.papricot.core.ui.ListScreen
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.SwitchRow
import eu.gn33.papricot.core.ui.screenMargin
import eu.gn33.papricot.core.ui.sectionHeading
import kotlinx.coroutines.launch
import eu.gn33.papricot.core.ui.R as UiR

/** The saved signatures (docs/adr/0057-signature-vault.md): seeing, adding and deleting them, and their lock. */
@Composable
fun SignaturesRoute(viewModel: SignaturesViewModel, onBack: () -> Unit, onAdd: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val identity = rememberIdentityCheck()
    LifecycleStartEffect(viewModel) {
        viewModel.load(identity.isPossible)
        onStopOrDispose { viewModel.leave() }
    }
    SignaturesEvents(viewModel, identity, snackbars)
    val actions = SignaturesActions(
        unlock = viewModel::unlock,
        add = {
            viewModel.startDraft()
            onAdd()
        },
        remove = { signature ->
            scope.launch {
                val removed = viewModel.remove(signature) ?: return@launch
                snackbars.currentSnackbarData?.dismiss()
                val answer = snackbars.showSnackbar(
                    resources.getString(R.string.sign_deleted),
                    resources.getString(UiR.string.ui_undo),
                    duration = SnackbarDuration.Long,
                )
                if (answer == SnackbarResult.ActionPerformed) viewModel.restore(signature, removed)
            }
        },
        deleteAll = viewModel::deleteAll,
        setLocked = viewModel::setLocked,
    )
    SignaturesScreen(state, actions, lockPossible = identity.isPossible, onBack = onBack, modifier = modifier, snackbars = snackbars)
}

/** Does what [viewModel] asks of a signatures screen; [onMade] runs once the signature being made is ready. */
@Composable
internal fun SignaturesEvents(
    viewModel: SignaturesViewModel,
    identity: IdentityCheck,
    snackbars: SnackbarHostState,
    onMade: () -> Unit = {},
) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(viewModel, identity) {
        viewModel.events.collect { event ->
            when (event) {
                SignaturesEvent.Confirm -> identity.ask(resources.getString(R.string.sign_unlock_title), viewModel::answered)
                SignaturesEvent.Made -> onMade()
                SignaturesEvent.NotSaved -> scope.launch { snackbars.showSnackbar(resources.getString(R.string.sign_not_saved)) }
            }
        }
    }
}

/** What the user can do on the signatures screen. */
internal class SignaturesActions(
    val unlock: () -> Unit = {},
    val add: () -> Unit = {},
    val remove: (SavedSignature) -> Unit = {},
    val deleteAll: () -> Unit = {},
    val setLocked: (Boolean) -> Unit = {},
)

@Composable
internal fun SignaturesScreen(
    state: SignaturesUiState,
    actions: SignaturesActions,
    lockPossible: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    snackbars: SnackbarHostState = remember { SnackbarHostState() },
) {
    var deletingAll by rememberSaveable { mutableStateOf(false) }
    ListScreen(stringResource(R.string.sign_title), onBack, modifier, snackbars) {
        when (state) {
            SignaturesUiState.Loading -> Unit
            SignaturesUiState.Locked -> message(
                R.string.sign_locked_title,
                R.string.sign_locked_message,
                R.string.sign_unlock,
                actions.unlock
            )
            is SignaturesUiState.Open -> {
                if (state.signatures.isEmpty() && state.unreadable == 0) {
                    message(R.string.sign_empty_title, R.string.sign_empty_message, R.string.sign_add, actions.add, fills = !lockPossible)
                } else {
                    saved(state, actions)
                }
                if (lockPossible || state.locked) lock(state, actions)
                if (state.signatures.isNotEmpty() || state.unreadable > 0) {
                    item(key = "delete-all") { LinkRow(stringResource(R.string.sign_delete_all), null, { deletingAll = true }) }
                }
            }
        }
    }
    if (deletingAll) {
        DeleteAllDialog(
            onDelete = {
                deletingAll = false
                actions.deleteAll()
            },
            onDismiss = { deletingAll = false },
        )
    }
}

/** A short text in the middle with one thing to do: nothing saved yet, or locked (docs/design.md section 7). */
internal fun LazyListScope.message(title: Int, message: Int, button: Int, onClick: () -> Unit, fills: Boolean = true) {
    item(key = "message") {
        Column(
            modifier = (if (fills) Modifier.fillParentMaxHeight() else Modifier)
                .fillMaxWidth()
                .padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                stringResource(title),
                style = MaterialTheme.typography.headlineSmall.copy(lineBreak = LineBreak.Heading),
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = MESSAGE_WIDTH),
            )
            Text(
                stringResource(message),
                style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Paragraph),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .widthIn(max = MESSAGE_WIDTH)
                    .padding(top = 8.dp, bottom = 24.dp),
            )
            FilledButton(onClick = onClick) { Text(stringResource(button)) }
        }
    }
}

private fun LazyListScope.saved(state: SignaturesUiState.Open, actions: SignaturesActions) {
    if (state.unreadable > 0) {
        item(key = "unreadable") {
            Text(
                pluralStringResource(R.plurals.sign_unreadable, state.unreadable, state.unreadable),
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = screenMargin(), vertical = 8.dp),
            )
        }
    }
    for (kind in SignatureKind.entries) {
        val ofKind = state.signatures.filter { it.kind == kind }
        if (ofKind.isEmpty()) continue
        sectionHeading(kind.sectionTitle)
        items(ofKind, key = { it.id }) { signature -> SignatureRow(signature, onDelete = { actions.remove(signature) }) }
    }
    item(key = "add") { LinkRow(stringResource(R.string.sign_add), null, actions.add, Modifier.padding(top = 8.dp)) }
}

@Composable
private fun SignatureRow(signature: SavedSignature, onDelete: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = screenMargin(), end = screenMargin() - 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SignatureOnPaper(
            signature.picture,
            stringResource(signature.kind.title),
            Modifier
                .weight(1f)
                .widthIn(max = MESSAGE_WIDTH)
                .height(ROW_HEIGHT),
        )
        IconButtonWithTooltip(UiR.drawable.ic_delete_24, stringResource(R.string.sign_delete), onDelete)
    }
}

private fun LazyListScope.lock(state: SignaturesUiState.Open, actions: SignaturesActions) {
    sectionHeading(R.string.sign_protection)
    item(key = "lock") {
        SwitchRow(stringResource(R.string.sign_lock), stringResource(R.string.sign_lock_summary), state.locked, actions.setLocked)
    }
}

@Composable
private fun DeleteAllDialog(onDelete: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sign_delete_all_title)) },
        text = {
            Text(
                stringResource(R.string.sign_delete_all_message),
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
            )
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(UiR.string.ui_cancel)) }
                PlainButton(onClick = onDelete) { Text(stringResource(R.string.sign_delete)) }
            }
        },
    )
}

internal val SignatureKind.title: Int
    get() = if (this == SignatureKind.Initials) R.string.sign_kind_initials else R.string.sign_kind_signature

private val SignatureKind.sectionTitle: Int
    get() = if (this == SignatureKind.Initials) R.string.sign_kind_initials else R.string.sign_section_signatures

private val MESSAGE_WIDTH = 400.dp
private val ROW_HEIGHT = 88.dp
