// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.gn33.papricot.core.storage.SavedSignature
import eu.gn33.papricot.core.storage.SignatureKind
import eu.gn33.papricot.core.storage.StampPicture
import eu.gn33.papricot.core.ui.LinkRow
import eu.gn33.papricot.core.ui.LocalIncognito
import eu.gn33.papricot.core.ui.SwitchRow
import eu.gn33.papricot.core.ui.screenMargin

/** Test tag of the sheet a signature is chosen in. */
const val SIGNATURE_SHEET_TAG: String = "signature_sheet"

/** The sheet's switch: whether signatures are placed with the day's date ([on]), and what turning it does. */
class SignatureDate(val on: Boolean, val onChange: (Boolean) -> Unit)

/**
 * Choosing a signature to place in a document (docs/adr/0058-placing-signatures.md), given to [onChoose]: a saved one, or a
 * new one, which [onNew] shows the screen for and which is chosen as soon as it is made. [date] is the switch for the
 * day's date, and [onDigital] signs digitally instead (docs/adr/0061-signing-flow.md), each left out if null.
 */
@Composable
fun SignatureSheetRoute(
    viewModel: SignaturesViewModel,
    date: SignatureDate?,
    onChoose: (picture: StampPicture, kind: SignatureKind) -> Unit,
    onNew: () -> Unit,
    onDismiss: () -> Unit,
    onDigital: (() -> Unit)? = null,
) {
    val choose by rememberUpdatedState(onChoose)
    viewModel.made?.let { made ->
        LaunchedEffect(made) {
            viewModel.made = null
            choose(made.picture, made.kind)
        }
        return
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val identity = rememberIdentityCheck(viewModel::answered)
    LifecycleStartEffect(viewModel) {
        viewModel.load(identity.isPossible)
        onStopOrDispose { viewModel.leave() }
    }
    SignaturesEvents(viewModel, identity, remember { SnackbarHostState() })
    val incognito = LocalIncognito.current.on
    val onAdd = {
        // What is made while incognito is on leaves nothing behind, unless the user asks for it.
        viewModel.startDraft(forDocument = true, keep = !incognito)
        onNew()
    }
    SignatureSheet(state, date, { choose(it.picture, it.kind) }, onAdd, viewModel::unlock, onDismiss, onDigital)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SignatureSheet(
    state: SignaturesUiState,
    date: SignatureDate?,
    onChoose: (SavedSignature) -> Unit,
    onAdd: () -> Unit,
    onUnlock: () -> Unit,
    onDismiss: () -> Unit,
    onDigital: (() -> Unit)? = null,
) {
    // Nothing for the moment until it is known what is saved, so the sheet comes up at its height.
    if (state == SignaturesUiState.Loading) return
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(SIGNATURE_SHEET_TAG),
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        Column(Modifier.navigationBarsPadding()) {
            Text(
                stringResource(R.string.sign_choose_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .padding(horizontal = screenMargin())
                    .padding(bottom = 8.dp)
                    .semantics { heading() },
            )
            LazyColumn(Modifier.weight(1f, fill = false), contentPadding = PaddingValues(bottom = 16.dp)) {
                choices(state, onChoose, onAdd, onUnlock)
                if (date != null) item(key = "date") { SwitchRow(stringResource(R.string.sign_with_date), null, date.on, date.onChange) }
                if (onDigital != null) {
                    item(key = "digital") {
                        LinkRow(stringResource(R.string.sign_digitally), stringResource(R.string.sign_digitally_summary), onDigital)
                    }
                }
            }
        }
    }
}

private fun LazyListScope.choices(
    state: SignaturesUiState,
    onChoose: (SavedSignature) -> Unit,
    onAdd: () -> Unit,
    onUnlock: () -> Unit,
) {
    val signatures = (state as? SignaturesUiState.Open)?.signatures.orEmpty()
    when {
        state is SignaturesUiState.Locked ->
            message(R.string.sign_locked_title, R.string.sign_locked_message, R.string.sign_unlock, onUnlock, fills = false)
        signatures.isEmpty() ->
            message(R.string.sign_empty_title, R.string.sign_empty_message, R.string.sign_new_title, onAdd, fills = false)
        else -> items(signatures, key = { it.id }) { signature -> SignatureChoiceRow(signature) { onChoose(signature) } }
    }
    if (state is SignaturesUiState.Locked || signatures.isNotEmpty()) {
        item(key = "new") { LinkRow(stringResource(R.string.sign_new_title), null, onAdd) }
    }
}

@Composable
private fun SignatureChoiceRow(signature: SavedSignature, onChoose: () -> Unit) {
    SignatureOnPaper(
        signature.picture,
        stringResource(signature.kind.title),
        Modifier
            .padding(horizontal = screenMargin(), vertical = 4.dp)
            .fillMaxWidth()
            .height(CHOICE_HEIGHT),
        Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.sign_place), onClick = onChoose),
    )
}

private val CHOICE_HEIGHT = 80.dp
