// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.app.Activity
import android.app.Application
import android.graphics.Color
import android.os.Bundle
import androidx.core.view.WindowCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.storage.CrashLog
import eu.gn33.papricot.feature.settings.LicenseText
import eu.gn33.papricot.feature.settings.ThirdPartyLicenses
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import eu.gn33.papricot.core.ui.R as UiR
import eu.gn33.papricot.feature.home.R as HomeR
import eu.gn33.papricot.feature.settings.R as SettingsR

/**
 * Settings, About and the licenses in the real app (docs/adr/0030-settings-about-licenses.md): the list of what the app
 * is built with and every license text in it, the way there from home, a theme that applies at once and stays, and a
 * crash report's deletion that survives the screen turning.
 */
@RunWith(AndroidJUnit4::class)
class SettingsEndToEndTest {
    @get:Rule
    val freshInstall = FreshInstallRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val application = context.applicationContext as Application

    @Test
    fun everyComponentHasItsLicenseTextInTheApp() {
        val components = ThirdPartyLicenses.components(context.assets)

        assertThat(components.map { it.name }).containsAtLeast("MuPDF", "FreeType", "Jetpack Compose", "Kotlin standard library")
        for (component in components) {
            assertWithMessage("${component.name} has no license text").that(component.texts).isNotEmpty()
            for (name in component.texts) {
                val blocks = LicenseText.blocks(ThirdPartyLicenses.text(context.assets, name))
                assertWithMessage("The license text $name of ${component.name}").that(blocks).isNotEmpty()
            }
        }
        assertThat(ThirdPartyLicenses.text(context.assets, ThirdPartyLicenses.APP_LICENSE)).contains("GNU AFFERO GENERAL PUBLIC LICENSE")
    }

    @Test
    fun aboutLeadsToThePrivacyPolicyTheLicensesAndTheSourceCode() {
        ActivityScenario.launch(MainActivity::class.java).use {
            openSettings()
            tapScrolled(text(SettingsR.string.settings_about))
            waitFor(By.text(text(SettingsR.string.about_privacy)))

            tapScrolled(text(SettingsR.string.about_privacy_policy))
            waitFor(By.text(text(UiR.string.ui_link_title)))
            waitFor(By.textContains("gn33.eu/papricot/privacy.html"))
            tap(By.text(text(UiR.string.ui_cancel)))

            tapScrolled(text(SettingsR.string.about_source_code))
            waitFor(By.text(text(UiR.string.ui_link_title)))
            waitFor(By.textContains("github.com/glwnick/papricot-pdf"))
            tap(By.text(text(UiR.string.ui_cancel)))

            tapScrolled(text(SettingsR.string.about_license))
            waitFor(By.textStartsWith("GNU AFFERO GENERAL PUBLIC LICENSE"))
            device.pressBack()

            tapScrolled(text(SettingsR.string.about_third_party))
            tapScrolled("MuPDF")
            waitFor(By.text("AGPL-3.0-or-later"))
            waitFor(By.textStartsWith("GNU AFFERO GENERAL PUBLIC LICENSE"))
        }
    }

