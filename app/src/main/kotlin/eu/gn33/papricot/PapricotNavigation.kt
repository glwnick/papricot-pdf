// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.net.Uri
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import eu.gn33.papricot.core.ui.Tool
import eu.gn33.papricot.feature.home.HomeRoute
import eu.gn33.papricot.feature.home.HomeViewModel
import eu.gn33.papricot.feature.organize.FileTools
import eu.gn33.papricot.feature.organize.MergeRoute
import eu.gn33.papricot.feature.settings.AboutNavigation
import eu.gn33.papricot.feature.settings.AboutScreen
import eu.gn33.papricot.feature.settings.AppLicenseScreen
import eu.gn33.papricot.feature.settings.CrashReportScreen
import eu.gn33.papricot.feature.settings.CrashReportsScreen
import eu.gn33.papricot.feature.settings.CrashReportsViewModel
import eu.gn33.papricot.feature.settings.FontsRoute
import eu.gn33.papricot.feature.settings.FontsViewModel
import eu.gn33.papricot.feature.settings.SettingsNavigation
import eu.gn33.papricot.feature.settings.SettingsRoute
import eu.gn33.papricot.feature.settings.SettingsViewModel
import eu.gn33.papricot.feature.settings.ThirdPartyLicenseScreen
import eu.gn33.papricot.feature.settings.ThirdPartyLicensesScreen
import eu.gn33.papricot.feature.sign.CertificateRoute
import eu.gn33.papricot.feature.sign.CertificatesRoute
import eu.gn33.papricot.feature.sign.CertificatesViewModel
import eu.gn33.papricot.feature.sign.NewCertificateRoute
import eu.gn33.papricot.feature.sign.NewSignatureRoute
import eu.gn33.papricot.feature.sign.SignDocumentNavigation
import eu.gn33.papricot.feature.sign.SignDocumentRoute
import eu.gn33.papricot.feature.sign.SignDocumentViewModel
import eu.gn33.papricot.feature.sign.SignatureDate
import eu.gn33.papricot.feature.sign.SignatureSheetRoute
import eu.gn33.papricot.feature.sign.SignaturesRoute
import eu.gn33.papricot.feature.sign.SignaturesViewModel
import eu.gn33.papricot.feature.tools.ToolsRoute
import eu.gn33.papricot.feature.viewer.AnnotatingViewModel
import eu.gn33.papricot.feature.viewer.ReadingColorsViewModel
import eu.gn33.papricot.feature.viewer.ReadingOptionsViewModel
import eu.gn33.papricot.feature.viewer.SignatureChoice
import eu.gn33.papricot.feature.viewer.SigningScreens
import eu.gn33.papricot.feature.viewer.StartingTool
import eu.gn33.papricot.feature.viewer.ViewerRoute
import eu.gn33.papricot.feature.viewer.ViewerUiState
import eu.gn33.papricot.feature.viewer.ViewerViewModel
import eu.gn33.papricot.feature.viewer.toSign
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.Serializable

/** The home screen. */
@Serializable
data object HomeDestination

/** Every tool (docs/adr/0073-tools-and-document-details.md), from home. */
@Serializable
data object ToolsDestination

/**
 * The viewer, showing the document at [uri] (kept so the document opens again after Android stopped the app), and starting with
 * [tool], if the reader picked the document for one.
 */
@Serializable
data class ViewerDestination(val uri: String, val tool: Tool? = null)

/**
 * Putting several files into one new PDF (docs/adr/0070-merging.md), or [onlyPictures] (docs/adr/0071-pictures-to-pdf.md),
 * beginning with those at [uris], if another app sent any.
 */
@Serializable
data class MergeDestination(val uris: List<String> = emptyList(), val onlyPictures: Boolean = false)

/** The settings (docs/adr/0030-settings-about-licenses.md). */
@Serializable
data object SettingsDestination

/** The saved signatures (docs/adr/0057-signature-vault.md), from the settings. */
@Serializable
data object SignaturesDestination

/** Making a signature. */
@Serializable
data object NewSignatureDestination

/** The certificates documents are signed with (docs/adr/0060-certificates.md), from the settings. */
@Serializable
data object CertificatesDestination

/** One certificate, by its [id]. */
@Serializable
data class CertificateDestination(val id: String)

/** Making a certificate. */
@Serializable
data object NewCertificateDestination

/** Signing the document in the viewer digitally (docs/adr/0061-signing-flow.md). */
@Serializable
data object SignDocumentDestination

/** The fonts for text written on pages (docs/adr/0078-fonts-for-added-text.md), from the settings. */
@Serializable
data object FontsDestination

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

/** What the settings and the screens they lead to show, made when one is first needed. */
class SettingsViewModels(
    val settings: () -> SettingsViewModel,
    val fonts: () -> FontsViewModel,
    val crashReports: () -> CrashReportsViewModel,
)

