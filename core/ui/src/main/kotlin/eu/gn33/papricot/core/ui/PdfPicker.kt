// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable

/**
 * Returns what opens the system's file picker for a PDF. [onLaunching] runs just before, so the app can start the engine
 * while the user chooses; [onPicked] receives the file, if they chose one. [onMissing] runs instead on a device without
 * a picker (removed by its maker, or turned off by an administrator), for the screen to say so ([R.string.ui_no_picker]).
 */
@Composable
fun rememberPdfPicker(onLaunching: () -> Unit, onMissing: () -> Unit, onPicked: (Uri) -> Unit): () -> Unit {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) onPicked(uri)
    }
    return {
        onLaunching()
        try {
            picker.launch(arrayOf(PDF_MIME_TYPE))
        } catch (expected: ActivityNotFoundException) {
            onMissing()
        }
    }
}

/**
 * As [rememberPdfPicker], for any number of files of [types] (MIME types, which may have a wildcard); [onPicked] receives them,
 * if they chose any.
 */
@Composable
fun rememberFilesPicker(types: List<String>, onMissing: () -> Unit, onPicked: (List<Uri>) -> Unit): () -> Unit {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) onPicked(uris)
    }
    return {
        try {
            picker.launch(types.toTypedArray())
        } catch (expected: ActivityNotFoundException) {
            onMissing()
        }
    }
}

/** Returns what has the reader say where a new PDF goes, called as they are asked; [onMade] receives the file they made. */
@Composable
fun rememberNewPdfPicker(onMissing: () -> Unit, onMade: (Uri) -> Unit): (name: String) -> Unit {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PDF_MIME_TYPE)) { uri: Uri? ->
        if (uri != null) onMade(uri)
    }
    return { name ->
        try {
            picker.launch(name)
        } catch (expected: ActivityNotFoundException) {
            onMissing()
        }
    }
}

private const val PDF_MIME_TYPE = "application/pdf"
