// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.FieldKind
import eu.gn33.papricot.core.model.FormWidget
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.bytes
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.GZIPOutputStream

/**
 * Every field of every form of the test corpus filled in with a value its kind takes, and the form saved as the app saves
 * it (docs/adr/0055-saving-filled-forms.md): the saved file must hold what the form showed before the save. It goes to the
 * host with MuPDF's images of its pages, before and after, where tools/corpus/check-filled.py checks that the other readers
 * read and draw the same values.
 */
@RunWith(AndroidJUnit4::class)
class CorpusFormsTest {
    private val written = CorpusForms.results("forms")

    /** For work on some forms, the argument `forms`: only those whose path in the corpus it matches, a regular expression. */
    private val only = InstrumentationRegistry.getArguments().getString("forms")?.let(::Regex)

    /** How many fields of each kind took a value. */
    private val filledOfKind = mutableMapOf<FieldKind, Int>()

    @Test
    fun everyFieldOfEveryFormIsSavedAsItWasFilledIn() = runBlocking {
        val engine = RemoteDocumentEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        val problems = mutableListOf<String>()
        var forms = 0
        try {
            for ((path, file) in CorpusForms.files().filterKeys { only == null || only.containsMatchIn(it) }) {
                try {
                    if (CorpusForms.withForm(engine, file) { problems += problemsOf(engine, path, it) }) forms++
                } catch (expected: DocumentDamagedException) {
                    Log.i(TAG, "$path is damaged: ${expected.message}")
                } catch (@Suppress("SwallowedException") died: EngineDiedException) {
                    problems += "$path: the engine stopped"
                }
            }
        } finally {
            engine.close()
        }
        CorpusForms.handToHost(written, FOR_HOST)
        Log.i(TAG, "Filled $forms forms: $filledOfKind")
        assertThat(problems).isEmpty()
        if (only != null) return@runBlocking
        assertThat(forms).isAtLeast(MIN_FORMS)
        assertThat(filledOfKind.keys).isEqualTo(FieldKind.entries.toSet() - FieldKind.PushButton - FieldKind.Signature)
    }

    /** Fills in and saves the form [path], open in [session], for the host; returns what went wrong. */
    private suspend fun problemsOf(engine: RemoteDocumentEngine, path: String, session: DocumentSession): List<String> {
        val started = System.nanoTime()
        val original = LinkedHashMap<PageIndex, List<FormWidget>>()
        for (page in (0 until session.info.pageCount).map(::PageIndex)) {
            widgetsOf(session, page).takeIf { it.isNotEmpty() }?.let { original[page] = it }
        }
        original.keys.forEach { draw(session, it, imageOf(path, it, "before")) }
        val filled = HashSet<String>()
        for ((page, widgets) in original) fillIn(session, page, widgets, filled)
        if (filled.isEmpty()) return emptyList()

        val shown = original.keys.associateWith { session.formWidgets(it) }
        val file = File(written, path)
        CorpusForms.save(session, file)
        var saved = emptyMap<PageIndex, List<FormWidget>>()
        CorpusForms.withForm(engine, file) { reopened ->
            saved = original.keys.associateWith { reopened.formWidgets(it) }
            original.keys.forEach { draw(reopened, it, imageOf(path, it, "after")) }
        }
        describe(path, original, shown, filled)
        val took = (System.nanoTime() - started) / NANOS_PER_MS
        Log.i(TAG, "$path: ${filled.size} fields on ${original.size} pages in $took ms")
        return original.keys.filter { heldIn(saved[it]) != heldIn(shown[it]) }.map { "$path: page ${it.number} was not saved as filled in" }
    }

    /** What the fields of a page hold, by the number of the widget. */
    private fun heldIn(widgets: List<FormWidget>?) = widgets.orEmpty().associate { it.id to Triple(it.value, it.chosen, it.isOn) }

    private suspend fun widgetsOf(session: DocumentSession, page: PageIndex): List<FormWidget> = try {
        session.formWidgets(page)
    } catch (expected: DocumentDamagedException) {
        Log.i(TAG, "Page ${page.number} is damaged: ${expected.message}")
        emptyList()
    }

