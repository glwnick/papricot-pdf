// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.gn33.papricot.core.settings.Theme
import eu.gn33.papricot.core.ui.DialogButtons
import eu.gn33.papricot.core.ui.LinkRow
import eu.gn33.papricot.core.ui.ListScreen
import eu.gn33.papricot.core.ui.PlainButton
import eu.gn33.papricot.core.ui.SwitchRow
import eu.gn33.papricot.core.ui.sectionHeading

/**
 * The settings (docs/adr/0030-settings-about-licenses.md): appearance, reading, forms (docs/adr/0053-form-scripts.md),
 * annotating (docs/adr/0038-annotate-mode.md), privacy, crash reports and About.
 */
@Composable
fun SettingsRoute(viewModel: SettingsViewModel, navigation: SettingsNavigation, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbars = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(viewModel) {
        viewModel.notSaved.collect { snackbars.showSnackbar(resources.getString(R.string.settings_not_saved)) }
    }
    // Back from the crash reports, which may have deleted some.
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshCrashReports()
        onPauseOrDispose {}
    }
    SettingsScreen(state, SettingsActions.of(viewModel), navigation, modifier, snackbars)
}

/** What the user can change on the settings screen. */
internal class SettingsActions(
    val setTheme: (Theme) -> Unit = {},
    val setWallpaperColors: (Boolean) -> Unit = {},
    val reading: ReadingActions = ReadingActions(),
    val setFormScripts: (Boolean) -> Unit = {},
    val annotating: AnnotatingActions = AnnotatingActions(),
    val privacy: PrivacyActions = PrivacyActions(),
) {
    companion object {
        fun of(viewModel: SettingsViewModel) = SettingsActions(
            setTheme = viewModel::setTheme,
            setWallpaperColors = viewModel::setWallpaperColors,
            reading = ReadingActions(viewModel::setVolumeKeysTurnPages, viewModel::setKeepScreenOn),
            setFormScripts = viewModel::setFormScripts,
            annotating = AnnotatingActions(setStylusOnly = viewModel::setStylusOnly, setAuthor = viewModel::setAuthor),
            privacy = PrivacyActions(
                setHistoryOff = viewModel::setHistoryOff,
                clearRecents = viewModel::clearRecents,
                setIncognito = viewModel::setIncognito,
                setHideFromScreenshots = viewModel::setHideFromScreenshots,
                deleteAllData = viewModel::deleteAllData,
            ),
        )
    }
}

/** What the user can change in the reading section. */
internal class ReadingActions(val setVolumeKeys: (Boolean) -> Unit = {}, val setKeepScreenOn: (Boolean) -> Unit = {})

/** What the user can change in the privacy section. */
internal class PrivacyActions(
    val setHistoryOff: (Boolean) -> Unit = {},
    val clearRecents: () -> Unit = {},
    val setIncognito: (Boolean) -> Unit = {},
    val setHideFromScreenshots: (Boolean) -> Unit = {},
    val deleteAllData: () -> Unit = {},
)

/** A decision the settings ask for before deleting what cannot come back. */
internal enum class SettingsConfirmation(val title: Int, val message: Int, val confirm: Int) {
    Clear(R.string.settings_clear_title, R.string.settings_clear_message, R.string.settings_clear),
    HistoryOff(R.string.settings_history_off_title, R.string.settings_history_off_message, R.string.settings_history_off),
    DeleteAll(R.string.settings_delete_all_title, R.string.settings_delete_all_message, R.string.settings_delete_all),
}

