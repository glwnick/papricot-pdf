// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics

/** Asks for the file of a copy of [document] once [rewrite] has it ready. */
@Composable
internal fun AskForCopy(document: ShownDocument, rewrite: DocumentRewrite) {
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PDF_TYPE)) { copy: Uri? ->
        rewrite.chose(copy?.toString())
    }
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(rewrite.readyForCopy) {
        if (!rewrite.readyForCopy) asked = false
        // Not again when the screen turns behind the picker.
        if (!rewrite.readyForCopy || asked) return@LaunchedEffect
        asked = true
        try {
            create.launch(document.name)
        } catch (expected: ActivityNotFoundException) {
            rewrite.noPicker()
        }
    }
}

/** That the document is being written, or why it was not: [notMade] says it could not be. */
@Composable
internal fun RewriteOutcome(rewrite: DocumentRewrite, @StringRes notMade: Int) {
    if (rewrite.isWorking) LinearProgressIndicator(Modifier.fillMaxWidth())
    val text = when (rewrite.problem) {
        RewriteProblem.FileChanged -> R.string.viewer_protect_file_changed
        RewriteProblem.NotWritten -> R.string.viewer_protect_not_written
        RewriteProblem.NotMade -> notMade
        RewriteProblem.NotSmaller -> R.string.viewer_compress_not_smaller
        // Said at the field.
        RewriteProblem.WrongOwner, null -> return
    }
    Text(stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}
