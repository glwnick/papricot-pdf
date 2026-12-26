// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.model.DocumentPermission
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.PrivateKeyboard
import eu.gn33.papricot.core.ui.RadioChoice
import eu.gn33.papricot.core.ui.R as UiR

/** Test tags of the dialog's fields. */
internal const val PROTECT_CURRENT_OWNER_TAG: String = "protect_current_owner"
internal const val PROTECT_PASSWORD_TAG: String = "protect_password"
internal const val PROTECT_REPEAT_TAG: String = "protect_repeat"
internal const val PROTECT_OWNER_TAG: String = "protect_owner"

/** What a reader may be allowed without the owner's password, each a group of what the file can say by itself. */
internal enum class Allowed(val label: Int, val permissions: Set<DocumentPermission>) {
    Print(R.string.viewer_protect_print, setOf(DocumentPermission.Print, DocumentPermission.PrintHighQuality)),
    Copy(R.string.viewer_protect_copy, setOf(DocumentPermission.Copy)),
    Edit(R.string.viewer_protect_edit, setOf(DocumentPermission.Edit, DocumentPermission.Assemble)),
    Comment(R.string.viewer_protect_comment, setOf(DocumentPermission.Annotate, DocumentPermission.FillForms)),
    ;

    companion object {
        /** What a document that denies [denied] allows. */
        fun of(denied: Set<DocumentPermission>): Set<Allowed> =
            entries.filterTo(mutableSetOf()) { group -> group.permissions.none { it in denied } }
    }
}

/**
 * What the reader types and chooses in the [ProtectionDialog]. The passwords are not saved with the screen, as saved state can be
 * written to disk, and passwords must never be.
 */
internal class ProtectionForm {
    val currentOwner = TextFieldState()
    val password = TextFieldState()
    val repeated = TextFieldState()
    val owner = TextFieldState()

    /** What is typed, as [request] needs it, or null while something is missing or wrong. */
    fun request(removes: Boolean, limits: Boolean, allowed: Set<Allowed>, needsOwner: Boolean): ProtectionRequest? {
        val current = passwordIn(currentOwner)
        if (needsOwner && current == null) return null
        val protection = if (removes) Protection.None else passwords(limits, allowed)
        return protection?.let { ProtectionRequest(it, current.takeIf { needsOwner }) }
    }

    private fun passwords(limits: Boolean, allowed: Set<Allowed>): Protection? {
        val open = passwordIn(password)
        val owner = if (limits) passwordIn(owner) else open
        val denied = if (limits) (Allowed.entries - allowed).flatMapTo(mutableSetOf()) { it.permissions } else mutableSetOf()
        val isComplete = when {
            owner?.isUsable != true || open?.isUsable == false || isMistyped -> false
            limits -> denied.isNotEmpty() && !isSameOwner
            else -> true
        }
        return if (isComplete && owner != null) Protection.Passwords(open, owner, denied) else null
    }

    /** Whether the two passwords to open the document differ. */
    val isMistyped: Boolean get() = passwordIn(password)?.composed != passwordIn(repeated)?.composed

    /** Whether the owner's password is the one everybody opens the document with. */
    val isSameOwner: Boolean get() = passwordIn(owner)?.let { it.composed == passwordIn(password)?.composed } == true

    companion object {
        fun isTooLong(field: TextFieldState): Boolean = passwordIn(field)?.isUsable == false

        private fun passwordIn(field: TextFieldState): DocumentPassword? =
            field.text.toString().takeIf { it.isNotEmpty() }?.let(::DocumentPassword)
    }
}

/**
 * Protects [document] with a password, limits what a reader may do without the owner's, changes that, or removes it
 * (docs/adr/0074-password-protection.md), in its own file or in a copy.
 */
@Composable
internal fun ProtectionDialog(document: ShownDocument, onDismiss: () -> Unit) {
    val protection = document.file.protection
    val security = document.properties.info.security
    val needsOwner = security.denied.isNotEmpty()
    val form = remember(document) { ProtectionForm() }
    var removes by rememberSaveable { mutableStateOf(false) }
    // As the document is now, so a new password alone lifts no limits.
    val limited = security.deniedToOthers
    var limits by rememberSaveable { mutableStateOf(limited.isNotEmpty()) }
    var allowed by rememberSaveable { mutableStateOf(if (limited.isEmpty()) emptySet() else Allowed.of(limited)) }
    val close = {
        protection.dismiss()
        onDismiss()
    }
    AskForCopy(document)
    val request = form.request(removes, limits, allowed, needsOwner)
    val isReady = request != null && !protection.isWorking
    AlertDialog(
        onDismissRequest = { if (!protection.isWorking) close() },
        title = { Text(stringResource(R.string.viewer_protect_title)) },
        text = {
            // The keyboard learns nothing from a password (PLAN.md section 4.1).
            PrivateKeyboard {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (security.encryption != null) WhatToDo(removes) { removes = it }
                    if (needsOwner) CurrentOwner(form, protection)
                    if (!removes) {
                        NewPasswords(form, limits)
                        SwitchRow(
                            R.string.viewer_protect_limit,
                            limits,
                            supporting = stringResource(R.string.viewer_protect_limit_hint),
                            horizontalPadding = 0.dp,
                        ) { limits = it }
                        if (limits) Limits(form, allowed) { allowed = it }
                        val opensFreely = limits && form.password.text.isEmpty()
                        Text(stringResource(if (opensFreely) R.string.viewer_protect_lost_owner else R.string.viewer_protect_lost))
                    }
                    Outcome(protection)
                }
            }
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = close, enabled = !protection.isWorking) { Text(stringResource(R.string.viewer_cancel)) }
                PlainButton(onClick = { request?.let { protection.start(it, asCopy = true) } }, enabled = isReady) {
                    Text(stringResource(R.string.viewer_save_copy))
                }
                if (document.file.canSave) {
                    PlainButton(onClick = { request?.let { protection.start(it, asCopy = false) } }, enabled = isReady) {
                        Text(stringResource(R.string.viewer_save))
                    }
                }
            }
        },
    )
}

