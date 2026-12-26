// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.CompressingDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

/** A document made smaller from home, in its own file, which opens again after (docs/adr/0076-compressing.md). */
@RunWith(AndroidJUnit4::class)
class CompressDocumentEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        app.clear()
        file = DownloadsTestFile(instrumentation, CompressingDocument.ASSET)
    }

    @After
    fun cleanUp() {
        file.delete()
        app.clear()
        app.device.pressHome()
    }

    private fun awaitDocument() = app.find(By.text(app.string("viewer_page_of", 1, CompressingDocument.PAGE_COUNT)))

    @Test
    fun aDocumentIsMadeSmallerFromHomeAndOpensAgain() {
        val before = file.size()
        app.start()
        app.find(By.desc(app.string("ui_tools"))).click()
        app.find(By.text(app.string("ui_tool_organize")))
        app.scrolledTo(By.text(app.string("ui_tool_compress"))).click()
        SystemPicker(app.device).pick(file.name)
        // Every level tells its size once it is known, which the smallest does last.
        val hint = Pattern.quote(app.string("viewer_compress_smallest_hint"))
        app.find(By.text(Pattern.compile("$hint\n.*\\d.*", Pattern.DOTALL)))
        app.find(By.text(app.string("viewer_compress_smallest"))).click()
        app.find(By.text(app.string("viewer_save")).enabled(true)).click()
        app.find(By.textStartsWith(app.string("viewer_compress_done", "", "").substringBefore("  ")))
        awaitDocument()
        assertThat(file.size()).isLessThan(before / 2)

        app.forceStop()
        app.start()
        app.find(By.text(file.name)).click()
        awaitDocument()
    }
}