@Composable
internal fun SettingsScreen(
    state: SettingsUiState?,
    actions: SettingsActions,
    navigation: SettingsNavigation,
    modifier: Modifier = Modifier,
    snackbars: SnackbarHostState = remember { SnackbarHostState() },
) {
    var choosingTheme by rememberSaveable { mutableStateOf(false) }
    var confirming by rememberSaveable { mutableStateOf<SettingsConfirmation?>(null) }
    var namingAuthor by rememberSaveable { mutableStateOf(false) }
    ListScreen(stringResource(R.string.settings_title), navigation.back, modifier, snackbars) {
        if (state == null) return@ListScreen
        appearance(state, actions, chooseTheme = { choosingTheme = true })
        reading(state, actions)
        forms(state, actions)
        annotating(state, actions, nameAuthor = { namingAuthor = true }, showFonts = navigation.fonts)
        signing(state, navigation)
        privacy(state, actions, navigation, confirm = { confirming = it })
        item(key = "about-space") { Spacer(Modifier.height(24.dp)) }
        item(key = "about") { LinkRow(stringResource(R.string.settings_about), null, navigation.about) }
    }
    if (namingAuthor && state != null) {
        AuthorDialog(
            state.annotating.author,
            onSave = {
                namingAuthor = false
                actions.annotating.setAuthor(it)
            },
            onDismiss = { namingAuthor = false },
        )
    }
    if (choosingTheme && state != null) {
        ThemeSheet(state.appearance.theme, onChoose = actions.setTheme, onDismiss = { choosingTheme = false })
    }
    confirming?.let { confirmation ->
        ConfirmationDialog(
            confirmation,
            onConfirm = {
                confirming = null
                when (confirmation) {
                    SettingsConfirmation.Clear -> actions.privacy.clearRecents()
                    SettingsConfirmation.HistoryOff -> actions.privacy.setHistoryOff(true)
                    SettingsConfirmation.DeleteAll -> actions.privacy.deleteAllData()
                }
            },
            onDismiss = { confirming = null },
        )
    }
}

private fun LazyListScope.appearance(state: SettingsUiState, actions: SettingsActions, chooseTheme: () -> Unit) {
    sectionHeading(R.string.settings_appearance)
    item(key = "theme") {
        LinkRow(stringResource(R.string.settings_theme), stringResource(state.appearance.theme.label), chooseTheme)
    }
    // Android 12 and newer have wallpaper colors; older versions always use the app's own.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        item(key = "wallpaper") {
            SwitchRow(
                stringResource(R.string.settings_wallpaper_colors),
                null,
                state.appearance.wallpaperColors,
                actions.setWallpaperColors
            )
        }
    }
}

private fun LazyListScope.reading(state: SettingsUiState, actions: SettingsActions) {
    sectionHeading(R.string.settings_reading)
    item(key = "volume") {
        SwitchRow(stringResource(R.string.settings_volume_keys), null, state.reading.volumeKeysTurnPages, actions.reading.setVolumeKeys)
    }
    item(key = "screen") {
        SwitchRow(stringResource(R.string.settings_screen_on), null, state.reading.keepScreenOn, actions.reading.setKeepScreenOn)
    }
}

private fun LazyListScope.forms(state: SettingsUiState, actions: SettingsActions) {
    sectionHeading(R.string.settings_forms)
    item(key = "form-scripts") {
        SwitchRow(
            stringResource(R.string.settings_form_scripts),
            stringResource(if (state.formScripts) R.string.settings_form_scripts_on else R.string.settings_form_scripts_off),
            state.formScripts,
            actions.setFormScripts,
        )
    }
}

private fun LazyListScope.signing(state: SettingsUiState, navigation: SettingsNavigation) {
    sectionHeading(R.string.settings_signing)
    item(key = "signatures") {
        val summary = if (state.signing.signatures == 0) {
            stringResource(R.string.settings_signatures_none)
        } else {
            pluralStringResource(R.plurals.settings_signatures_count, state.signing.signatures, state.signing.signatures)
        }
        LinkRow(stringResource(R.string.settings_signatures), summary, navigation.signatures)
    }
    item(key = "certificates") {
        val count = state.signing.certificates
        val summary = if (count == 0) {
            stringResource(R.string.settings_certificates_none)
        } else {
            pluralStringResource(R.plurals.settings_certificates_count, count, count)
        }
        LinkRow(stringResource(R.string.settings_certificates), summary, navigation.certificates)
    }
}