/** Asks for the file of the copy once it is ready to be written. */
@Composable
private fun AskForCopy(document: ShownDocument) {
    val protection = document.file.protection
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(PDF_TYPE)) { copy: Uri? ->
        protection.chose(copy?.toString())
    }
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(protection.readyForCopy) {
        if (!protection.readyForCopy) asked = false
        // Not again when the screen turns behind the picker.
        if (!protection.readyForCopy || asked) return@LaunchedEffect
        asked = true
        try {
            create.launch(document.name)
        } catch (expected: ActivityNotFoundException) {
            protection.noPicker()
        }
    }
}

@Composable
private fun WhatToDo(removes: Boolean, onChange: (Boolean) -> Unit) {
    Column(Modifier.selectableGroup()) {
        RadioChoice(stringResource(R.string.viewer_protect_change), chosen = !removes) { onChange(false) }
        RadioChoice(stringResource(R.string.viewer_protect_remove), chosen = removes) { onChange(true) }
    }
}

@Composable
private fun CurrentOwner(form: ProtectionForm, protection: DocumentProtection) {
    Text(stringResource(R.string.viewer_protect_owner_only))
    val isWrong = protection.problem == ProtectionProblem.WrongOwner
    PasswordField(
        form.currentOwner,
        R.string.viewer_protect_current_owner,
        Modifier.testTag(PROTECT_CURRENT_OWNER_TAG),
        error = UiR.string.ui_password_wrong.takeIf { isWrong },
    )
}

@Composable
private fun NewPasswords(form: ProtectionForm, limits: Boolean) {
    PasswordField(
        form.password,
        R.string.viewer_protect_password,
        Modifier.testTag(PROTECT_PASSWORD_TAG),
        error = R.string.viewer_protect_too_long.takeIf { ProtectionForm.isTooLong(form.password) },
        hint = R.string.viewer_protect_password_optional.takeIf { limits },
    )
    PasswordField(
        form.repeated,
        R.string.viewer_protect_repeat,
        Modifier.testTag(PROTECT_REPEAT_TAG),
        error = R.string.viewer_protect_mistyped.takeIf { form.repeated.text.isNotEmpty() && form.isMistyped },
    )
}

@Composable
private fun Limits(form: ProtectionForm, allowed: Set<Allowed>, onChange: (Set<Allowed>) -> Unit) {
    PasswordField(
        form.owner,
        R.string.viewer_protect_owner,
        Modifier.testTag(PROTECT_OWNER_TAG),
        error = when {
            ProtectionForm.isTooLong(form.owner) -> R.string.viewer_protect_too_long
            form.isSameOwner -> R.string.viewer_protect_same
            else -> null
        },
        hint = R.string.viewer_protect_owner_hint,
    )
    Column {
        Text(stringResource(R.string.viewer_protect_allow), style = MaterialTheme.typography.titleSmall)
        if (allowed.size == Allowed.entries.size) {
            Text(stringResource(R.string.viewer_protect_allows_all), color = MaterialTheme.colorScheme.error)
        }
        for (each in Allowed.entries) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(value = each in allowed, role = Role.Checkbox) { onChange(if (it) allowed + each else allowed - each) }
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = each in allowed, onCheckedChange = null)
                Text(stringResource(each.label), Modifier.padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun PasswordField(state: TextFieldState, label: Int, modifier: Modifier, error: Int?, hint: Int? = null) {
    val supporting = error ?: hint
    OutlinedSecureTextField(
        state = state,
        modifier = modifier.fillMaxWidth(),
        label = { Text(stringResource(label)) },
        supportingText = supporting?.let { { Text(stringResource(it)) } },
        isError = error != null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next),
    )
}

/** That the document is being written, or why it was not. */
@Composable
private fun Outcome(protection: DocumentProtection) {
    if (protection.isWorking) LinearProgressIndicator(Modifier.fillMaxWidth())
    val text = when (protection.problem) {
        ProtectionProblem.FileChanged -> R.string.viewer_protect_file_changed
        ProtectionProblem.NotWritten -> R.string.viewer_protect_not_written
        ProtectionProblem.NotProtected -> R.string.viewer_protect_not_made
        // Said at the field.
        ProtectionProblem.WrongOwner, null -> return
    }
    Text(stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
}
