// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.NoteState
import eu.gn33.papricot.core.testing.engine.argbAt
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Every kind of annotation the app writes, in each of its options ([InteropSamples]), and every kind of form field filled in
 * ([InteropForms]), saved by the isolated engine as the
 * app saves, one file each, with MuPDF's own image of its page: tools/interop/check-interop.py checks that Poppler,
 * Ghostscript, PDFium (Chrome) and pdf.js (Firefox) draw each as MuPDF does (docs/adr/0047-interoperability.md).
 */
@RunWith(AndroidJUnit4::class)
class InteropFilesTest {
    private val engine = RemoteDocumentEngine(InstrumentationRegistry.getInstrumentation().targetContext)

    @After
    fun unbind() {
        engine.close()
        handFilesToTheHost()
    }

    @Test
    fun everyKindAndOptionIsSavedInAFileOfItsOwn() = runTest(timeout = 5.minutes) {
        for ((name, edits) in InteropSamples.all) write(name) { session -> edits.forEach { session.edit(it) } }
        // What other programs must read in it.
        File(files, "scripts.txt").writeText(InteropSamples.SCRIPTS.joinToString("\n"))
        for ((name, content) in InteropSamples.pageTexts) File(files, "$name.txt").writeText(content.text)
    }

    /** A note with a reply and a status, which are hidden, and everything flattened into the page. */
    @Test
    fun repliesAndFlattenedAnnotationsAreSavedToo() = runTest {
        write("note-with-replies") { session ->
            session.edit(InteropSamples.add(InteropSamples.note()))
            val note = session.annotations(InteropSamples.PAGE).single().id
            session.edit(InteropSamples.add(InteropSamples.note().copy(text = "A reply", inReplyTo = note)))
            session.edit(InteropSamples.add(InteropSamples.note().copy(text = "", inReplyTo = note, state = NoteState.Accepted)))
        }
        write("flattened") { session ->
            for (name in FLATTENED) InteropSamples.all.getValue(name).forEach { session.edit(it) }
            session.edit(DocumentEdit.FlattenAllAnnotations)
        }
    }

    /** A field of every kind, filled in: its file must show the value in every reader, as they are given nothing to draw. */
    @Test
    fun everyKindOfFieldIsFilledInAFileOfItsOwn() = runTest {
        for ((name, sample) in InteropForms.all) {
            write(name, sample.form) { session ->
                assertWithMessage(name).that(session.edit(sample.edit, FormScripts.On()).changedAnything).isTrue()
            }
        }
    }

    private suspend fun write(
        name: String,
        original: ByteArray = File(
            CORPUS,
            BLANK
        ).readBytes(),
        edit: suspend (DocumentSession) -> Unit
    ) {
        engine.openOrFail(ByteArraySource(name, original)).use { session ->
            edit(session)
            save(session, "$name.pdf")
        }
        // MuPDF's image of the saved file, as the app shows it.
        val saved = File(files, "$name.pdf")
        engine.openOrFail(ByteArraySource(saved.name, saved.readBytes())).use { session ->
            File(files, "$name.png").writeBytes(image(session))
        }
    }

    private suspend fun save(session: DocumentSession, name: String) {
        val target = File(files.apply { mkdirs() }, name)
        val descriptor = ParcelFileDescriptor.open(
            target,
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
        )
        // The session owns the file it saved into, and closes it.
        val _ = session.save(FileDescriptorFile(name, descriptor.fileDescriptor, descriptor))
    }

    /** Page 1 at [DPI], drawn on white paper as the viewer draws pages, as a PNG. */
    private suspend fun image(session: DocumentSession): ByteArray {
        val page = InteropSamples.PAGE
        val request = RenderRequest.wholePage(page, session.pageSize(page), DPI / POINTS_PER_INCH)
        val (width, height, argb) = session.render(request).use { rendered ->
            val pixels = IntArray(rendered.width * rendered.height) { rendered.argbAt(it % rendered.width, it / rendered.width) }
            Triple(rendered.width, rendered.height, pixels)
        }
        val opaque = IntArray(argb.size) { index ->
            val pixel = argb[index]
            val alpha = pixel ushr ALPHA_SHIFT
            listOf(RED_SHIFT, GREEN_SHIFT, 0).fold(OPAQUE shl ALPHA_SHIFT) { color, shift ->
                color or (overWhite(pixel shr shift and OPAQUE, alpha) shl shift)
            }
        }
        val bitmap = Bitmap.createBitmap(opaque, width, height, Bitmap.Config.ARGB_8888)
        try {
            return ByteArrayOutputStream().use { out ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 0, out)) { "The image could not be encoded" }
                out.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    /** A channel's [value], premultiplied by [alpha], drawn on white paper, as the viewer draws pages. */
    private fun overWhite(value: Int, alpha: Int): Int = value + OPAQUE - alpha

    companion object {
        private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

        /** Where tools/interop/check-interop.py finds the files. */
        private const val FOR_HOST = "/data/local/tmp/papricot-interop"
        private const val CORPUS = "/data/local/tmp/papricot-corpus"
        private const val BLANK = "pdfium/about_blank.pdf"

        /** Kinds flattened together into one page. */
        private val FLATTENED = listOf("ink-pen", "mark-highlight", "shape-ellipse-filled", "line-closedarrow", "textbox-latin")

        /** check-interop.py renders at the same resolution. */
        private const val DPI = 150f
        private const val POINTS_PER_INCH = 72f
        private const val ALPHA_SHIFT = 24
        private const val RED_SHIFT = 16
        private const val GREEN_SHIFT = 8
        private const val OPAQUE = 0xFF

        /** Where the files are written, until [handFilesToTheHost]; kept from test to test. */
        private val files get() = File(checkNotNull(instrumentation.targetContext.getExternalFilesDir(null)), "interop")

        @JvmStatic
        @BeforeClass
        fun startWithoutFiles() {
            files.deleteRecursively()
            shell("rm -rf $FOR_HOST")
        }

        /** Copies the files where `adb` reads them once the test app is gone: Gradle uninstalls it after the run. */
        private fun handFilesToTheHost() {
            shell("rm -rf $FOR_HOST")
            shell("cp -r ${files.absolutePath} $FOR_HOST")
        }

        private fun shell(command: String) {
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
                // Reading the output to its end waits for the command to finish.
                val _ = it.readBytes()
            }
        }
    }
}
