// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.net.Uri
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.core.net.toUri
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import eu.gn33.papricot.feature.home.HomeRoute
import eu.gn33.papricot.feature.home.HomeViewModel
import eu.gn33.papricot.feature.settings.AboutNavigation
import eu.gn33.papricot.feature.settings.AboutScreen
import eu.gn33.papricot.feature.settings.AppLicenseScreen
import eu.gn33.papricot.feature.settings.CrashReportScreen
import eu.gn33.papricot.feature.settings.CrashReportsScreen
import eu.gn33.papricot.feature.settings.CrashReportsViewModel
import eu.gn33.papricot.feature.settings.SettingsNavigation
import eu.gn33.papricot.feature.settings.SettingsRoute
import eu.gn33.papricot.feature.settings.SettingsViewModel
import eu.gn33.papricot.feature.settings.ThirdPartyLicenseScreen
import eu.gn33.papricot.feature.settings.ThirdPartyLicensesScreen
import eu.gn33.papricot.feature.sign.NewSignatureRoute
import eu.gn33.papricot.feature.sign.SignatureDate
import eu.gn33.papricot.feature.sign.SignatureSheetRoute
import eu.gn33.papricot.feature.sign.SignaturesRoute
import eu.gn33.papricot.feature.sign.SignaturesViewModel
import eu.gn33.papricot.feature.viewer.AnnotatingViewModel
import eu.gn33.papricot.feature.viewer.ReadingColorsViewModel
import eu.gn33.papricot.feature.viewer.ReadingOptionsViewModel
import eu.gn33.papricot.feature.viewer.SignatureChoice
import eu.gn33.papricot.feature.viewer.ViewerRoute
import eu.gn33.papricot.feature.viewer.ViewerViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.Serializable

/** The home screen. */
@Serializable
data object HomeDestination

/** The viewer, showing the document at [uri] (kept so the document opens again after Android stopped the app). */
@Serializable
data class ViewerDestination(val uri: String)

/** The settings (docs/adr/0030-settings-about-licenses.md). */
@Serializable
data object SettingsDestination

/** The saved signatures (docs/adr/0057-signature-vault.md), from the settings. */
@Serializable
data object SignaturesDestination

/** Making a signature. */
@Serializable
data object NewSignatureDestination

/** The crash reports, from the settings. */
@Serializable
data object CrashReportsDestination

/** One crash report, by the [time] it was written. */
@Serializable
data class CrashReportDestination(val time: Long)

/** About, from the settings. */
@Serializable
data object AboutDestination

/** The app's own license, from About. */
@Serializable
data object AppLicenseDestination

/** The components the app is built with, from About. */
@Serializable
data object ThirdPartyLicensesDestination

/** One component's license, by its [name]. */
@Serializable
data class ThirdPartyLicenseDestination(val name: String)

/**
 * The app's screens. A document another app sent ([startsWithDocument]) starts in the viewer, so going back returns
 * to that app; otherwise the app starts at home, and the viewer goes back to home, closing the document.
 */
@Composable
fun PapricotNavigation(
    startsWithDocument: Uri?,
    viewer: ViewerViewModel,
    reading: ReadingColorsViewModel,
    options: ReadingOptionsViewModel,
    annotating: AnnotatingViewModel,
    home: () -> HomeViewModel,
    settingsViewModel: () -> SettingsViewModel,
    crashReports: () -> CrashReportsViewModel,
    signatures: () -> SignaturesViewModel,
    sentDocuments: Flow<Uri>,
    onLeaveApp: () -> Unit,
    warmUpEngine: () -> Unit,
) {
    val navigation = rememberNavController()
    LaunchedEffect(navigation) {
        sentDocuments.collect { uri -> navigation.showDocument(uri) }
    }
    NavHost(
        navController = navigation,
        startDestination = startsWithDocument?.let { ViewerDestination(it.toString()) } ?: HomeDestination,
        enterTransition = { fadeIn(tween(SCREEN_FADE_MS)) },
        exitTransition = { fadeOut(tween(SCREEN_FADE_MS)) },
    ) {
        composable<HomeDestination> {
            HomeRoute(
                viewModel = home(),
                onOpenDocument = { uri ->
                    viewer.show(uri)
                    navigation.showDocument(uri)
                },
                onPickerLaunching = warmUpEngine,
                onOpenSettings = { navigation.navigate(SettingsDestination) },
            )
        }
        settings(navigation, settingsViewModel, crashReports)
        signatures(navigation, signatures)
        composable<ViewerDestination> { entry ->
            val uri = entry.toRoute<ViewerDestination>().uri.toUri()
            // Opens the document again if Android stopped the app while it was shown; otherwise it is open already.
            LaunchedEffect(uri) { viewer.show(uri) }
            // Back is Navigation's own, with Android's predictive animation: to home, or out of the app for a document
            // another app sent.
            val leave = { if (!navigation.popBackStack()) onLeaveApp() }
            ViewerRoute(
                viewModel = viewer,
                reading = reading,
                options = options,
                annotating = annotating,
                onOpenAnother = { another ->
                    viewer.show(another)
                    navigation.showDocument(another)
                },
                onClose = leave,
                onLeft = {
                    // The document closes once its screen is gone for good, unless a newer viewer shows it again (the
                    // back stack holds at most one viewer, see showDocument).
                    val newer = try {
                        navigation.getBackStackEntry<ViewerDestination>()
                    } catch (expected: IllegalArgumentException) {
                        null
                    }
                    if (newer?.toRoute<ViewerDestination>()?.uri != uri.toString()) viewer.close(uri)
                },
                onPickerLaunching = warmUpEngine,
                signaturePicker = { choice ->
                    SignaturePicker(
                        choice,
                        signatures(),
                        onNew = { navigation.navigate(NewSignatureDestination) }
                    )
                },
            )
        }
    }
}

