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
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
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
import java.io.RandomAccessFile
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/**
 * Every form of the test corpus reset, filled in and flattened (docs/adr/0054-reset-flatten-xfa.md): its pages must look the
 * same before and after flattening, and have no field left. Both files are saved for the host, where
 * tools/corpus/check-flattened.py compares how the other readers draw them.
 */
@RunWith(AndroidJUnit4::class)
class CorpusFlattenFormsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val written = File(checkNotNull(instrumentation.targetContext.getExternalFilesDir(null)), "flattened")
    private var slowest: Pair<Duration, String> = Duration.ZERO to ""

    @Test
    fun everyFormLooksTheSameFlattened() = runBlocking {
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
                    if (withForm(engine, file) { problems += problemsOf(path, it) }) forms++
                } catch (expected: DocumentDamagedException) {
                    Log.i(TAG, "$path is damaged: ${expected.message}")
                } catch (@Suppress("SwallowedException") died: EngineDiedException) {
                    problems += "$path: the engine stopped"
                }
            }
        } finally {
            engine.close()
        }
        handToTheHost()
        Log.i(TAG, "Flattened $forms forms; the slowest edit took ${slowest.first}: ${slowest.second}")
        assertThat(problems).isEmpty()
        assertWithMessage(slowest.second).that(slowest.first).isLessThan(MAX_EDIT)
        assertThat(forms).isAtLeast(MIN_FORMS)
    }

    /** Runs [block] on [file] if it is a form that opens without a password; returns whether it is. */
    private suspend fun withForm(engine: RemoteDocumentEngine, file: File, block: suspend (DocumentSession) -> Unit): Boolean {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).use { source ->
            val opened = engine.open(source) as? OpenResult.Opened ?: return@use false
            opened.session.use { session ->
                (session.info.fillableWidgetCount > 0).also { if (it) block(session) }
            }
        }
    }

    /** Resets, fills in, saves and flattens the form [path], open in [session], and saves it again; returns what went wrong. */
    private suspend fun problemsOf(path: String, session: DocumentSession): List<String> {
        val pages = (0 until minOf(session.info.pageCount, MAX_PAGES)).map(::PageIndex)
        time("$path reset") { session.edit(DocumentEdit.ResetForm) }
        if (session.edit(DocumentEdit.ResetForm).changedAnything) return listOf("$path: a reset form is reset again")
        for (page in pages) fillIn(session, page)
        val filled = pages.filter { session.formWidgets(it).isNotEmpty() }.take(MAX_COMPARED)
        if (filled.isEmpty()) return emptyList()
        save(session, path)
        describe(path, session, filled)
        val looks = filled.map { pixelsOf(session, it) }

        val result = time("$path flattened") { session.edit(DocumentEdit.FlattenForm) }

        val problems = mutableListOf<String>()
        if (!result.state.formFlattened) problems += "$path: not flattened"
        for ((page, look) in filled.zip(looks)) {
            val left = session.formWidgets(page).filter { it.kind != FieldKind.Signature }
            if (left.isNotEmpty()) problems += "$path: page ${page.number} has ${left.size} fields left"
            val share = shareDiffering(look, pixelsOf(session, page))
            if (share > MAX_DIFFERING) problems += "$path: page ${page.number} looks different, %.4f of it".format(share)
        }
        save(session, path.removeSuffix(".pdf") + FLATTENED)
        return problems
    }

    private inline fun <T> time(what: String, block: () -> T): T {
        val (result, took) = measureTimedValue(block)
        if (took > slowest.first) slowest = took to what
        return result
    }

    /** Fills in the first fields of [page], one of each name. */
    private suspend fun fillIn(session: DocumentSession, page: PageIndex) {
        val fields = session.formWidgets(page).filter { it.isFillable }.distinctBy { it.name }.take(MAX_FIELDS)
        for ((index, field) in fields.withIndex()) {
            try {
                session.edit(editOf(page, field, index))
            } catch (expected: IllegalArgumentException) {
                Log.d(TAG, "${field.name} does not take a value: ${expected.message}")
            }
        }
    }

    private fun editOf(page: PageIndex, field: FormWidget, index: Int): DocumentEdit = when (field.kind) {
        FieldKind.Text -> "Text $index".let {
            DocumentEdit.FillField(
                page,
                field.id,
                if (field.maxLength > 0) it.take(field.maxLength) else it
            )
        }
        FieldKind.ComboBox -> DocumentEdit.FillField(page, field.id, field.options.lastOrNull()?.value.orEmpty())
        FieldKind.ListBox -> DocumentEdit.ChooseOptions(page, field.id, field.options.take(1).map { it.value })
        else -> DocumentEdit.ToggleField(page, field.id)
    }

    private suspend fun save(session: DocumentSession, path: String) {
        val file = File(written, path)
        check(file.parentFile?.run { isDirectory || mkdirs() } == true) { "No folder for $path" }
        val access = RandomAccessFile(file, "rw")
        session.save(FileDescriptorFile(file.name, access.fd, access))
    }

    /** Leaves where the fields of the filled form [path] are for the host, by object number, on [pages]. */
    private suspend fun describe(path: String, session: DocumentSession, pages: List<PageIndex>) {
        val described = pages.map { page ->
            val size = session.pageSize(page)
            val fields = session.formWidgets(page).map { field ->
                val area = field.bounds.run { listOf(left, top, right, bottom) }
                JSONObject().put("object", field.id.value).put("area", JSONArray(area.map { it.toDouble() }))
            }
            JSONObject().put("page", page.number).put("width", size.width.toDouble()).put("fields", JSONArray(fields))
        }
        File(written, path.removeSuffix(".pdf") + ".json").writeText(JSONArray(described).toString())
    }

    private suspend fun pixelsOf(session: DocumentSession, page: PageIndex): Look {
        val size = session.pageSize(page)
        val zoom = minOf(1f, MAX_SIDE / maxOf(size.width, size.height))
        return session.render(RenderRequest.wholePage(page, size, zoom)).use { Look(it.width, it.bytes()) }
    }

    /**
     * The share of the channels of two images of one page that one image has and the other has nothing like, there or in the
     * pixels around: a thin line between two pixels may be drawn in either.
     */
    private fun shareDiffering(before: Look, after: Look): Float {
        check(before.width == after.width && before.bytes.size == after.bytes.size) { "Images of one size" }
        val differing = before.bytes.indices.count { !after.hasLike(before, it) || !before.hasLike(after, it) }
        return differing.toFloat() / before.bytes.size
    }

    private class Look(val width: Int, val bytes: ByteArray) {
        private fun at(index: Int): Int = bytes[index].toInt() and BYTE

        /** Whether this has the value of [other] at [index] there, or in a pixel beside it. */
        fun hasLike(other: Look, index: Int): Boolean {
            val wanted = other.at(index)
            if (abs(at(index) - wanted) <= CHANNEL_TOLERANCE) return true
            return AROUND.any { down ->
                AROUND.any { right ->
                    val beside = index + (down * width + right) * CHANNELS
                    beside in bytes.indices && abs(at(beside) - wanted) <= CHANNEL_TOLERANCE
                }
            }
        }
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

    private companion object {
        const val TAG = "CorpusFlattenForms"
        const val CORPUS_DIR = "/data/local/tmp/papricot-corpus"
        const val FOR_HOST = "/data/local/tmp/papricot-flattened"

        /** What the name of a flattened form ends in, beside the filled one's. */
        const val FLATTENED = "-flattened.pdf"
        const val MIN_FORMS = 130
        const val MAX_PAGES = 5
        const val MAX_COMPARED = 3
        const val MAX_FIELDS = 40
        const val MAX_SIDE = 1_000f
        const val BYTE = 0xFF
        const val CHANNELS = 4
        val AROUND = -1..1
        const val CHANNEL_TOLERANCE = 32
        const val MAX_DIFFERING = 0.0001f

        /** Several times what the largest form, of six thousand fields, takes on the test devices. */
        val MAX_EDIT = 5.seconds
    }
}
