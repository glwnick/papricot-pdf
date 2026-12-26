// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import eu.gn33.papricot.core.testing.engine.PagesDocument
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A document protected with a password from home, opened again with it, and freed of it (docs/adr/0074-password-protection.md):
 * it stays open each time it is saved, and the password is left nowhere, neither in the app's files nor in the log.
 */
@RunWith(AndroidJUnit4::class)
class ProtectDocumentEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private lateinit var file: DownloadsTestFile

    @Before
    fun startFresh() {
        app.clear()
        file = DownloadsTestFile(instrumentation, PagesDocument.ASSET)
        val _ = app.shell("logcat -c")
    }

    @After
    fun cleanUp() {
        file.delete()
        app.clear()
        app.device.pressHome()
    }

    private fun button(name: String) = app.find(By.text(app.string(name)).enabled(true))

    private fun openWith(password: String) {
        app.find(By.clazz(EditText::class.java))
        // The dialog moves up as the keyboard comes, and its field is another one then.
        app.device.waitForIdle()
        app.find(By.clazz(EditText::class.java)).text = password
        button("ui_password_open").click()
    }

    private fun awaitDocument() = app.find(By.text(app.string("viewer_page_label_of", "i", 1, PagesDocument.WORDS.size)))

    /** Neither the app's files nor the log hold [PASSWORD]. */
    private fun assertPasswordIsNowhere() {
        val found = app.shell("run-as eu.gn33.papricot grep -rl $PASSWORD /data/data/eu.gn33.papricot")
        assertWithMessage("Files of the app that hold the password").that(found).isEmpty()
        assertWithMessage("The app's files can be searched").that(app.shell("run-as eu.gn33.papricot ls files")).isNotEmpty()
        // But for what this test itself typed and searched for.
        val log = app.shell("logcat -d").lines().filter { PASSWORD in it && " UiObject2: " !in it && "grep" !in it }
        assertWithMessage("Lines of the log that hold the password").that(log).isEmpty()
    }

    @Test
    fun aDocumentIsProtectedFromHomeOpenedAgainAndFreed() {
        app.start()
        app.find(By.desc(app.string("ui_tools"))).click()
        app.find(By.text(app.string("ui_tool_protect"))).click()
        SystemPicker(app.device).pick(file.name)
        app.find(By.text(app.string("viewer_protect_title")))
        for (field in app.device.findObjects(By.clazz(EditText::class.java))) field.text = PASSWORD
        button("viewer_save").click()
        app.find(By.text(app.string("viewer_protect_done")))
        awaitDocument()
        assertPasswordIsNowhere()

        // Opened again, it asks, and refuses another password.
        app.forceStop()
        app.start()
        app.find(By.text(file.name)).click()
        openWith("another")
        app.find(By.text(app.string("ui_password_wrong")))
        openWith(PASSWORD)
        awaitDocument()

        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("ui_tools"))).click()
        app.find(By.text(app.string("ui_tool_organize")))
        app.scrolledTo(By.text(app.string("ui_tool_protect"))).click()
        app.find(By.text(app.string("viewer_protect_remove"))).click()
        button("viewer_save").click()
        app.find(By.text(app.string("viewer_protect_removed")))
        awaitDocument()
        assertPasswordIsNowhere()

        app.forceStop()
        app.start()
        app.find(By.text(file.name)).click()
        awaitDocument()
        assertThat(app.shows(By.clazz(EditText::class.java))).isFalse()
    }

    private companion object {
        /** With a comma, which some write options are cut at, and nothing a command line would change. */
        const val PASSWORD = "Rhubarb,7421"
    }
}
