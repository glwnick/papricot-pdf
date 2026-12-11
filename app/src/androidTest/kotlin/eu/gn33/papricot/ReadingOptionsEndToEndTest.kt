// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import android.content.Intent
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.net.Uri
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.ContentsDocument
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.copyAssetToFile
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.feature.home.R as HomeR
import eu.gn33.papricot.feature.viewer.R as ViewerR

/**
 * The reading options (ADR 0029) in the real app: chosen in their sheet, the volume keys pressed on the device turn
 * pages without changing the volume, and the screen stays on while the document is shown, and not after.
 */
@RunWith(AndroidJUnit4::class)
class ReadingOptionsEndToEndTest {
    @get:Rule
    val freshInstall = FreshInstallRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val audio = context.getSystemService(AudioManager::class.java)

    @Test
    fun theVolumeKeysTurnPagesOnceTheReaderAsksForIt() = withDocument {
        choose(ViewerR.string.viewer_options_volume_keys)
        val volumes = volumes()

        // Each way on its own, as the volume can be at its lowest or highest already.
        press(KeyEvent.KEYCODE_VOLUME_DOWN, times = 2)
        device.wait(Until.gone(page(1)), TIMEOUT_MS)
        assertWithMessage("page 1 left the screen").that(device.hasObject(page(1))).isFalse()
        assertThat(volumes()).isEqualTo(volumes)
        press(KeyEvent.KEYCODE_VOLUME_UP, times = 2)
        waitFor(page(1))
        assertThat(volumes()).isEqualTo(volumes)
    }

    @Test
    fun theScreenStaysOnWhileTheDocumentIsShownAndNoLonger() {
        val file = DownloadsTestFile(instrumentation)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                tap(By.text(context.getString(HomeR.string.home_open_pdf)))
                SystemPicker(device).pick(file.name)
                waitFor(By.desc(context.getString(ViewerR.string.viewer_page_of, 1, SmokeDocument.PAGE_COUNT)))
                assertThat(scenario.keepsScreenOn()).isFalse()
                choose(ViewerR.string.viewer_options_screen_on)
                device.wait({ scenario.keepsScreenOn() }, TIMEOUT_MS)
                assertThat(scenario.keepsScreenOn()).isTrue()

                // Back on the start screen, the screen may turn off again, and nothing holds the orientation.
                device.pressBack()
                waitFor(By.text(context.getString(HomeR.string.home_open_pdf)))
                device.wait({ !scenario.keepsScreenOn() }, TIMEOUT_MS)
                assertThat(scenario.keepsScreenOn()).isFalse()
                var requested = ActivityInfo.SCREEN_ORIENTATION_LOCKED
                scenario.onActivity { requested = it.requestedOrientation }
                assertThat(requested).isEqualTo(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)
            }
        } finally {
            file.delete()
        }
    }

    /** Opens the reading options from the bar's menu, turns on the option labeled [label], and closes the sheet. */
    private fun choose(label: Int) {
        tap(By.desc(context.getString(ViewerR.string.viewer_more_options)))
        tap(By.text(context.getString(ViewerR.string.viewer_reading_options_menu)))
        tap(By.text(context.getString(label)))
        device.pressBack()
        device.wait(Until.gone(By.text(context.getString(label))), TIMEOUT_MS)
    }

    /** Presses [code] on the device [times] times, as its buttons do. */
    private fun press(code: Int, times: Int) = repeat(times) { instrumentation.sendKeyDownUpSync(code) }

    private fun volumes() = STREAMS.map(audio::getStreamVolume)

    private fun ActivityScenario<MainActivity>.keepsScreenOn(): Boolean {
        var on = false
        onActivity { on = it.window.decorView.keepsScreenOn() }
        return on
    }

    private fun View.keepsScreenOn(): Boolean =
        keepScreenOn || (this is ViewGroup && (0 until childCount).any { getChildAt(it).keepsScreenOn() })

    private fun withDocument(block: () -> Unit) {
        val file = instrumentation.context.copyAssetToFile(ContentsDocument.ASSET, context.cacheDir)
        val request = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.fromFile(file), "application/pdf")
        ActivityScenario.launch<MainActivity>(request.setClass(context, MainActivity::class.java)).use {
            waitFor(page(1))
            block()
        }
    }

    private fun page(number: Int): BySelector = By.desc(
        context.getString(ViewerR.string.viewer_page_of, number, ContentsDocument.PAGE_COUNT)
    )

    private fun tap(selector: BySelector) = waitFor(selector).click()

    private fun waitFor(selector: BySelector) = device.wait(Until.findObject(selector), TIMEOUT_MS).also {
        assertWithMessage("$selector shown").that(it).isNotNull()
    }

    private companion object {
        const val TIMEOUT_MS = 20_000L

        /** The streams the volume keys change when nothing plays: the ringer, or media where a device has no ringer. */
        val STREAMS = listOf(AudioManager.STREAM_RING, AudioManager.STREAM_MUSIC, AudioManager.STREAM_NOTIFICATION)
    }
}