/** What the screens of `:feature:sign` show, made when one is first needed. */
class SigningViewModels(
    val signatures: () -> SignaturesViewModel,
    val certificates: () -> CertificatesViewModel,
    val document: () -> SignDocumentViewModel,
)

/** What the viewer reads from the settings and changes in them. */
class ViewerSettingsModels(
    val reading: ReadingColorsViewModel,
    val options: ReadingOptionsViewModel,
    val annotating: AnnotatingViewModel,
)

/**
 * The app's screens. What another app sent ([startsWith]) starts in the viewer, or where several files are merged with
 * [fileTools], so going back returns to that app; otherwise the app starts at home, and the viewer goes back to home, closing
 * the document.
 */
@Composable
fun PapricotNavigation(
    startsWith: Sent?,
    viewer: ViewerViewModel,
    viewerSettings: ViewerSettingsModels,
    home: () -> HomeViewModel,
    settings: SettingsViewModels,
    signing: SigningViewModels,
    fileTools: () -> FileTools,
    sent: Flow<Sent>,
    onLeaveApp: () -> Unit,
    warmUpEngine: () -> Unit,
) {
    val navigation = rememberNavController()
    LaunchedEffect(navigation) {
        sent.collect { what ->
            when (what) {
                is Sent.Document -> navigation.showDocument(what.uri)
                is Sent.Files -> navigation.navigate(what.destination) { popUpTo<ViewerDestination> { inclusive = true } }
            }
        }
    }
    NavHost(
        navController = navigation,
        startDestination = when (startsWith) {
            null -> HomeDestination
            is Sent.Document -> ViewerDestination(startsWith.uri.toString())
            is Sent.Files -> startsWith.destination
        },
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
                onOpenTools = { navigation.navigate(ToolsDestination) },
            )
        }
        composable<ToolsDestination> {
            ToolsRoute(
                onBack = { navigation.popBackStack() },
                onMakeNew = { tool -> navigation.navigate(MergeDestination(onlyPictures = tool == Tool.PicturesToPdf)) },
                onDocument = { uri, tool ->
                    viewer.show(uri)
                    navigation.showDocument(uri, tool)
                },
                onPickerLaunching = warmUpEngine,
            )
        }
        merge(navigation, fileTools, onLeaveApp) { uri ->
            viewer.show(uri)
            navigation.navigate(ViewerDestination(uri.toString())) { popUpTo<MergeDestination> { inclusive = true } }
        }
        settings(navigation, settings)
        signatures(navigation, signing.signatures)
        certificates(navigation, signing.certificates)
        signDocument(navigation, viewer, signing)
        viewer(navigation, viewer, viewerSettings, signing, ViewerWays(onLeaveApp, warmUpEngine))
    }
}

private val Sent.Files.destination get() = MergeDestination(uris.map(Uri::toString), onlyPictures)

/** Merging files with [tools]; [onMerged] shows the new document in its place. */
private fun NavGraphBuilder.merge(navigation: NavController, tools: () -> FileTools, onLeaveApp: () -> Unit, onMerged: (Uri) -> Unit) {
    composable<MergeDestination> { entry ->
        val asked = entry.toRoute<MergeDestination>()
        MergeRoute(
            tools = tools(),
            uris = asked.uris,
            onlyPictures = asked.onlyPictures,
            onBack = { if (!navigation.popBackStack()) onLeaveApp() },
            onMerged = onMerged,
        )
    }
}

/** What the viewer has the app do: leave ([onLeaveApp]) a document another app sent, and [warmUpEngine] as the picker opens. */
private class ViewerWays(val onLeaveApp: () -> Unit, val warmUpEngine: () -> Unit)

/** The viewer, with the reader's [settings], the [signing] screens' models and the [ways] out of it. */
private fun NavGraphBuilder.viewer(
    navigation: NavController,
    viewer: ViewerViewModel,
    settings: ViewerSettingsModels,
    signing: SigningViewModels,
    ways: ViewerWays,
) {
    composable<ViewerDestination> { entry ->
        val opened by remember(entry) { entry.savedStateHandle.getStateFlow(SAVED_COPY, entry.toRoute<ViewerDestination>().uri) }
            .collectAsStateWithLifecycle()
        // A document saved into a copy is that copy from then on (docs/adr/0036-saving.md), also when it opens again.
        val uri = viewer.copies.whereIs(opened.toUri())
        LaunchedEffect(uri) { entry.savedStateHandle[SAVED_COPY] = uri.toString() }
        // Opens the document again if Android stopped the app while it was shown; otherwise it is open already.
        LaunchedEffect(uri) { viewer.show(uri) }
        // Back is Navigation's own, with Android's predictive animation: to home, or out of the app for a document
        // another app sent.
        val leave = { if (!navigation.popBackStack()) ways.onLeaveApp() }
        ViewerRoute(
            viewModel = viewer,
            reading = settings.reading,
            options = settings.options,
            annotating = settings.annotating,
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
            onPickerLaunching = ways.warmUpEngine,
            startWith = remember(entry) { StartingTool(entry.toRoute<ViewerDestination>().tool, entry.savedStateHandle) },
            signingScreens = SigningScreens(
                picker = { choice ->
                    SignaturePicker(choice, signing.signatures(), onNew = { navigation.navigate(NewSignatureDestination) })
                },
                onDigital = { navigation.navigate(SignDocumentDestination) },
            ),
        )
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
        onDigital = choice.onDigital,
    )
}

