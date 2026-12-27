// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.RedactDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A word found, marked and taken out through the app (docs/adr/0080-redaction.md), with what the document had marks on already.
 * The app warns of the marks before it saves. The file is left where `tools/corpus/check-redacted.py` looks for what was taken out.
 */
@RunWith(AndroidJUnit4::class)
class RedactionEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        app.clear()
        // What a run before left must not pass for this one's.
        app.shell("rm -rf $FOR_HOST")
        file = DownloadsTestFile(instrumentation, RedactDocument.ASSET)
    }

    @After
    fun cleanUp() {
        file.delete()
        app.clear()
        app.device.pressHome()
    }

    /** Its text counts as enabled while the button is not. */
    private fun clickOnceEnabled(name: String) =
        app.find(By.enabled(true).hasChild(By.text(app.string(name)))).click()

    private fun save() {
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_save")).enabled(true)).click()
    }

    @Test
    fun aWordIsFoundMarkedTakenOutAndGoneFromTheFile() {
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(file.name)
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("ui_tools"))).click()
        app.find(By.text(app.string("ui_tool_organize")))
        val isInView = app.shows(By.text(app.string("ui_tool_redact")))
        val tool = By.text(app.string("ui_tool_redact"))
        (if (isInView) app.find(tool) else app.scrolledTo(tool)).click()

        app.findStill(app.string("viewer_redact_more")).click()
        app.find(By.text(app.string("viewer_redact_find_menu"))).click()
        app.find(By.clazz(EditText::class.java)).text = WORD
        clickOnceEnabled("viewer_redact_mark_button")
        app.find(By.text(app.plural("viewer_redact_marks", RedactDocument.PENDING.marks + 1)))

        // It hides nothing yet, which the app says before it saves.
        app.findStill(app.string("viewer_annotate_done")).click()
        save()
        app.find(By.text(app.string("viewer_marks_title")))
        app.find(By.text(app.string("viewer_marks_show"))).click()

        clickOnceEnabled("viewer_redact_apply")
        app.find(By.text(app.string("viewer_redact_apply_title")))
        app.find(By.text(app.plural("viewer_redact_titles", RedactDocument.PENDING.titles)))
        clickOnceEnabled("viewer_redact_apply")
        app.find(By.text(app.string("viewer_redact_applied")))
        app.findStill(app.string("viewer_annotate_done")).click()
        save()
        app.find(By.text(app.string("viewer_saved")))

        app.shell("mkdir -p $FOR_HOST")
        app.shell("cp $DOWNLOADS/${file.name} $FOR_HOST/redact.pdf")
        assertWithMessage("The file is on its way to the host").that(app.shell("ls $FOR_HOST").lines()).contains("redact.pdf")
    }

    private companion object {
        const val FOR_HOST = "/data/local/tmp/papricot-redacted-in-app"
        const val DOWNLOADS = "/storage/emulated/0/Download"

        /** Has no mark on it in the file; `check-redacted.py` knows it. */
        const val WORD = "${RedactDocument.KEPT}-before"
    }
}