/** The saved signatures to choose from for the viewer's [choice]. */
@Composable
private fun SignaturePicker(choice: SignatureChoice, signatures: SignaturesViewModel, onNew: () -> Unit) {
    SignatureSheetRoute(
        viewModel = signatures,
        date = SignatureDate(choice.withDate, choice.onWithDateChange),
        onChoose = choice.onChoose,
        onNew = onNew,
        onDismiss = choice.onDismiss,
    )
}

/** The saved signatures, and making one. */
private fun NavGraphBuilder.signatures(navigation: NavController, signatures: () -> SignaturesViewModel) {
    val back: () -> Unit = { navigation.popBackStack() }
    composable<SignaturesDestination> {
        SignaturesRoute(viewModel = signatures(), onBack = back, onAdd = { navigation.navigate(NewSignatureDestination) })
    }
    composable<NewSignatureDestination> { NewSignatureRoute(viewModel = signatures(), onBack = back, onMade = back) }
}

/** The settings and the screens they lead to. */
private fun NavGraphBuilder.settings(
    navigation: NavController,
    settingsViewModel: () -> SettingsViewModel,
    crashReports: () -> CrashReportsViewModel,
) {
    val back: () -> Unit = { navigation.popBackStack() }
    composable<SettingsDestination> {
        SettingsRoute(
            viewModel = settingsViewModel(),
            navigation = SettingsNavigation(
                back = back,
                signatures = { navigation.navigate(SignaturesDestination) },
                crashReports = { navigation.navigate(CrashReportsDestination) },
                about = { navigation.navigate(AboutDestination) },
            ),
        )
    }
    composable<CrashReportsDestination> { entry ->
        // Made once for the entry: a new flow on each recomposition would start collecting it again.
        val deleted = remember(entry) {
            entry.savedStateHandle.getStateFlow(DELETED_REPORT, 0L).filter { it != 0L }.onEach {
                entry.savedStateHandle[DELETED_REPORT] = 0L
            }
        }
        CrashReportsScreen(
            viewModel = crashReports(),
            onBack = back,
            onOpen = { time -> navigation.navigate(CrashReportDestination(time)) },
            deleted = deleted,
        )
    }
    composable<CrashReportDestination> { entry ->
        // The list offers to undo the report's deletion once back there.
        val list = remember(entry) { navigation.getBackStackEntry<CrashReportsDestination>() }
        val time = entry.toRoute<CrashReportDestination>().time
        CrashReportScreen(
            viewModel = crashReports(),
            time = time,
            onBack = back,
            onDelete = {
                list.savedStateHandle[DELETED_REPORT] = time
                navigation.popBackStack()
            },
        )
    }
    composable<AboutDestination> {
        AboutScreen(
            AboutNavigation(
                back = back,
                license = { navigation.navigate(AppLicenseDestination) },
                thirdPartyLicenses = { navigation.navigate(ThirdPartyLicensesDestination) },
            ),
        )
    }
    composable<AppLicenseDestination> { AppLicenseScreen(onBack = back) }
    composable<ThirdPartyLicensesDestination> {
        ThirdPartyLicensesScreen(onBack = back, onOpen = { name -> navigation.navigate(ThirdPartyLicenseDestination(name)) })
    }
    composable<ThirdPartyLicenseDestination> { entry ->
        ThirdPartyLicenseScreen(name = entry.toRoute<ThirdPartyLicenseDestination>().name, onBack = back)
    }
}

/** The crash report the user deleted on its own screen, for the list to offer it back. */
private const val DELETED_REPORT = "deletedReport"

/** Shows the viewer for [uri], replacing a viewer already shown rather than stacking another. */
private fun NavController.showDocument(uri: Uri) {
    navigate(ViewerDestination(uri.toString())) {
        popUpTo<ViewerDestination> { inclusive = true }
        launchSingleTop = true
    }
}

/** Short duration from docs/design.md section 6: screens change with a quick fade. */
private const val SCREEN_FADE_MS = 150
