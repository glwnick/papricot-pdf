// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.storage.SignatureKind
import eu.gn33.papricot.core.ui.ListScreen
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.SwitchRow
import eu.gn33.papricot.core.ui.screenMargin
import kotlinx.coroutines.launch

/** Making a signature (docs/adr/0057-signature-vault.md); [onMade] runs once it is saved, or ready for a document. */
@Composable
fun NewSignatureRoute(
    viewModel: SignaturesViewModel,
    onBack: () -> Unit,
    onMade: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snackbars = remember { SnackbarHostState() }
    val context = LocalContext.current
    SignaturesEvents(viewModel, rememberIdentityCheck(viewModel::answered), snackbars, onMade)
    NewSignatureScreen(viewModel.draft, onSave = { viewModel.save(context) }, onBack = onBack, modifier = modifier, snackbars = snackbars)
}

@Composable
internal fun NewSignatureScreen(
    draft: SignatureDraft,
    onSave: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    snackbars: SnackbarHostState = remember { SnackbarHostState() },
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val noPicker = stringResource(R.string.sign_picture_no_app)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) draft.usePicture(context.contentResolver, uri)
    }
    ListScreen(
        stringResource(R.string.sign_new_title),
        onBack,
        modifier,
        snackbars,
        actions = {
            PlainButton(
                onClick = onSave,
                enabled = draft.isReady
            ) { Text(stringResource(if (draft.forDocument) R.string.sign_use else R.string.sign_save)) }
        },
    ) {
        item(key = "choices") { Choices(draft) }
        item(key = "way") {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = screenMargin(), vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when (draft.way) {
                    SignatureWay.Draw -> Drawing(draft)
                    SignatureWay.Type -> Typing(draft)
                    SignatureWay.Picture -> Importing(
                        draft,
                        onPick = {
                            try {
                                pick.launch(arrayOf("image/*"))
                            } catch (expected: ActivityNotFoundException) {
                                val _ = scope.launch { snackbars.showSnackbar(noPicker) }
                            }
                        },
                    )
                }
            }
        }
        if (draft.forDocument) {
            item(key = "keep") {
                SwitchRow(stringResource(R.string.sign_keep), stringResource(R.string.sign_keep_summary), draft.keep, { draft.keep = it })
            }
        }
    }
}

/** What it signs as, and how it is made. */
@Composable
private fun Choices(draft: SignatureDraft) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = screenMargin(), vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Segments(SignatureKind.entries, draft.kind, { stringResource(it.title) }) { draft.kind = it }
        Segments(SignatureWay.entries, draft.way, { stringResource(it.title) }) { draft.way = it }
    }
}

@Composable
private fun <T> Segments(options: List<T>, chosen: T, label: @Composable (T) -> String, onChoose: (T) -> Unit) {
    SingleChoiceSegmentedButtonRow(
        Modifier
            .widthIn(max = CONTROLS_WIDTH)
            .fillMaxWidth()
    ) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == chosen,
                onClick = { onChoose(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                modifier = Modifier.height(SEGMENT_HEIGHT),
            ) { Text(label(option), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

private val CONTROLS_WIDTH = 400.dp
private val SEGMENT_HEIGHT = 48.dp