/**
 * Signing the document in the viewer, which then shows the signed one: a copy, or its file as it is now. Without a document
 * on its way to be signed, as after Android stopped the app, back to the viewer.
 */
private fun NavGraphBuilder.signDocument(navigation: NavController, viewer: ViewerViewModel, signing: SigningViewModels) {
    composable<SignDocumentDestination> { entry ->
        val state by viewer.state.collectAsStateWithLifecycle()
        val shown = remember(entry) { mutableStateOf(state.toSign) }
        val isOpen = state is ViewerUiState.Showing
        LaunchedEffect(isOpen) { if (!isOpen || shown.value == null) navigation.popBackStack(SignDocumentDestination, inclusive = true) }
        shown.value?.let { document ->
            SignDocumentRoute(
                document,
                signing.document(),
                signing.signatures(),
                SignDocumentNavigation(
                    back = { navigation.popBackStack() },
                    certificates = { navigation.navigate(CertificatesDestination) },
                    newSignature = { navigation.navigate(NewSignatureDestination) },
                    done = { copy ->
                        viewer.showSigned(copy?.toUri())?.let(navigation::showDocument)
                    },
                ),
            )
        }
    }
}

/** The saved signatures, and making one. */
private fun NavGraphBuilder.signatures(navigation: NavController, signatures: () -> SignaturesViewModel) {
    val back: () -> Unit = { navigation.popBackStack() }
    composable<SignaturesDestination> {
        SignaturesRoute(viewModel = signatures(), onBack = back, onAdd = { navigation.navigate(NewSignatureDestination) })
    }
    composable<NewSignatureDestination> { NewSignatureRoute(viewModel = signatures(), onBack = back, onMade = back) }
}

/** The certificates, one of them, and making one. */
private fun NavGraphBuilder.certificates(navigation: NavController, certificates: () -> CertificatesViewModel) {
    val back: () -> Unit = { navigation.popBackStack() }
    composable<CertificatesDestination> {
        CertificatesRoute(
            viewModel = certificates(),
            onBack = back,
            onOpen = { id -> navigation.navigate(CertificateDestination(id)) },
            onMake = { navigation.navigate(NewCertificateDestination) },
        )
    }
    composable<CertificateDestination> { entry ->
        CertificateRoute(viewModel = certificates(), id = entry.toRoute<CertificateDestination>().id, onBack = back)
    }
    composable<NewCertificateDestination> { NewCertificateRoute(viewModel = certificates(), onBack = back, onMade = back) }
}

/** The settings and the screens they lead to. */
private fun NavGraphBuilder.settings(navigation: NavController, viewModels: SettingsViewModels) {
    val back: () -> Unit = { navigation.popBackStack() }
    composable<SettingsDestination> {
        SettingsRoute(
            viewModel = viewModels.settings(),
            navigation = SettingsNavigation(
                back = back,
                fonts = { navigation.navigate(FontsDestination) },
                signatures = { navigation.navigate(SignaturesDestination) },
                certificates = { navigation.navigate(CertificatesDestination) },
                crashReports = { navigation.navigate(CrashReportsDestination) },
                about = { navigation.navigate(AboutDestination) },
            ),
        )
    }
    composable<FontsDestination> { FontsRoute(viewModel = viewModels.fonts(), onBack = back) }
    composable<CrashReportsDestination> { entry ->
        // Made once for the entry: a new flow on each recomposition would start collecting it again.
        val deleted = remember(entry) {
            entry.savedStateHandle.getStateFlow(DELETED_REPORT, 0L).filter { it != 0L }.onEach {
                entry.savedStateHandle[DELETED_REPORT] = 0L
            }
        }
        CrashReportsScreen(
            viewModel = viewModels.crashReports(),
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
            viewModel = viewModels.crashReports(),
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

/** The copy the viewer's document was saved into. */
private const val SAVED_COPY = "savedCopy"

/** The crash report the user deleted on its own screen, for the list to offer it back. */
private const val DELETED_REPORT = "deletedReport"

/** Shows the viewer for [uri], starting with [tool] if there is one, replacing a viewer already shown rather than stacking another. */
private fun NavController.showDocument(uri: Uri, tool: Tool? = null) {
    navigate(ViewerDestination(uri.toString(), tool)) {
        popUpTo<ViewerDestination> { inclusive = true }
        launchSingleTop = true
    }
}

/** Short duration from docs/design.md section 6: screens change with a quick fade. */
private const val SCREEN_FADE_MS = 150
