// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.app.UiModeManager
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.BadParcelableException
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import eu.gn33.papricot.core.engine.ipc.RemoteDocumentEngine
import eu.gn33.papricot.core.settings.Appearance
import eu.gn33.papricot.core.settings.Theme
import eu.gn33.papricot.core.ui.Incognito
import eu.gn33.papricot.core.ui.LocalIncognito
import eu.gn33.papricot.core.ui.LocalNavigationBarScrim
import eu.gn33.papricot.core.ui.NavigationBarScrim
import eu.gn33.papricot.core.ui.PrivateKeyboard
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import eu.gn33.papricot.feature.home.HomeViewModel
import eu.gn33.papricot.feature.settings.AppearanceViewModel
import eu.gn33.papricot.feature.settings.CrashReportsViewModel
import eu.gn33.papricot.feature.settings.PrivacyViewModel
import eu.gn33.papricot.feature.settings.SettingsViewModel
import eu.gn33.papricot.feature.settings.isDark
import eu.gn33.papricot.feature.sign.CertificatesViewModel
import eu.gn33.papricot.feature.sign.SignDocumentViewModel
import eu.gn33.papricot.feature.sign.SignaturesViewModel
import eu.gn33.papricot.feature.viewer.AnnotatingViewModel
import eu.gn33.papricot.feature.viewer.LocalVolumeKeys
import eu.gn33.papricot.feature.viewer.ReadingColorsViewModel
import eu.gn33.papricot.feature.viewer.ReadingOptionsViewModel
import eu.gn33.papricot.feature.viewer.ViewerViewModel
import eu.gn33.papricot.feature.viewer.VolumeKeys
import eu.gn33.papricot.feature.viewer.leave
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The app's only activity: the home screen, or the viewer when another app sends a PDF (to view, to edit, or shared).
 *
 * The viewer's ViewModel belongs to the activity rather than to its screen, so a document another app sent starts
 * opening here in [onCreate], before any screen is composed (docs/adr/0010-startup.md); leaving the viewer closes it.
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject
    lateinit var engine: RemoteDocumentEngine

    private val viewer: ViewerViewModel by viewModels()
    private val home: HomeViewModel by viewModels()
    private val reading: ReadingColorsViewModel by viewModels()
    private val options: ReadingOptionsViewModel by viewModels()
    private val annotating: AnnotatingViewModel by viewModels()
    private val appearance: AppearanceViewModel by viewModels()
    private val privacy: PrivacyViewModel by viewModels()
    private val settings: SettingsViewModel by viewModels()
    private val crashReports: CrashReportsViewModel by viewModels()
    private val signatures: SignaturesViewModel by viewModels()
    private val certificates: CertificatesViewModel by viewModels()
    private val signDocument: SignDocumentViewModel by viewModels()

    /** The volume keys, which turn pages while the reader wants them to (ADR 0029). */
    private val volumeKeys = VolumeKeys()

    /** Whether Android draws its scrim behind 3-button navigation: not while the viewer draws its own backdrop there. */
    private val navigationBarScrim = NavigationBarScrim()

    /** Documents sent by other apps while the activity runs, for the navigation to show. */
    private val sentDocuments = Channel<Uri>(Channel.CONFLATED)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val sent = documentIn(intent)
        // After a configuration change the ViewModel still holds the document; only a fresh start opens it.
        if (sent != null && savedInstanceState == null) openSent(sent)
        // Home reads the recent documents and settings off the main thread while the first frame is prepared, so the
        // list is usually ready when home first draws (docs/adr/0017-recents.md).
        if (sent == null) home.startLoading()
        // Read with the settings while the first frame is prepared, so a document's first page is drawn in them.
        val _ = reading.colors
        // And the reading options, so a document opens in the orientation the reader locked.
        val _ = options.options
        // The first frame waits for the app's own appearance, so the app never shows in the wrong theme first, and for
        // the privacy settings, so it is never drawn into a screenshot it should stay out of.
        holdFirstFrameUntil { appearance.appearance.value != null && privacy.privacy.value != null }
        setContent {
            val private by privacy.privacy.collectAsStateWithLifecycle()
            val hidden = private?.hideFromScreenshots ?: false
            // Before the first frame is drawn, unlike a LaunchedEffect. Dialogs and menus inherit the flag.
            DisposableEffect(hidden) {
                hideFromScreenshots(hidden)
                onDispose {}
            }
            val incognitoOn = private?.incognito ?: false
            val incognito = remember(incognitoOn) { Incognito(incognitoOn, privacy::turnOffIncognito) }
            val current by appearance.appearance.collectAsStateWithLifecycle()
            val chosen = current ?: Appearance()
            // Only the theme read from the settings goes to Android: the shipped one, applied before it is read, would
            // undo the theme Android remembers and restart the activity twice.
            val known = current?.theme
            LaunchedEffect(known) { if (known != null) applyThemeToWindows(known) }
            val dark = chosen.theme.isDark(isSystemInDarkTheme())
            val scrimDrawn = navigationBarScrim.isDrawn
            // Before the first frame is drawn, unlike a LaunchedEffect.
            DisposableEffect(dark, scrimDrawn) {
                showSystemBarsFor(dark, scrimDrawn)
                onDispose {}
            }
            PapricotTheme(darkTheme = dark, dynamicColor = chosen.wallpaperColors) {
                CompositionLocalProvider(
                    LocalVolumeKeys provides volumeKeys,
                    LocalNavigationBarScrim provides navigationBarScrim,
                    LocalIncognito provides incognito,
                ) {
                    // While incognito, no text field teaches the keyboard what is typed in it.
                    PrivateKeyboard(private = incognitoOn) {
                        PapricotNavigation(
                            startsWithDocument = sent,
                            viewer = viewer,
                            viewerSettings = ViewerSettingsModels(reading, options, annotating),
                            // Created when home is first shown: a document another app sent needs no recents read.
                            home = { home },
                            settingsViewModel = { settings },
                            crashReports = { crashReports },
                            signing = SigningViewModels({ signatures }, { certificates }, { signDocument }),
                            sentDocuments = sentDocuments.receiveAsFlow(),
                            onLeaveApp = ::finish,
                            warmUpEngine = ::warmUpEngine,
                        )
                    }
                }
            }
        }
        // The screens paint their own background edge to edge; the window's would be filled under them on every frame.
        // The theme keeps it for the window Android shows while the app starts.
        window.setBackgroundDrawable(null)
    }

    /** Keeps the window from drawing until [ready], which a recomposition rechecks; Android shows its starting window till then. */
    private fun holdFirstFrameUntil(ready: () -> Boolean) {
        val content = findViewById<View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(
            object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    if (!ready()) return false
                    content.viewTreeObserver.removeOnPreDrawListener(this)
                    return true
                }
            },
        )
    }

    /**
     * Colors the system bars' icons and scrim for the app's own theme, which before Android 12 only the app knows:
     * [enableEdgeToEdge] alone follows the system's. Without a [scrim], the navigation bar is transparent: a style
     * with a fixed light or dark mode also keeps Android 10 and newer from drawing its own scrim for contrast.
     */
    private fun showSystemBarsFor(dark: Boolean, scrim: Boolean) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
            navigationBarStyle = when {
                scrim -> SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { dark }
                dark -> SystemBarStyle.dark(Color.TRANSPARENT)
                else -> SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
            },
        )
    }

    /**
     * Keeps the window out of screenshots, screen recordings, casting to insecure displays and the recents screen's
     * preview (`FLAG_SECURE`), or lets it back in.
     */
    private fun hideFromScreenshots(hide: Boolean) {
        if (hide) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    /**
     * Tells Android the app's theme (Android 12 and newer), so the window it shows while the app starts, and its own
     * dialogs, have it too. Android keeps it, and changes the configuration only when it differs.
     */
    private fun applyThemeToWindows(theme: Theme) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val mode = when (theme) {
            Theme.System -> UiModeManager.MODE_NIGHT_AUTO
            Theme.Light -> UiModeManager.MODE_NIGHT_NO
            Theme.Dark -> UiModeManager.MODE_NIGHT_YES
        }
        getSystemService(UiModeManager::class.java).setApplicationNightMode(mode)
    }

    // Keys that nothing on screen used, before the window changes the volume with them: the viewer turns pages with
    // them whatever has focus, as nothing in it uses the volume keys.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = volumeKeys.dispatch(event) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = volumeKeys.dispatch(event) || super.onKeyUp(keyCode, event)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        documentIn(intent)?.let { uri ->
            // A document open with unsaved changes asks first whether to save them (docs/adr/0036-saving.md).
            viewer.leave {
                openSent(uri)
                val _ = sentDocuments.trySend(uri)
            }
        }
    }

    private fun openSent(uri: Uri) {
        warmUpEngine()
        viewer.show(uri)
    }

    private fun warmUpEngine() {
        lifecycleScope.launch { engine.warmUp() }
    }

    /** The PDF another app asked to view or edit, or shared, if [intent] carries one. */
    private fun documentIn(intent: Intent): Uri? = when (intent.action) {
        Intent.ACTION_VIEW, Intent.ACTION_EDIT -> intent.data
        Intent.ACTION_SEND -> try {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
        } catch (expected: BadParcelableException) {
            // Extras only the sender can read; nothing to open in them.
            null
        }
        else -> null
    }
}

/** The navigation bar's scrim behind light content where Android draws one (before Android 10), as `enableEdgeToEdge`'s. */
private val LIGHT_SCRIM = Color.argb(0xE6, 0xFF, 0xFF, 0xFF)

/** The same behind dark content. */
private val DARK_SCRIM = Color.argb(0x80, 0x1B, 0x1B, 0x1B)
