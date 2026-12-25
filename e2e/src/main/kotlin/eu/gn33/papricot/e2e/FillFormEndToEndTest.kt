// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import eu.gn33.papricot.core.testing.device.DownloadsTestFile
import eu.gn33.papricot.core.testing.device.SystemPicker
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Real forms of the test corpus (tools/corpus/forms.py), filled in as a reader does it in Fill & Sign mode
 * (docs/adr/0050-fill-mode.md): from the notice the form brings when it opens, a tap on each field or the button to the
 * next one, typing, Save. The files open again with the values, and go to the host, where
 * tools/corpus/check-filled.py checks with `roundtrip.py --filled` that Poppler, Ghostscript, PDFium and pdf.js find the
 * values and draw them.
 */
@RunWith(AndroidJUnit4::class)
class FillFormEndToEndTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = InstalledApp(instrumentation)
    private var file: DownloadsTestFile? = null

    @Before
    fun startFresh() {
        app.clear()
    }

    @After
    fun cleanUp() {
        file?.delete()
        app.clear()
        app.device.pressHome()
    }

    @Test
    fun aFormFilledInAndSavedOpensAgainWithItsValues() {
        val form = W9
        val downloaded = download(form)
        open(form, downloaded)
        for ((name, value) in form.values) {
            field(name).click()
            type(name, value)
        }
        save()
        handToTheHost(form.file, downloaded.bytes(), form.values)

        // Opened again, from the file, each field holds what was typed.
        leave()
        open(form, downloaded)
        for ((name, value) in form.values) {
            field(name).click()
            awaitText(name, value)
        }
    }

    /**
     * A form of two pages whose own order goes up and down the page, filled in from its first field to its last without a
     * tap on the page or a scroll (docs/adr/0052-field-navigation.md).
     */
    @Test
    fun aWholeFormIsFilledInWithOnlyTheNextButton() {
        val form = INTENT_TO_FILE
        val downloaded = download(form)
        open(form, downloaded)
        goThroughAll { name ->
            // The field left holds what was typed: the one gone to is still empty.
            awaitText(name, "")
            type(name, form.values.getValue(name))
        }
        save()
        handToTheHost(form.file, downloaded.bytes(), form.values)

        leave()
        open(form, downloaded)
        goThroughAll { name -> awaitText(name, form.values.getValue(name)) }
    }

    /** Presses Next from the first field of [INTENT_TO_FILE] to past its last, doing [atText] at each text field, by name. */
    private fun goThroughAll(atText: (String) -> Unit) {
        val next = app.string("viewer_fields_next")
        // Whether the keyboard came or went at the last stop, as it does between text fields and others: the button moves with it.
        var moves = true
        var typing = false
        for (stop in INTENT_TO_FILE_STOPS) {
            (if (moves) app.findStill(next) else app.find(By.desc(next))).click()
            // Checkboxes, radio buttons and signature fields are only marked, waiting for a tap.
            if (stop != null) atText(stop) else app.device.wait(Until.gone(openField), TIMEOUT_MS)
            moves = typing != (stop != null)
            typing = stop != null
        }
        app.findStill(next).click()
        app.find(By.desc(app.string("viewer_fields_no_more")))
    }

    /** Leaves the document and starts afresh, so it opens from its first page and not where it was left. */
    private fun leave() {
        app.device.pressBack()
        app.find(By.text(app.string("home_open_pdf")))
        app.clear()
    }

    private fun download(form: Form): DownloadsTestFile {
        val original = File(CORPUS, form.file)
        check(original.canRead()) { "The test corpus is not on the device: run tools/corpus/push.sh" }
        // What a run before left must not pass for this one's.
        shell("rm -f $FOR_HOST/forms/${form.file} $FOR_HOST/forms/${valuesFile(form.file)}")
        return DownloadsTestFile(instrumentation, original).also { file = it }
    }

    /** Opens [downloaded] as the reader picks it, and starts filling it in from the notice. */
    private fun open(form: Form, downloaded: DownloadsTestFile) {
        app.start()
        app.find(By.text(app.string("home_open_pdf"))).click()
        SystemPicker(app.device).pick(downloaded.name)
        app.find(By.desc(app.string("viewer_page_of", 1, form.pages)))
        app.find(By.text(app.string("viewer_form_notice_action"))).click()
        app.find(By.desc(app.string("viewer_fill_done")))
    }

    /** Types [value] in the open field, [name]. */
    private fun type(name: String, value: String) {
        editor().text = value
        awaitText(name, value)
    }

    private fun awaitText(name: String, value: String) {
        check(app.device.wait({ editor().text.orEmpty() == value }, TIMEOUT_MS) == true) { "$name holds ${editor().text}, not $value" }
    }

    /** Leaves the mode and saves the form. */
    private fun save() {
        app.find(By.desc(app.string("viewer_fill_done"))).click()
        app.find(By.desc(app.string("viewer_more_options"))).click()
        app.find(By.text(app.string("viewer_save"))).click()
        awaitSaved()
    }

    /** The field named [name] over the page, as TalkBack names a text field without a label of its own: by the name's end. */
    private fun field(name: String): UiObject2 {
        val kind = app.string("viewer_fill_kind_text")
        return app.find(By.desc(app.string("viewer_fill_described", name.substringAfterLast('.').removeSuffix("[0]"), kind)))
    }

    /** The text field a form field is filled in with: the one with the keyboard's focus. */
    private fun editor(): UiObject2 = app.find(openField)

    private val openField get() = By.focused(true).clazz("android.widget.EditText")

    /** Waits until the save is done: the menu's Save has nothing left to save. */
    private fun awaitSaved() {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (true) {
            app.find(By.desc(app.string("viewer_more_options"))).click()
            // The label is a child of the menu item, which is the one disabled.
            val saved = !app.find(By.text(app.string("viewer_save"))).parent.isEnabled
            app.device.pressBack()
            app.device.wait(Until.gone(By.text(app.string("viewer_save"))), TIMEOUT_MS)
            if (saved) return
            check(System.currentTimeMillis() < deadline) { "The form was not saved" }
            Thread.sleep(POLL_MS)
        }
    }

    /** A form of the corpus, [file], of [pages] pages, with the [values] its text fields are filled in with, by name. */
    private class Form(val file: String, val pages: Int, val values: Map<String, String>)

    private companion object {
        const val CORPUS = "/data/local/tmp/papricot-corpus/forms"
        const val TIMEOUT_MS = 20_000L
        const val POLL_MS = 300L

        /** The name, the address and the first part of the social security number (a comb of three). */
        val W9 = Form(
            "irs-w9-2024.pdf",
            pages = 6,
            linkedMapOf(
                "topmostSubform[0].Page1[0].f1_01[0]" to "Dana Levi",
                "topmostSubform[0].Page1[0].Address_ReadOrder[0].f1_07[0]" to "12 Main Street",
                "topmostSubform[0].Page1[0].f1_11[0]" to "123",
            ),
        )

        const val FIRST_PAGE = "F[0].Page_1[0]."
        const val SECOND_PAGE = "F[0].#subform[1]."

        /** The fields of VA form 21-0966 in the order of its structure (its pages' `/Tabs`): text fields with values, and the rest. */
        val INTENT_TO_FILE_FIELDS: List<List<Pair<String, String>?>> = listOf(
            text("ClaimantsSocialSecurityNumber_FirstThreeNumbers[0]", "123"),
            text("ClaimantsSocialSecurityNumber_SecondTwoNumbers[0]", "45"),
            text("ClaimantsSocialSecurityNumber_LastFourNumbers[0]", "6789"),
            buttons(2),
            text("VA_File_Number[1]", "987654321"),
            buttons(7),
            text("RelationshipToVeteranOther_Specify[0]", "Niece"),
            text("Claimants_DOB_Month[0]", "07"),
            text("Claimants_DOB_Day[0]", "14"),
            text("Claimants_DOB_Year[0]", "1988"),
            text("Claimants_Telephone_Number_FirstThreeNumbers[0]", "202"),
            text("Claimants_Telephone_Number_SecondThreeNumbers[0]", "555"),
            text("Claimants_Telephone_Number_LastFourNumbers[0]", "0142"),
            text("Claimants_International_Phone_Number[0]", "40 21 555 0100"),
            buttons(1),
            text("Claimants_EMAIL_ADDRESS[1]", "dana.levi"),
            text("Claimants_EMAIL_ADDRESS[0]", "example.org"),
            text("Veterans_First_Name[0]", "Ana"),
            text("Veterans_Middle_Initial1[0]", "M"),
            text("Veterans_Last_Name[0]", "Levi"),
            text("Veterans_Social_SecurityNumber_FirstThreeNumbers[0]", "321"),
            text("Veterans_Social_SecurityNumber_SecondTwoNumbers[0]", "54"),
            text("VeteransSocialSecurityNumber_LastFourNumbers[0]", "9876"),
            buttons(2),
            text("VA_File_Number[0]", "123456789"),
            text("DOBmonth[0]", "02"),
            text("DOBday[0]", "28"),
            text("DOByear[0]", "1956"),
            text("Veterans_Service_Number[0]", "246813579"),
            text("TelephoneNumber_FirstThreeNumbers[0]", "303"),
            text("TelephoneNumber_SecondThreeNumbers[0]", "556"),
            text("TelephoneNumber_LastFourNumbers[0]", "0143"),
            text("International_Phone_Number[0]", "40 21 555 0101"),
            buttons(1),
            text("EMAIL_ADDRESS[1]", "ana.levi"),
            text("EMAIL_ADDRESS[0]", "example.net"),
            text("ClaimantsFirstName[0]", "Dana"),
            text("ClaimantsMiddleInitial1[0]", "R"),
            text("ClaimantsLastName[0]", "Stone"),
            text("Address_Of_Parent_1[1]", "12 Main Street"),
            text("Address_Of_Parent_1[0]", "34 Oak Avenue"),
            buttons(3),
            // The signature field, which waits for a tap as a button does (docs/adr/0058-placing-signatures.md).
            buttons(1),
            text("DATE_SIGNED_Month[0]", "12", SECOND_PAGE),
            text("DATE_SIGNED_Day[0]", "22", SECOND_PAGE),
            text("DATE_SIGNED_Year[0]", "2026", SECOND_PAGE),
            text("NAME_OF_ATTORNEY_AGENT_OR_VETERANS_SERVICE_ORGANIZATION_VSO[0]", "Lee Park", SECOND_PAGE),
        )

        /** Where Next stops: the name of a text field, or null for any other. */
        val INTENT_TO_FILE_STOPS: List<String?> = INTENT_TO_FILE_FIELDS.flatten().map { it?.first }
        val INTENT_TO_FILE = Form("va-21-0966.pdf", pages = 2, INTENT_TO_FILE_FIELDS.flatten().filterNotNull().toMap())

        fun text(name: String, value: String, page: String = FIRST_PAGE) = listOf(page + name to value)

        fun buttons(count: Int) = List<Pair<String, String>?>(count) { null }
    }
}

/** Leaves a saved form ([name], [bytes]) and the [values] it must hold where `adb` finds them once the test app is gone. */
private fun handToTheHost(name: String, bytes: ByteArray, values: Map<String, String>) {
    val folder = File(checkNotNull(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null)), "filled")
    folder.deleteRecursively()
    check(folder.mkdirs()) { "No folder for the filled form" }
    val form = File(folder, name)
    val expected = File(folder, valuesFile(name))
    form.writeBytes(bytes)
    expected.writeText(JSONObject(values).toString())
    shell("mkdir -p $FOR_HOST/forms")
    shell("cp ${form.absolutePath} ${expected.absolutePath} $FOR_HOST/forms")
    folder.deleteRecursively()
}

/** The values the form [name] must hold, beside it on the host. */
private fun valuesFile(name: String) = name.removeSuffix(".pdf") + ".json"

private fun shell(command: String) {
    val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
    ParcelFileDescriptor.AutoCloseInputStream(output).use {
        // Reading the output to its end waits for the command to finish.
        val _ = it.readBytes()
    }
}

/** Where tools/corpus/check-filled.py finds the filled forms, by their path in the corpus. */
private const val FOR_HOST = "/data/local/tmp/papricot-filled"
