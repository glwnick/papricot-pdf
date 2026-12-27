// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import eu.gn33.papricot.core.testing.device.SystemPicker
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.regex.Pattern

/**
 * Takes the pictures of the Google Play listing (docs/STORE.md), in the order of its captions, as a user would see
 * them: it opens the made-up documents of `tools/store/make_demo_documents.py` through the system picker, so home
 * lists them, then goes to a chapter by the table of contents, turns night mode on, searches, marks up a page with the
 * annotating tools, organizes pages, signs a form, redacts a letter and shows the privacy settings.
 *
 * Not a check: it runs only when `scripts/store-shots.sh` asks for it (`-e storeShots true`), which puts the
 * documents in Downloads, tidies the status bar and pulls the pictures from this app's `files/store`.
 */
@RunWith(AndroidJUnit4::class)
class StoreScreenshots {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private val requested = InstrumentationRegistry.getArguments().getString("storeShots") == "true"
    private val output = File(instrumentation.context.filesDir, "store")

    /** On a failure, what the screen showed, for scripts/store-shots.sh to keep; then the app as installed. */
    @After
    fun leaveAsInstalled() {
        if (!requested) return
        if (SHOTS.any { !File(output, "${SHOTS.indexOf(it) + 1}_$it.png").exists() }) {
            File(output, "failure.png").outputStream().use { app.screenshot().compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it) }
        }
        app.clear()
    }

    @Test
    fun takeStoreScreenshots() {
        assumeTrue("Only scripts/store-shots.sh takes the store screenshots", requested)
        output.deleteRecursively()
        output.mkdirs()
        app.clear()
        app.start()
        homeShot()
        documentShots()
        annotateShot()
        goHome()
        toolShots()
        privacyShot()
    }

    private fun homeShot() {
        // The app's own colors rather than the emulator's wallpaper's, as on the icon and the website.
        openSettings()
        app.find(By.text(app.string("settings_theme")))
        if (app.shows(By.text(app.string("settings_wallpaper_colors")))) {
            app.find(By.text(app.string("settings_wallpaper_colors"))).click()
        }
        app.device.pressBack()

        // Opened oldest first, so the handbook is on top of the recent files.
        for ((name, pages) in DOCUMENTS) {
            openFromHome(name, pages)
            app.device.pressBack()
            app.find(By.text(name))
        }
        app.find(By.desc(app.string("home_document_options", FAVORITE))).click()
        app.find(By.text(app.string("home_add_favorite"))).click()
        settle()
        save("home")
    }

    private fun documentShots() {
        app.find(By.text(HANDBOOK)).click()
        app.find(By.desc(app.string("viewer_page_of", 1, HANDBOOK_PAGES)))
        menu("viewer_outline")
        app.find(By.text(FIRST_CHAPTER))
        settle()

        // Dragged from above the system's gesture area at the bottom: the sheet opens up, then its list scrolls.
        repeat(MAX_SWIPES) {
            if (!app.shows(By.text(PRUNING))) {
                app.swipeUp()
                settle()
            }
        }
        app.find(By.text(PRUNING)).click()
        app.find(By.desc(app.string("viewer_page_of", PRUNING_PAGE, HANDBOOK_PAGES)))
        // On a wide screen the contents stay beside the page; the next pictures show the page alone.
        val close = By.text(app.string("viewer_close")).pkg(PACKAGE)
        if (app.device.hasObject(close)) {
            app.device.findObject(close).click()
            app.device.wait(Until.gone(By.text(PRUNING).pkg(PACKAGE)), SETTLE_MS)
        }
        settle()
        menu("viewer_reading_mode_menu")
        app.find(By.text(app.string("viewer_reading_night"))).click()
        app.device.pressBack()
        showBars()
        settle()
        save("night")
        menu("viewer_reading_mode_menu")
        app.find(By.text(app.string("viewer_reading_original"))).click()
        app.device.pressBack()

        showBars()
        app.find(By.desc(app.string("viewer_search"))).click()
        app.find(By.clazz("android.widget.EditText")).text = SEARCH
        app.find(By.text(SEARCH_COUNT))
        // While typing, a tap on the page leaves the field and hides the keyboard, which covers the lower part.
        app.device.click(app.device.displayWidth / 2, (app.device.displayHeight * ABOVE_KEYBOARD).toInt())
        settle()
        save("search")
    }

    /** Page 3 of the handbook marked up as a reader would (PageMarkup), with annotate mode's bar showing. */
    private fun annotateShot() {
        app.device.pressBack()
        menu("viewer_go_to_page_menu")
        app.find(By.clazz("android.widget.EditText")).text = CHOOSING_PAGE.toString()
        app.find(By.text(app.string("viewer_go")).enabled(true)).click()
        // Selectors change as they are used (`pkg`), so each look makes its own.
        val pageThree = { By.desc(app.string("viewer_page_of", CHOOSING_PAGE, HANDBOOK_PAGES)) }
        app.find(pageThree())
        settle()
        showBars()
        app.find(By.desc(app.string("viewer_annotate"))).click()
        app.find(By.desc(app.string("viewer_annotate_done")))
        settle()
        PageMarkup(app, SETTLE_MS).markUp(app.find(pageThree()).visibleBounds)
        // The page counter beside the scroll bar fades a moment after the last scroll.
        settle()
        settle()
        save("annotate")
        app.find(By.desc(app.string("viewer_annotate_done"))).click()
    }

    /** Pages organized, a form signed and a letter redacted (ToolScenes). */
    private fun toolShots() {
        val scenes = ToolScenes(app, SETTLE_MS)
        app.find(By.text(HANDBOOK)).click()
        app.find(By.desc(app.string("viewer_more_options")))
        settle()
        showBars()
        scenes.choosePages(CHOSEN_PAGES, HANDBOOK_PAGES)
        settle()
        save("organize")
        goHome()

        openFromHome(FORM, 1)
        scenes.sign()
        settle()
        save("sign")
        goHome()

        openFromHome(LETTER, 1)
        menu("ui_tools")
        scenes.redact(NAME)
        settle()
        save("redact")
        goHome()
    }

    private fun goHome() {
        // Back goes back from the jumps made, then leaves the document, whose marks are not saved; home is there once it
        // lists the handbook. Selectors change as they are used (`pkg`), so each check makes its own.
        val home = { By.desc(app.string("home_document_options", HANDBOOK)) }
        val discard = { By.text(app.string("viewer_unsaved_discard")) }
        repeat(BACK_PRESSES) {
            when {
                app.device.wait(Until.hasObject(home().pkg(PACKAGE)), BACK_WAIT_MS) -> Unit
                app.shows(discard()) -> app.find(discard()).click()
                else -> app.device.pressBack()
            }
        }
        app.find(home())
    }

    private fun privacyShot() {
        openSettings()
        // The privacy section from its heading down, scrolled by touch as a user does, so the bar takes its scrolled tone:
        // the heading is dragged to just below the top bar, slowly, and the drag ends where it is.
        repeat(MAX_SWIPES) {
            if (!app.shows(By.text(app.string("settings_privacy")))) {
                app.swipeUp()
                settle()
            }
        }
        settle()
        val heading = app.find(By.text(app.string("settings_privacy"))).visibleBounds
        val top = (app.device.displayHeight * PRIVACY_TOP).toInt()
        app.device.swipe(heading.centerX(), heading.centerY(), heading.centerX(), top, SWIPE_STEPS)
        settle()
        app.find(By.text(app.string("settings_incognito"))).click()
        settle()
        save("privacy")
    }

    private fun openSettings() {
        app.find(By.desc(app.string("home_more_options"))).click()
        app.find(By.text(app.string("home_settings"))).click()
    }

    private fun openFromHome(name: String, pages: Int) {
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(name)
        app.find(By.desc(app.string("viewer_page_of", 1, pages)))
    }

    /** Chooses [item] in the viewer's overflow menu. */
    private fun menu(item: String) {
        if (!app.shows(By.text(app.string(item)))) {
            showBars()
            app.find(By.desc(app.string("viewer_more_options"))).click()
        }
        app.find(By.text(app.string(item))).click()
    }

    /** A tap on the page shows the viewer's bars when reading has hidden them (docs/adr/0013-viewer-bars.md). */
    private fun showBars() {
        val moreOptions = By.desc(app.string("viewer_more_options")).pkg(PACKAGE)
        if (!app.device.hasObject(moreOptions)) {
            app.device.click(app.device.displayWidth / 2, app.device.displayHeight / 2)
            app.device.wait(Until.hasObject(moreOptions), SETTLE_MS)
        }
    }

    /** Lets pages render sharp and animations end before a picture is taken. */
    private fun settle() {
        app.device.waitForIdle()
        Thread.sleep(SETTLE_MS)
    }

    private fun save(name: String) {
        val picture = app.screenshot()
        File(output, "${SHOTS.indexOf(name) + 1}_$name.png").outputStream().use {
            check(picture.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, it)) { "Could not write $name" }
        }
    }

    private companion object {
        const val PACKAGE = "eu.gn33.papricot"
        const val BACK_PRESSES = 10
        const val BACK_WAIT_MS = 1_000L
        const val PRIVACY_TOP = 0.17f
        const val MAX_SWIPES = 3
        const val ABOVE_KEYBOARD = 0.25f
        const val HANDBOOK = "The Apricot Orchard.pdf"
        const val HANDBOOK_PAGES = 7
        const val FIRST_CHAPTER = "1. Choosing a site"
        const val PRUNING = "3. Pruning"
        const val PRUNING_PAGE = 5
        const val CHOOSING_PAGE = 3
        const val FAVORITE = "Northern Ridge trails.pdf"
        const val FORM = "Workshop sign-up.pdf"
        const val LETTER = "Letter to the landlord.pdf"
        const val NAME = "Ana Popescu"
        val CHOSEN_PAGES = listOf(3, 4)
        const val SEARCH = "apricot"
        val SEARCH_COUNT: Pattern = Pattern.compile("\\d+ of \\d+")
        const val SETTLE_MS = 1_500L
        const val PNG_QUALITY = 100

        /** The made-up documents, as `tools/store/make_demo_documents.py` names them, with their page counts. */
        val DOCUMENTS = listOf(
            FORM to 1,
            LETTER to 1,
            "Budget 2027.pdf" to 2,
            "City cycling routes.pdf" to 2,
            "Optics lecture notes.pdf" to 2,
            "Garden plan 2027.pdf" to 2,
            "Bread at home.pdf" to 2,
            FAVORITE to 2,
            HANDBOOK to HANDBOOK_PAGES,
        )

        /** The pictures, in the order of the captions in docs/STORE.md. */
        val SHOTS = listOf("home", "annotate", "organize", "sign", "redact", "search", "night", "privacy")
    }
}

/** Drags the screen's content up by about a third of its height, as a finger does, slowly enough not to fling. */
internal fun InstalledApp.swipeUp() {
    val (width, height) = device.displayWidth to device.displayHeight
    device.swipe(width / 2, (height * SWIPE_FROM).toInt(), width / 2, (height * SWIPE_TO).toInt(), SWIPE_STEPS)
}

private const val SWIPE_FROM = 0.75f
private const val SWIPE_TO = 0.4f
private const val SWIPE_STEPS = 40
