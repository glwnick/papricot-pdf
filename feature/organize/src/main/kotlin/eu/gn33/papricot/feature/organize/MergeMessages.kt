// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.organize

import android.content.res.Resources
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalResources
import eu.gn33.papricot.core.ui.R as UiR

/** Says in [messages] what became of [files]: those left out, one taken off, which can come back, and a merge that failed. */
@Composable
internal fun MergeMessages(files: FilesToMerge, messages: SnackbarHostState) {
    val resources = LocalResources.current
    val problem = files.problem
    val leftOut = files.leftOut
    // Those of several files come as one, once all were looked at.
    val isLooking = files.files.any { it.content == null }
    LaunchedEffect(problem, leftOut, isLooking) {
        if (problem == null && (leftOut.isEmpty() || isLooking)) return@LaunchedEffect
        val text = listOfNotNull(leftOutText(leftOut, resources), problem?.let { textOf(it, resources) }).joinToString(" ")
        val _ = messages.showSnackbar(text, withDismissAction = true, duration = SnackbarDuration.Long)
        files.told()
    }
    val removed = files.removed
    LaunchedEffect(removed?.value?.id) {
        val file = removed?.value ?: return@LaunchedEffect
        val text = resources.getString(R.string.merge_removed, file.name.orEmpty())
        val result = messages.showSnackbar(text, resources.getString(UiR.string.ui_undo), duration = SnackbarDuration.Long)
        files.toldRemoved(undo = result == SnackbarResult.ActionPerformed)
    }
}

private fun leftOutText(files: List<LeftOut>, resources: Resources): String? {
    val file = files.singleOrNull()
    return when {
        files.isEmpty() -> null
        file == null -> resources.getQuantityString(R.plurals.merge_left_out, files.size, files.size)
        file.isLocked -> resources.getString(R.string.merge_left_out_locked, file.name)
        else -> resources.getString(R.string.merge_left_out_unreadable, file.name)
    }
}

private fun textOf(problem: MergeProblem, resources: Resources): String = when (problem) {
    is MergeProblem.Unreadable -> resources.getString(R.string.merge_unreadable, problem.name)
    MergeProblem.NotWritten -> resources.getString(R.string.merge_not_written)
    MergeProblem.FilesLost -> resources.getString(R.string.merge_files_lost)
    MergeProblem.Failed -> resources.getString(R.string.merge_failed)
    MergeProblem.NoPicker -> resources.getString(UiR.string.ui_no_picker)
}
