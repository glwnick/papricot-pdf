// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.NewDocument
import eu.gn33.papricot.core.model.PageIndex
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * How every [DocumentEngine] makes one document of several (docs/adr/0070-merging.md), checked against `pages.pdf`
 * ([PagesDocument]).
 */
abstract class NewDocumentContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** A new source with the content of `pages.pdf`. */
    protected abstract fun pagesSource(): DocumentSource

    /** Where the files written go. */
    protected abstract fun scratchDirectory(): File

    /** Runs after each test once its sources are closed. */
    protected open fun verifyAfterTest() = Unit

    private val engine: DocumentEngine by lazy { createEngine() }
    private val closeables = mutableListOf<AutoCloseable>()
    private val path: File by lazy { File.createTempFile("new-", ".pdf", scratchDirectory()).also { kept(AutoCloseable { it.delete() }) } }

    private fun <T : AutoCloseable> kept(closeable: T): T = closeable.also(closeables::add)

    @After
    fun closeAndVerify() {
        closeables.asReversed().forEach { it.close() }
        verifyAfterTest()
    }

    private suspend fun open(): DocumentSession = kept(engine.openOrFail(kept(pagesSource())))

    private suspend fun create(mode: String = "rw"): NewDocument {
        val access = kept(RandomAccessFile(path, mode))
        return kept(engine.create(FileDescriptorFile(path.name, access.fd, access)))
    }

    private suspend fun openWritten(): DocumentSession {
        val access = RandomAccessFile(path, "r")
        return kept(engine.openOrFail(kept(FileDescriptorSource(path.name, access.fd, access))))
    }

    @Test
    fun documentsFollowEachOtherUnderTheirNames() = runTest {
        val new = create()
        val first = open()
        first.edit(DocumentEdit.DeletePages(listOf(PageIndex(0), PageIndex(5))))
        val before = shown(first)
        val state = first.editState()
        new.add(first, "Report \u2013 \u05d3\u05d5\u05d7 \ud83d\ude42")
        assertThat(first.editState()).isEqualTo(state)
        // Nothing of a document is needed once it was added.
        first.close()
        val second = open()
        val other = shown(second)
        new.add(second, "pages (1)")
        assertThat(second.editState()).isEqualTo(EditState.Unchanged)
        second.close()
        new.finish()

        val written = openWritten()
        assertThat(written.info.repaired).isFalse()
        assertThat(written.info.version).isNotNull()
        assertThat(written.pageCount).isEqualTo(5 + 7)
        val pages = shown(written)
        assertThat(pages.take(5)).isEqualTo(before)
        val renamed = mapOf("name" to "name 2", "email" to "email 2", "agree" to "agree 2", "address.city" to "address 2.city")
        assertThat(pages.drop(5)).isEqualTo(
            other.map { page ->
                page.linking((0..6).associateWith { it + 5 })
                    .copy(fields = page.fields.map { (name, value, bounds) -> Triple(renamed.getValue(name), value, bounds) })
            },
        )
        assertThat(titles(written.outline())).containsExactly(
            "Report \u2013 \u05d3\u05d5\u05d7 \ud83d\ude42 0", "-Part two", "--Fourth 2", "--Fifth 3", "-Last 4",
            "pages (1) 5", "-First 5", "-Part two", "--Fourth 8", "--Fifth 9", "-Last 11",
        ).inOrder()
        val email = written.formWidgets(PageIndex(6)).single { it.name == "email 2" }
        written.edit(DocumentEdit.FillField(PageIndex(6), email.id, "new@example.org"))
        assertThat(written.formWidgets(PageIndex(0)).single { it.name == "email" }.value).isEqualTo("ann@example.org")
    }

    @Test
    fun aDocumentWithoutATitleKeepsItsOutlineAtTheTop() = runTest {
        val new = create()
        val session = open()
        val outline = titles(session.outline())
        new.add(session)
        new.finish()
        val written = openWritten()
        assertThat(titles(written.outline())).isEqualTo(outline)
        assertThat(shown(written)).isEqualTo(shown(session))
    }

    @Test
    fun aNewDocumentIsMadeOfSomethingAndOnce() = runTest {
        val empty = create()
        assertThrowsSuspending<IllegalStateException> { empty.finish() }
        empty.close()
        val session = open()
        val new = create()
        new.add(session)
        new.finish()
        assertThrowsSuspending<IllegalStateException> { new.add(session) }
        assertThrowsSuspending<IllegalStateException> { new.finish() }
        new.close()
        assertThat(openWritten().pageCount).isEqualTo(session.pageCount)
        val closed = create().also { it.close() }
        assertThrowsSuspending<IllegalStateException> { closed.add(session) }
    }

    @Test
    fun aFileThatCannotBeWrittenIsNotADamagedDocument() = runTest {
        assertThrowsSuspending<IOException> { create(mode = "r") }
        val access = kept(RandomAccessFile(path, "r"))
        val session = open()
        assertThrowsSuspending<IOException> {
            session.extractPages(listOf(PageIndex(0)), FileDescriptorFile(path.name, access.fd, access))
        }
        assertThat(session.pageCount).isEqualTo(7)
    }
}
