// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.TextFormat
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/**
 * The scripts of every form of the test corpus, run as its fields are filled (docs/adr/0053-form-scripts.md): once with
 * values no field expects, which must neither stop the engine nor keep it busy, and once with values that suit each field.
 * What was filled into the forms that calculate, and what they hold then, goes to the host, where
 * tools/interop/check-scripts.py compares it with what pdf.js calculates from the same values.
 */
@RunWith(AndroidJUnit4::class)
class CorpusFormScriptsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val written = File(checkNotNull(instrumentation.targetContext.getExternalFilesDir(null)), "scripts")
    private var slowest: Pair<Duration, String> = Duration.ZERO to ""

    @Test
    fun everyFormsScriptsRunAsItIsFilled() = runBlocking {
        val root = File(CORPUS_DIR)
        val files = root.walkTopDown().filter { it.extension == "pdf" }.sorted().toList()
        assertWithMessage("The corpus is on the device: run tools/corpus/push.sh").that(files).isNotEmpty()
        written.deleteRecursively()
        check(written.mkdirs()) { "No folder for the results" }
        val engine = RemoteDocumentEngine(instrumentation.targetContext)
        val problems = mutableListOf<String>()
        var forms = 0
        try {
            for (file in files) {
                val path = file.relativeTo(root).path
                try {
                    if (withForm(engine, file) { fillAll(it, path, ::oddValueOf) }) {
                        forms++
                        withForm(engine, file) { session -> record(path, session, fillAll(session, path, ::valueOf)) }
                    }
                } catch (@Suppress("SwallowedException") died: EngineDiedException) {
                    problems += "$path: the engine stopped"
                }
            }
        } finally {
            engine.close()
        }
        handToTheHost()
        Log.i(TAG, "Filled $forms forms; the slowest fill took ${slowest.first}: ${slowest.second}")
        assertThat(problems).isEmpty()
        assertThat(forms).isAtLeast(MIN_FORMS)
        assertWithMessage("The slowest fill, ${slowest.second}").that(slowest.first).isLessThan(MAX_FILL)
    }

    /** Runs [block] on [file] if it is a form; returns whether it is. */
    private suspend fun withForm(engine: RemoteDocumentEngine, file: File, block: suspend (DocumentSession) -> Unit): Boolean {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).use { source ->
            val opened = engine.open(source) as? OpenResult.Opened ?: return@use false
            opened.session.use { session ->
                (session.info.fillableWidgetCount > 0).also { if (it) block(session) }
            }
        }
    }

    /** Fills each field of [session] with [value], in the order of the pages; returns what was filled in and taken. */
    private suspend fun fillAll(session: DocumentSession, path: String, value: (Int, FormWidget) -> String): List<Filled> {
        val filled = mutableListOf<Filled>()
        val started = System.nanoTime()
        val names = HashSet<String>()
        for (page in 0 until minOf(session.info.pageCount, MAX_PAGES)) {
            val index = PageIndex(page)
            val widgets = try {
                session.formWidgets(index)
            } catch (expected: DocumentDamagedException) {
                continue
            }
            for (widget in widgets) {
                if (!widget.isFillable || names.size >= MAX_FIELDS || !names.add(widget.name)) continue
                val edit = editOf(index, widget, value(names.size, widget))
                var result: EditResult? = null
                val took = measureTime { result = editOrNull(session, edit) }
                if (took > slowest.first) slowest = took to "$path, ${widget.name}"
                if (result?.scripts?.stopped == true) Log.w(TAG, "$path: scripts stopped at ${widget.name}")
                if (result?.changedAnything == true && edit is DocumentEdit.FillField) filled += Filled(widget, edit.value)
            }
        }
        if (path in CALCULATING) Log.i(TAG, "$path: ${names.size} fills in ${(System.nanoTime() - started) / NANOS_PER_MS} ms")
        return filled
    }

    private suspend fun editOrNull(session: DocumentSession, edit: DocumentEdit): EditResult? = try {
        session.edit(edit, FormScripts.On())
    } catch (expected: IllegalArgumentException) {
        null
    } catch (expected: DocumentDamagedException) {
        null
    }

    private fun editOf(page: PageIndex, widget: FormWidget, value: String): DocumentEdit.FieldEdit = when (widget.kind) {
        FieldKind.Text -> DocumentEdit.FillField(page, widget.id, if (widget.maxLength > 0) value.take(widget.maxLength) else value)
        FieldKind.ComboBox -> DocumentEdit.FillField(page, widget.id, widget.options.lastOrNull()?.value.orEmpty())
        FieldKind.ListBox -> DocumentEdit.ChooseOptions(page, widget.id, widget.options.take(1).map { it.value })
        else -> DocumentEdit.ToggleField(page, widget.id)
    }

    /** A value that suits [widget], the [count]th filled in: a different number in each, so a sum tells which it added. */
    private fun valueOf(count: Int, widget: FormWidget): String = when (widget.format) {
        TextFormat.Number -> "${count % NUMBERS + 1}.${count % 4 * 25}"
        TextFormat.Date -> DATES[widget.datePattern] ?: "3/15/1980"
        TextFormat.Special -> "202-555-0142"
        TextFormat.Time -> "10:30"
        TextFormat.None -> "${count % NUMBERS + 1}"
    }

    private fun oddValueOf(count: Int, widget: FormWidget): String = ODD[(count + widget.id.value) % ODD.size]

    /** Writes what was [filled] into the form [path], and what its text fields and combo boxes hold then. */
    private suspend fun record(path: String, session: DocumentSession, filled: List<Filled>) {
        if (path !in CALCULATING) return
        val steps = JSONArray(filled.map { JSONObject().put("name", it.widget.name).put("value", it.value) })
        val values = JSONObject()
        for (page in 0 until session.info.pageCount) {
            for (widget in session.formWidgets(PageIndex(page))) if (widget.kind in RECORDED) values.put(widget.name, widget.value)
        }
        File(written, path.substringAfterLast('/').replace(".pdf", ".json"))
            .writeText(JSONObject().put("path", path).put("steps", steps).put("values", values).toString())
    }

    /** Leaves the results where `adb` finds them once the test app is gone. */
    private fun handToTheHost() {
        for (command in listOf("rm -rf $FOR_HOST", "cp -r ${written.absolutePath} $FOR_HOST")) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
                // Reading the output to its end waits for the command to finish.
                val _ = it.readBytes()
            }
        }
        written.deleteRecursively()
    }

    private class Filled(val widget: FormWidget, val value: String)

    private companion object {
        const val TAG = "CorpusFormScripts"
        const val CORPUS_DIR = "/data/local/tmp/papricot-corpus"
        const val FOR_HOST = "/data/local/tmp/papricot-scripts"
        const val MAX_PAGES = 20

        /** More fields than any form of the corpus with scripts has; one without any has thousands. */
        const val MAX_FIELDS = 500
        const val MIN_FORMS = 150
        const val NUMBERS = 90
        const val NANOS_PER_MS = 1_000_000

        /** Far more than a fill takes on the test devices, and little enough for one whose scripts ran away to show. */
        val MAX_FILL = 2.seconds

        /** The forms of the corpus that calculate fields from others. */
        val CALCULATING = setOf("forms/esc-sf1012-travel-voucher.pdf", "forms/doi-ibc-pcs-200-worksheet.pdf")
        val RECORDED = setOf(FieldKind.Text, FieldKind.ComboBox)
        val DATES = mapOf("m/d/yy" to "3/15/80", "m/d/yyyy" to "3/15/1980", "mm/dd/yyyy" to "03/15/1980")

        val ODD = listOf(
            "", "-", ".", "-1e999", "1.2.3", "99999999999999999999999999", "NaN", "()", "\\", "%s%n%d", "\"'; while(1);", "0/0/0",
            "31/31/9999", "\u05E9\u05DC\u05D5\u05DD", "\uD83D\uDE00", " ", "$ 1,234.50", "x".repeat(5_000),
        )
    }
}
