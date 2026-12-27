// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.CompressionLevel
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.HiddenData
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.bytes
import eu.gn33.papricot.core.testing.engine.copyAssetToFile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/**
 * The tools one after the other on a document of each kind (docs/adr/0077-tools-together.md), in every order on the one that has most
 * in it and in many on the others: each works on what the one before left, unsaved edits included, and none undoes what
 * another did.
 */
@RunWith(AndroidJUnit4::class)
class ToolsTogetherTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val folder = File(instrumentation.targetContext.cacheDir, "tools-together").apply { mkdirs() }
    private val engine = RemoteDocumentEngine(instrumentation.targetContext)

    @After
    fun release() {
        engine.close()
        folder.deleteRecursively()
    }

    /** A document as it goes from tool to tool; pages lists which page of the original each one is. */
    private inner class Work(var session: DocumentSession, var password: String?) {
        var pages = List(session.pageCount) { it }
        private var written = 0

        /** Has [write] write the document into a file of its own, and goes on with that. */
        suspend fun rewrite(password: String?, write: suspend (FileDescriptorFile) -> Unit) {
            val file = File(folder, "step-${written++}.pdf")
            writable(file).use { write(it) }
            session.close()
            this.password = password
            session = opened(file, password)
        }

        /** Saves it, which hands the file to the session, and opens it again. */
        suspend fun finish() {
            val file = File(folder, "step-saved.pdf")
            session.save(writable(file))
            session.close()
            session = opened(file, password)
        }
    }

    private enum class Step {
        /** Leaves a square on the first page, unsaved. */
        Edit,

        /** Puts the last page first, unsaved. */
        Organize,

        /** Takes out all that no page shows, unsaved. */
        Clean,
        Compress,
        Protect,
    }

    private fun writable(file: File): FileDescriptorFile {
        val access = RandomAccessFile(file, "rw")
        access.setLength(0)
        return FileDescriptorFile(file.name, access.fd, access)
    }

    private suspend fun result(file: File, password: String?): OpenResult {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return engine.open(FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor), password?.let(::DocumentPassword))
    }

    private suspend fun opened(file: File, password: String?): DocumentSession {
        val result = result(file, password)
        return checkNotNull((result as? OpenResult.Opened)?.session) { "$file: $result" }
    }

    private suspend fun Work.apply(step: Step) {
        when (step) {
            Step.Edit -> session.edit(DocumentEdit.AddAnnotation(PageIndex(0), SQUARE))
            Step.Organize -> {
                if (pages.size > 1) session.edit(DocumentEdit.MovePages(listOf(PageIndex(pages.lastIndex)), before = 0))
                pages = pages.takeLast(1) + pages.dropLast(1)
            }
            Step.Clean -> session.edit(DocumentEdit.RemoveHiddenData(UNSEEN))
            Step.Compress -> rewrite(password) { target ->
                val work = File(folder, "work.pdf")
                writable(work).use { file -> session.startCompressing(file).use { it.write(CompressionLevel.Lossless, target) } }
            }
            Step.Protect -> rewrite(PASSWORD) { target ->
                val protection = Protection.Passwords(DocumentPassword(PASSWORD), DocumentPassword(PASSWORD))
                check(session.protect(protection, target, password?.let(::DocumentPassword))) { "Not the owner" }
            }
        }
    }

    private suspend fun looksOf(session: DocumentSession): List<ByteArray> = List(session.pageCount) { page ->
        val size = session.pageSize(PageIndex(page))
        session.render(RenderRequest.wholePage(PageIndex(page), size, ZOOM)).use { it.bytes() }
    }

    private suspend fun textsOf(session: DocumentSession): List<String> = List(session.pageCount) { session.text(PageIndex(it)) }

    private fun <T> ordersOf(all: List<T>): List<List<T>> =
        if (all.isEmpty()) listOf(emptyList()) else all.flatMap { first -> ordersOf(all - first).map { listOf(first) + it } }

    /**
     * Runs the tools on [asset], in one of [every] orders, and compares with the original without what no page shows (a file pinned to
     * a page takes its pin along); only the page with the square may look different.
     */
    private fun inOrders(asset: String, password: String? = null, every: Int = SOME) = runBlocking<Unit> {
        val file = instrumentation.context.copyAssetToFile(asset, folder)
        val bytes = file.readBytes()
        val (looks, texts) = opened(file, password).use { session ->
            session.edit(DocumentEdit.RemoveHiddenData(UNSEEN))
            looksOf(session) to textsOf(session)
        }
        val orders = ordersOf(Step.entries).filterIndexed { index, _ -> index % every == 0 }
        for (order in orders) {
            val what = "$asset after $order"
            val work = Work(opened(file, password), password)
            try {
                var marked = -1
                for (step in order) {
                    if (step == Step.Edit) marked = work.pages.first()
                    work.apply(step)
                }
                work.finish()
                check(what, work, marked, looks, texts)
                checkClean(what, work.session, order)
            } finally {
                work.session.close()
            }
            val last = File(folder, "step-saved.pdf")
            assertWithMessage("$what, opened without the password").that(result(last, null)).isEqualTo(OpenResult.PasswordRequired)
            folder.listFiles().orEmpty().filter { it != file }.forEach { check(it.delete()) }
        }
        assertThat(file.readBytes()).isEqualTo(bytes)
        Log.i(TAG, "$asset: ${orders.size} orders")
    }

    private suspend fun check(what: String, work: Work, marked: Int, looks: List<ByteArray>, texts: List<String>) {
        val session = work.session
        assertWithMessage("$what, the texts").that(textsOf(session)).isEqualTo(work.pages.map(texts::get))
        val now = looksOf(session)
        for ((place, page) in work.pages.withIndex()) {
            val isSame = now[place].contentEquals(looks[page])
            assertWithMessage("$what, whether page $page looks as before").that(isSame).isEqualTo(page != marked)
        }
        val squares = session.annotations(PageIndex(work.pages.indexOf(marked))).count { it.content.text == SQUARE.text }
        assertWithMessage("$what, the squares").that(squares).isEqualTo(1)
    }

    /**
     * Nothing hidden is left, but an earlier version when edits came last, if that version was clean: written after the cleaning, or
     * found clean by it, with no edits waiting that it would have left behind.
     */
    private suspend fun checkClean(what: String, session: DocumentSession, order: List<Step>) {
        val edits = setOf(Step.Edit, Step.Organize)
        val (before, after) = order.indexOf(Step.Clean).let { order.take(it) to order.drop(it + 1) }
        val isClean = !edits.containsAll(after) || before.lastOrNull() !in edits
        val harmless = if (order.last() in edits && isClean) setOf(HiddenData.EarlierVersions) else emptySet()
        val left = session.hiddenData().filterKeys { it in UNSEEN - harmless }.filterValues { it > 0 }
        assertWithMessage("$what, the hidden data left").that(left).isEmpty()
    }

    @Test
    fun picturesAndFonts() = inOrders("papricot-fixtures/compressing.pdf")

    @Test
    fun hiddenData() = inOrders("papricot-fixtures/hidden.pdf", every = 1)

    @Test
    fun aForm() = inOrders("papricot-fixtures/forms.pdf")

    @Test
    fun annotations() = inOrders("papricot-fixtures/annotations.pdf")

    @Test
    fun aSignedForm() = inOrders("papricot-fixtures/signed-form.pdf")

    @Test
    fun aDocumentWithAPassword() = inOrders(SmokeDocument.PROTECTED_ASSET, SmokeDocument.PASSWORD)

    @Test
    fun aRepairedDocument() = inOrders("papricot-fixtures/smoke-damaged.pdf")

    private companion object {
        const val TAG = "ToolsTogetherTest"
        const val PASSWORD = "one, two"

        /** With so many left out, each tool still comes in every place, and before and after each other one. */
        const val SOME = 5

        const val ZOOM = 0.5f
        const val RED = 0xFF0000

        /** What the tool takes out unless the reader chooses otherwise. */
        val UNSEEN = HiddenData.entries.toSet() - HiddenData.Comments - HiddenData.Links
        val SQUARE = AnnotationContent(AnnotationKind.Square, Rect(20f, 20f, 60f, 60f), color = RED, text = "of the test")
    }
}