private fun LazyListScope.privacy(
    state: SettingsUiState,
    actions: SettingsActions,
    navigation: SettingsNavigation,
    confirm: (SettingsConfirmation) -> Unit,
) {
    sectionHeading(R.string.settings_privacy)
    item(key = "history") {
        val on = !state.historyOff
        SwitchRow(
            stringResource(R.string.settings_keep_recents),
            stringResource(if (on) R.string.settings_keep_recents_on else R.string.settings_keep_recents_off),
            on,
            { keep ->
                // Turning history off deletes the list: confirmed only when there is one to lose.
                if (keep || !state.hasRecents) actions.privacy.setHistoryOff(!keep) else confirm(SettingsConfirmation.HistoryOff)
            },
        )
    }
    if (state.hasRecents) {
        item(key = "clear") { LinkRow(stringResource(R.string.settings_clear_recents), null, { confirm(SettingsConfirmation.Clear) }) }
    }
    item(key = "incognito") {
        SwitchRow(
            stringResource(R.string.settings_incognito),
            stringResource(R.string.settings_incognito_summary),
            state.privacy.incognito,
            actions.privacy.setIncognito,
        )
    }
    item(key = "screenshots") {
        SwitchRow(
            stringResource(R.string.settings_hide_screenshots),
            stringResource(R.string.settings_hide_screenshots_summary),
            state.privacy.hideFromScreenshots,
            actions.privacy.setHideFromScreenshots,
        )
    }
    item(key = "crashes") {
        val summary = if (state.crashReports == 0) {
            stringResource(R.string.settings_crash_reports_none)
        } else {
            pluralStringResource(R.plurals.settings_crash_reports_count, state.crashReports, state.crashReports)
        }
        LinkRow(stringResource(R.string.settings_crash_reports), summary, navigation.crashReports)
    }
    item(key = "delete-all") {
        LinkRow(
            stringResource(R.string.settings_delete_all_data),
            stringResource(R.string.settings_delete_all_data_summary),
            { confirm(SettingsConfirmation.DeleteAll) },
        )
    }
}

@Composable
private fun ConfirmationDialog(confirmation: SettingsConfirmation, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(confirmation.title)) },
        text = {
            Text(stringResource(confirmation.message), style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph))
        },
        confirmButton = {
            DialogButtons {
                PlainButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) }
                PlainButton(onClick = onConfirm) { Text(stringResource(confirmation.confirm)) }
            }
        },
    )
}

/** The theme's name as the settings show it. */
internal val Theme.label: Int
    get() = when (this) {
        Theme.System -> R.string.settings_theme_system
        Theme.Light -> R.string.settings_theme_light
        Theme.Dark -> R.string.settings_theme_dark
    }

/** The themes, one radio row each; a choice applies at once, behind the sheet (docs/design.md section 7). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThemeSheet(current: Theme, onChoose: (Theme) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        // The sheet reaches the bottom edge, and its content keeps clear of the navigation bar itself: with the default,
        // the sheet stops above the bar and leaves there a strip of its scrim, too small a target to tap.
        contentWindowInsets = { BottomSheetDefaults.modalWindowInsets.only(WindowInsetsSides.Top) },
    ) {
        Column(
            Modifier
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 16.dp),
        ) {
            Text(
                stringResource(R.string.settings_theme),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp),
            )
            Column(Modifier.selectableGroup()) {
                for (theme in Theme.entries) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .selectable(selected = theme == current, role = Role.RadioButton, onClick = { onChoose(theme) })
                            .padding(horizontal = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = theme == current, onClick = null)
                        Text(
                            stringResource(theme.label),
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(start = 16.dp)
                        )
                    }
                }
            }
            Text(
                stringResource(R.string.settings_theme_pages),
                style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Paragraph),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp),
            )
        }
    }
}