    @Test
    fun aThemeAppliesAtOnceAndStays() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            openSettings()
            assertWithMessage("The emulators start light").that(isDark()).isFalse()
            assertThat(lightSystemBars(scenario)).isTrue()
            tap(By.text(text(SettingsR.string.settings_theme)))
            tap(By.text(text(SettingsR.string.settings_theme_dark)))
            // The sheet stays, over the app now dark.
            waitFor(By.text(text(SettingsR.string.settings_theme_pages)))
            device.pressBack()
            device.wait(Until.gone(By.text(text(SettingsR.string.settings_theme_pages))), TIMEOUT_MS)
            assertThat(device.wait({ isDark() }, TIMEOUT_MS)).isTrue()
            // The system bars' icons turn light over it, also before Android 12, where only the app knows its theme.
            assertThat(lightSystemBars(scenario)).isFalse()
        }
        // Started again, the app is dark from its first screen, without being started twice.
        val starts = countStarts()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitFor(By.desc(text(HomeR.string.home_more_options)))
                assertThat(isDark()).isTrue()
                assertThat(lightSystemBars(scenario)).isFalse()
                assertThat(starts.size).isEqualTo(1)
                openMenuSettings()
                tap(By.text(text(SettingsR.string.settings_theme)))
                tap(By.text(text(SettingsR.string.settings_theme_system)))
            }
        } finally {
            application.unregisterActivityLifecycleCallbacks(starts)
        }
    }

    @Test
    fun aDeletionCanStillBeUndoneAfterTheScreenTurns() {
        val log = CrashLog(CrashLog.folder(context))
        assertThat(log.clear()).isTrue()
        assertThat(log.recordExit(System.currentTimeMillis(), "Process: eu.gn33.papricot:engine\nNot responding\n")).isTrue()
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                openSettings()
                tapScrolled(text(SettingsR.string.settings_crash_reports))
                tap(By.text("Not responding"))
                tap(By.text(text(SettingsR.string.crash_delete)))
                waitFor(By.text(text(SettingsR.string.crash_undo)))

                scenario.recreate()

                // Made again, the screen still hides the report and offers it back, and it was not deleted meanwhile.
                waitFor(By.text(text(SettingsR.string.crash_empty_title)))
                tap(By.text(text(SettingsR.string.crash_undo)))
                waitFor(By.text("Not responding"))
                assertThat(log.count()).isEqualTo(1)
            }
        } finally {
            val _ = log.clear()
        }
    }

    /** Whether the system bars draw dark icons, for a light app. */
    private fun lightSystemBars(scenario: ActivityScenario<MainActivity>): Boolean {
        var light = false
        scenario.onActivity { activity ->
            val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            light = controller.isAppearanceLightStatusBars && controller.isAppearanceLightNavigationBars
        }
        return light
    }

    /** Collects every MainActivity made from now on, until unregistered from [application]. */
    private fun countStarts() = object : Application.ActivityLifecycleCallbacks, MutableList<Activity> by CopyOnWriteArrayList() {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            if (activity is MainActivity) add(activity)
        }

        override fun onActivityStarted(activity: Activity) = Unit

        override fun onActivityResumed(activity: Activity) = Unit

        override fun onActivityPaused(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) = Unit

        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

        override fun onActivityDestroyed(activity: Activity) = Unit
    }.also { application.registerActivityLifecycleCallbacks(it) }

    private fun openSettings() {
        waitFor(By.desc(text(HomeR.string.home_more_options)))
        openMenuSettings()
    }

    private fun openMenuSettings() {
        tap(By.desc(text(HomeR.string.home_more_options)))
        tap(By.text(text(HomeR.string.home_settings)))
        waitFor(By.text(text(SettingsR.string.settings_appearance)))
    }

    /** Whether the app's background, at the right edge halfway down, where no screen here draws anything, is dark. */
    private fun isDark(): Boolean {
        device.waitForIdle()
        val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val pixel = screen.getPixel(screen.width - EDGE_PX, screen.height / 2)
        screen.recycle()
        return Color.luminance(pixel) < DARK_LUMINANCE
    }

    private fun text(id: Int) = context.getString(id)

    private fun waitFor(selector: BySelector): UiObject2 = checkNotNull(device.wait(Until.findObject(selector), TIMEOUT_MS)) {
        "Not shown: $selector"
    }

    private fun tap(selector: BySelector) = waitFor(selector).click()

    /** Scrolls the screen's list until the text shows, then taps it. */
    private fun tapScrolled(label: String) {
        val selector = By.text(label)
        repeat(SCROLLS) {
            val found = device.findObject(selector)
            // A row under the navigation bar is not tapped through it; at the end of the list, the list keeps its last
            // row clear of the bar.
            if (found != null && found.visibleBounds.bottom < device.displayHeight - device.displayHeight / BOTTOM_MARGIN_PART) {
                return found.click()
            }
            val more = device.findObject(By.scrollable(true))?.scroll(Direction.DOWN, SCROLL_PART) ?: true
            device.waitForIdle()
            if (found != null && !more) return tap(selector)
        }
        tap(selector)
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val DARK_LUMINANCE = 0.2f
        const val EDGE_PX = 4
        const val SCROLLS = 30
        const val SCROLL_PART = 0.5f
        const val BOTTOM_MARGIN_PART = 8
    }
}
