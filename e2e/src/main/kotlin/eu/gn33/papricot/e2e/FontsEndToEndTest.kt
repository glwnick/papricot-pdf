// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.fonts.BundledFonts
import eu.gn33.papricot.core.model.BundledFont
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Fonts of one's own (docs/adr/0078-fonts-for-added-text.md): added from a file, there after a restart, and removed. */
@RunWith(AndroidJUnit4::class)
class FontsEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private val files = mutableListOf<DownloadsTestFile>()

    @Before
    fun startFresh() {
        app.clear()
    }

    @After
    fun cleanUp() {
        files.forEach { it.delete() }
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aFontIsAddedKeptAndRemoved() {
        val font = BundledFonts.pathOf(BundledFont.Serif, bold = true, italic = true)
        fun removal() = By.desc(app.string("fonts_remove", "Noto Serif Bold Italic"))
        openFonts()
        add(DownloadsTestFile(instrumentation, font))
        app.find(removal())

        app.forceStop()
        openFonts()
        app.find(removal()).click()
        app.find(By.text(app.string("fonts_removed")))
        // The message may be there a moment before the list is without it.
        assertThat(app.device.wait(Until.gone(removal()), TIMEOUT_MS)).isTrue()

        app.forceStop()
        openFonts()
        app.find(By.text(app.string("fonts_add")))
        assertThat(app.shows(removal())).isFalse()
    }

    @Test
    fun aDocumentIsNoFont() {
        openFonts()
        add(DownloadsTestFile(instrumentation))
        app.find(By.text(app.string("fonts_not_one")))
    }

    private fun add(file: DownloadsTestFile) {
        files += file
        app.find(By.text(app.string("fonts_add"))).click()
        SystemPicker(app.device).pick(file.name)
    }

    private fun openFonts() {
        app.start()
        app.find(By.desc(app.string("home_more_options"))).click()
        app.find(By.text(app.string("home_settings"))).click()
        app.scrolledTo(By.text(app.string("settings_fonts"))).click()
        app.find(By.text(app.string("fonts_title")))
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
