// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.ScriptButton
import eu.gn33.papricot.core.engine.api.ScriptMessage
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.WidgetId
import eu.gn33.papricot.core.testing.engine.TestPdf
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

/**
 * Forms whose scripts mean harm, filled in the isolated process (docs/adr/0053-form-scripts.md): they never stop the app,
 * and at worst they stop the engine, which starts again for the next document.
 */
@RunWith(AndroidJUnit4::class)
class HostileScriptsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val engine = RemoteDocumentEngine(instrumentation.targetContext)
    private val first = PageIndex(0)

    @After
    fun unbind() = engine.close()

    @Test
    fun scriptsThatRunAwayLeaveTheFormUsableOrOnlyStopTheEngine() = runBlocking {
        for ((name, script) in RUNAWAYS) {
            for (action in listOf("V", "K", "F", "C")) {
                val (outcome, took) = measureTimedValue { outcomeOf(formWith(listOf(script), action)) }
                Log.i(TAG, "$name as $action: $outcome in $took")
                assertWithMessage("$name as $action took $took").that(took).isLessThan(WAIT)
                assertThatTheEngineWorks("$name as $action")
            }
        }
    }

    @Test
    fun aDocumentsOwnScriptThatNeverEndsDoesNotKeepItsFormFromBeingFilled() = runBlocking {
        val source = formWith(listOf("event.value = 'ok';"), "V", documentScript = "while (true) { }")
        assertThat(outcomeOf(source)).isEqualTo("filled")
    }

    @Test
    fun manyScriptsThatNeverEndAreGivenUpOrStopTheEngineInTime() = runBlocking {
        val source = formWith(List(MANY) { "while (true) { }" }, "C")
        val (outcome, took) = measureTimedValue { outcomeOf(source) }
        Log.i(TAG, "$MANY endless calculations: $outcome in $took")
        assertThat(outcome).isAnyOf("filled, scripts stopped", "engine stopped")
        assertThat(took).isLessThan(WAIT)
        assertThatTheEngineWorks("many endless calculations")
    }

    @Test
    fun scriptsThatNeverStopTalkingAreCutShort() = runBlocking {
        withForm(formWith(listOf("for (var i = 0; i < 1000; i++) app.alert('Message ' + i);"), "V")) { session ->
            val messages = session.fill().scripts.messages
            assertThat(messages.map { it.text }).isEqualTo(List(ScriptMessage.MAX_MESSAGES) { "Message $it" })
        }
        withForm(formWith(listOf("var s = 'x'; while (s.length < 100000) s = s + s; app.alert(s);"), "V")) { session ->
            assertThat(session.fill().scripts.messages.single().text).hasLength(ScriptMessage.MAX_TEXT)
        }
        withForm(formWith(listOf("while (app.alert('Again?', 2, 2) == 4) { }"), "V")) { session ->
            var answers = emptyList<ScriptButton>()
            while (session.fill(answers).scripts.question != null) answers = answers + ScriptButton.Yes
            assertThat(answers).hasSize(FormScripts.MAX_QUESTIONS)
            assertThat(session.formWidgets(first).first().value).isEqualTo("x")
        }
    }

    private suspend fun DocumentSession.fill(answers: List<ScriptButton> = emptyList()): EditResult =
        edit(DocumentEdit.FillField(first, WidgetId(FIRST_FIELD), "x"), FormScripts.On(answers))

    /** Fills the first field of [source], draws the page and undoes it, and says how it went. */
    private suspend fun outcomeOf(source: DocumentSource): String = try {
        var outcome = ""
        withForm(source) { session ->
            val result = session.fill()
            session.render(RenderRequest(first, 1f, PixelRegion(0, 0, 100, 100))).close()
            if (result.changedAnything) session.undo()
            outcome = when {
                result.scripts.stopped -> "filled, scripts stopped"
                result.scripts.refused -> "refused"
                else -> "filled"
            }
        }
        outcome
    } catch (@Suppress("SwallowedException") died: EngineDiedException) {
        "engine stopped"
    }

    private suspend fun withForm(source: DocumentSource, block: suspend (DocumentSession) -> Unit) =
        source.use { engine.openOrFail(it).use { session -> block(session) } }

    private suspend fun assertThatTheEngineWorks(after: String) =
        withForm(formWith(listOf("event.value = event.value + '!';"), "V")) { session ->
            assertWithMessage("A filling after $after").that(session.fill().changedAnything).isTrue()
            assertThat(session.formWidgets(first).first().value).isEqualTo("x!")
        }

    /** A page with a text field for each of [scripts], its [action], all calculated; the first is numbered [FIRST_FIELD]. */
    private fun formWith(scripts: List<String>, action: String, documentScript: String? = null): DocumentSource {
        fun literal(script: String) = "(" + script.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)") + ")"
        val fields = scripts.indices.joinToString(" ") { "${FIRST_FIELD + it} 0 R" }
        val names = documentScript?.let { " /Names << /JavaScript << /Names [(own) << /S /JavaScript /JS ${literal(it)} >>] >> >>" }
        val objects = listOf(
            "<< /Type /Catalog /Pages 2 0 R /AcroForm << /Fields [$fields] /CO [$fields] /DA (/Helv 0 Tf 0 g) " +
                "/DR << /Font << /Helv 4 0 R >> >> >>${names.orEmpty()} >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << >> /Annots [$fields] >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
        ) + scripts.mapIndexed { index, script ->
            "<< /Type /Annot /Subtype /Widget /FT /Tx /T (f$index) /F 4 /P 3 0 R /Rect [10 100 190 120] " +
                "/AA << /$action << /S /JavaScript /JS ${literal(script)} >> >> >>"
        }
        val file = File.createTempFile("hostile", ".pdf", instrumentation.targetContext.cacheDir)
        file.writeBytes(TestPdf.of(objects))
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        file.delete()
        return FileDescriptorSource("hostile.pdf", descriptor.fileDescriptor, descriptor)
    }

    private companion object {
        const val TAG = "HostileScripts"
        const val FIRST_FIELD = 5

        /** Enough endless scripts that running them all takes minutes. */
        const val MANY = 3_000

        /** Longer than the engine lets scripts hold a document, with room for a slow device. */
        val WAIT = 25.seconds

        val RUNAWAYS = mapOf(
            "endless loop" to "while (true) { }",
            "endless loop that catches" to "while (true) { try { while (true) { } } catch (e) { } }",
            "deep recursion" to "function f(n) { return f(n + 1) + 1; } f(0);",
            "huge string" to "var s = 'x'; while (true) s = s + s;",
            "huge array" to "var a = []; while (true) a.push(new Array(1000).join('x'));",
            "slow pattern" to "/(a+)+b/.test(new Array(40).join('a'));",
            "value that throws as text" to "event.value = { toString: function() { throw new Error('no'); } };",
            "value that never becomes text" to "event.value = { toString: function() { while (true) { } } };",
            "broken printf" to "util.printf('%'); util.printf('%,', 1); util.printf('%.999999f', 1); util.printf('%s%s%s%d');",
            "long printf" to "util.printf('%.300f', 1e300); util.printf('%099999d', 1);",
            "broken dates" to "util.printd(new Array(5000).join('m'), new Date()); util.scand('', ''); AFDate_FormatEx(null);",
            "calculates itself" to "this.calculateNow();",
            "sets itself" to "for (var i = 0; i < 100000; i++) this.getField('f0').value = 'v' + i;",
            "missing fields" to "this.getField('none').value = 1;",
            "error thrown" to "throw { toString: function() { throw 1; } };",
            "syntax error" to "while (",
            "replaced functions" to "app = null; event = null; this.getField = null; Array.prototype.toString = null; String = null;",
            "clears the form" to "this.resetForm();",
        )
    }
}