    /** Fills in the fields of [widgets], on [page], that are not yet among the names [filled], and adds them to it. */
    private suspend fun fillIn(session: DocumentSession, page: PageIndex, widgets: List<FormWidget>, filled: MutableSet<String>) {
        for (widget in widgets.filter { it.isFillable && it.name !in filled }) {
            val edit = CorpusForms.editOf(page, widget, filled.size)
            if (edit != null && takes(session, edit)) {
                filled += widget.name
                filledOfKind.merge(widget.kind, 1, Int::plus)
            }
        }
    }

    private suspend fun takes(session: DocumentSession, edit: DocumentEdit.FieldEdit): Boolean = try {
        session.edit(edit, FormScripts.On()).changedAnything
    } catch (expected: IllegalArgumentException) {
        Log.d(TAG, "A field does not take its value: ${expected.message}")
        false
    }

    /** Leaves what the fields of the form [path] hold for the host, page by page: before ([original]) and after ([shown]). */
    private fun describe(
        path: String,
        original: Map<PageIndex, List<FormWidget>>,
        shown: Map<PageIndex, List<FormWidget>>,
        filled: Set<String>,
    ) {
        val pages = shown.map { (page, widgets) ->
            val before = original.getValue(page).associateBy { it.id }
            val fields = widgets.map { widget ->
                val area = widget.bounds.run { listOf(left, top, right, bottom) }.map { it.toDouble() }
                JSONObject()
                    .put("object", widget.id.value).put("name", widget.name).put("kind", widget.kind.name)
                    .put("value", held(widget)).put("before", before[widget.id]?.let(::held) ?: "")
                    .put("shown", JSONArray(widget.options.filter { it.value in widget.chosen }.map { it.shown }))
                    .put("on", widget.onState ?: JSONObject.NULL)
                    .put("area", JSONArray(area)).put("filled", widget.name in filled)
            }
            JSONObject().put("page", page.number).put("fields", JSONArray(fields))
        }
        File(written, path.removeSuffix(".pdf") + ".json").writeText(JSONObject().put("pages", JSONArray(pages)).toString())
    }

    /** What the field of [widget] holds: a text, or for a list box the values chosen. */
    private fun held(widget: FormWidget): Any = if (widget.kind == FieldKind.ListBox) JSONArray(widget.chosen) else widget.value

    private fun imageOf(path: String, page: PageIndex, which: String): File {
        val file = File(written, "${path.removeSuffix(".pdf")}-$which-${page.number}.pgm.gz")
        check(file.parentFile?.run { isDirectory || mkdirs() } == true) { "No folder for $path" }
        return file
    }

    /** Draws [page] on white paper at the resolution of the host's images into [file], in gray, as a compressed PGM. */
    private suspend fun draw(session: DocumentSession, page: PageIndex, file: File) {
        val request = RenderRequest.wholePage(page, session.pageSize(page), DPI / POINTS_PER_INCH)
        session.render(request).use { image ->
            val rgba = image.bytes()
            val gray = ByteArray(image.width * image.height) { index ->
                val at = index * CHANNELS
                val color = (rgba[at].toInt() and BYTE) * RED_SHARE + (rgba[at + 1].toInt() and BYTE) * GREEN_SHARE +
                    (rgba[at + 2].toInt() and BYTE) * BLUE_SHARE
                // Premultiplied colors over white, turned gray as Pillow does.
                (color / SHARES + BYTE - (rgba[at + 3].toInt() and BYTE)).coerceAtMost(BYTE).toByte()
            }
            GZIPOutputStream(file.outputStream()).use { out ->
                out.write("P5\n${image.width} ${image.height}\n$BYTE\n".toByteArray())
                out.write(gray)
            }
        }
    }

    private companion object {
        const val TAG = "CorpusForms"
        const val FOR_HOST = "/data/local/tmp/papricot-filled-corpus"
        const val MIN_FORMS = 150
        const val NANOS_PER_MS = 1_000_000

        /** check-filled.py renders at the same resolution. */
        const val DPI = 100f
        const val POINTS_PER_INCH = 72f
        const val CHANNELS = 4
        const val BYTE = 0xFF
        const val RED_SHARE = 299
        const val GREEN_SHARE = 587
        const val BLUE_SHARE = 114
        const val SHARES = 1_000
    }
}
