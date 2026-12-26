// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.DocumentPermission
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.Encryption
import eu.gn33.papricot.core.model.EncryptionMethod
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile

/**
 * How every [DocumentEngine] protects documents (docs/adr/0074-password-protection.md), checked against `smoke.pdf` and its
 * protected copy ([SmokeDocument]). Subclass it once per engine, like [DocumentSavingContract].
 */
@Suppress("TooManyFunctions")
abstract class DocumentProtectingContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    protected abstract fun smokeSource(): DocumentSource

    protected abstract fun protectedSmokeSource(): DocumentSource

    /** A private directory for the files written; emptied after each test. */
    protected abstract fun scratchDirectory(): File

    /** Runs after each test once its sources are closed. */
    protected open fun verifyAfterTest() = Unit

    private val engine: DocumentEngine by lazy { createEngine() }
    private val closeables = mutableListOf<AutoCloseable>()
    private val files = mutableListOf<File>()

    private fun <T : AutoCloseable> kept(closeable: T): T = closeable.also(closeables::add)

    @After
    fun closeAndVerify() {
        closeables.asReversed().forEach { it.close() }
        files.forEach { it.delete() }
        verifyAfterTest()
    }

    private fun newFile(): File = File.createTempFile("protected-", ".pdf", scratchDirectory()).also(files::add)

    /** Writes the document of [session] with [protection]; null if only its owner may. */
    private suspend fun protect(session: DocumentSession, protection: Protection, owner: String? = null): File? {
        val path = newFile()
        val access = RandomAccessFile(path, "rw")
        val current = owner?.let(::DocumentPassword)
        val written = FileDescriptorFile(path.name, access.fd, access).use { session.protect(protection, it, current) }
        return path.takeIf { written }
    }

    private fun sourceOf(path: File?): DocumentSource {
        val access = RandomAccessFile(checkNotNull(path) { "Only the owner may protect the document" }, "r")
        return kept(FileDescriptorSource(path.name, access.fd, access))
    }

    private suspend fun open(path: File?, password: String? = null): OpenResult {
        val result = engine.open(sourceOf(path), password?.let(::DocumentPassword))
        if (result is OpenResult.Opened) kept(result.session)
        return result
    }

    private suspend fun opened(path: File?, password: String? = null): DocumentSession = (open(path, password) as OpenResult.Opened).session

    private suspend fun smoke(): DocumentSession = kept(engine.openOrFail(kept(smokeSource())))

    @Test
    fun aPasswordToOpenProtectsTheDocument() = runTest {
        val path = protect(smoke(), passwords(OPEN, OPEN))
        assertThat(open(path)).isEqualTo(OpenResult.PasswordRequired)
        assertThat(open(path, "$OPEN ")).isEqualTo(OpenResult.IncorrectPassword)
        val session = opened(path, OPEN)
        assertThat(session.info.security).isEqualTo(DocumentSecurity(AES_256))
        assertThat(session.info.pageCount).isEqualTo(SmokeDocument.PAGE_COUNT)
        assertThat(session.text(PAGE)).isEqualTo(smoke().text(PAGE))
    }

    @Test
    fun theOwnersPasswordAllowsWhatTheOtherDenies() = runTest {
        val denied = setOf(DocumentPermission.Copy, DocumentPermission.Edit, DocumentPermission.Assemble)
        val path = protect(smoke(), passwords(OPEN, OWNER, denied))
        assertThat(opened(path, OPEN).info.security).isEqualTo(DocumentSecurity(AES_256, denied))
        assertThat(opened(path, OWNER).info.security).isEqualTo(DocumentSecurity(AES_256, emptySet(), deniedToOthers = denied))
    }

    @Test
    fun eachPermissionIsDeniedByItself() = runTest {
        val session = smoke()
        for (permission in DocumentPermission.entries) {
            val path = protect(session, passwords(null, OWNER, setOf(permission)))
            assertThat(opened(path).info.security.denied).containsExactly(permission)
        }
    }

    @Test
    fun anyCharacterWorksInAPassword() = runTest {
        val session = smoke()
        for (password in PASSWORDS) {
            val path = protect(session, passwords(password, "owner $password", setOf(DocumentPermission.Print)))
            assertThat(opened(path, password).info.security.denied).containsExactly(DocumentPermission.Print)
        }
    }

    @Test
    fun anAccentWrittenAsACharacterOfItsOwnIsTheSamePassword() = runTest {
        val path = protect(smoke(), passwords("Cafe\u0301", "Cafe\u0301"))
        assertThat(opened(path, "Caf\u00E9").info.security.encryption).isEqualTo(AES_256)
        assertThat(opened(path, "Cafe\u0301").info.security.encryption).isEqualTo(AES_256)
    }

    @Test
    fun theLongestPasswordCountsToItsLastByte() = runTest {
        val longest = "a".repeat(DocumentPassword.MAX_BYTES)
        val path = protect(smoke(), passwords(longest, longest))
        assertThat(open(path, longest.dropLast(1))).isEqualTo(OpenResult.IncorrectPassword)
        assertThat(opened(path, longest).info.pageCount).isEqualTo(SmokeDocument.PAGE_COUNT)
    }

    @Test
    fun onlyTheOwnerChangesTheProtectionOfADocumentThatDeniesSomething() = runTest {
        val path = protect(smoke(), passwords(OPEN, OWNER, setOf(DocumentPermission.Copy)))
        val session = opened(path, OPEN)
        assertThat(protect(session, Protection.None)).isNull()
        assertThat(protect(session, Protection.None, owner = OPEN)).isNull()
        assertThat(protect(session, passwords("other", "other"), owner = "wrong")).isNull()
        // It still reads what it did not read yet, as whoever opened it.
        assertThat(session.text(PageIndex(1))).isEqualTo(smoke().text(PageIndex(1)))

        assertThat(opened(protect(session, Protection.None, owner = OWNER)).info.security).isEqualTo(DocumentSecurity())
        assertThat(protect(session, Protection.None)).isNull()
    }

    @Test
    fun theOwnerOfADocumentThatOpensWithoutAPasswordIsAskedToo() = runTest {
        val session = opened(protect(smoke(), passwords(null, OWNER, setOf(DocumentPermission.Copy))))
        assertThat(protect(session, Protection.None)).isNull()
        val changed = protect(session, passwords("new", "new"), owner = OWNER)
        assertThat(open(changed)).isEqualTo(OpenResult.PasswordRequired)
        assertThat(opened(changed, "new").info.security).isEqualTo(DocumentSecurity(AES_256))
    }

    @Test
    fun thePasswordOfAProtectedDocumentIsRemovedAndChanged() = runTest {
        val password = DocumentPassword(SmokeDocument.PASSWORD)
        val session = kept(engine.openOrFail(kept(protectedSmokeSource()), password))
        val open = opened(protect(session, Protection.None))
        assertThat(open.info.security).isEqualTo(DocumentSecurity())
        assertThat(open.text(PAGE)).isEqualTo(smoke().text(PAGE))

        val changed = protect(session, passwords(OPEN, OPEN))
        assertThat(open(changed, SmokeDocument.PASSWORD)).isEqualTo(OpenResult.IncorrectPassword)
        assertThat(opened(changed, OPEN).info.security.encryption).isEqualTo(AES_256)
    }

    @Test
    fun theSessionGoesOnUnsavedAndUnprotected() = runTest {
        val session = smoke()
        val id = session.edit(DocumentEdit.AddAnnotation(PAGE, SQUARE)).added
        val written = opened(protect(session, passwords(OPEN, OPEN)), OPEN)
        assertThat(written.annotations(PAGE).map { it.id }).containsExactly(id)

        val state = session.editState()
        assertThat(listOf(state.canUndo, state.canRedo, state.hasUnsavedChanges)).containsExactly(true, false, true).inOrder()
        session.undo()
        assertThat(session.annotations(PAGE)).isEmpty()
        session.redo()
        // What it saves next is as open as it was.
        val path = newFile()
        val access = RandomAccessFile(path, "rw")
        session.save(FileDescriptorFile(path.name, access.fd, access))
        val saved = opened(path)
        assertThat(saved.info.security).isEqualTo(DocumentSecurity())
        assertThat(saved.annotations(PAGE)).hasSize(1)
    }

    @Test
    fun aSessionWhoseProtectionWasRemovedInACopySavesProtected() = runTest {
        val password = DocumentPassword(SmokeDocument.PASSWORD)
        val session = kept(engine.openOrFail(kept(protectedSmokeSource()), password))
        assertThat(protect(session, Protection.None)).isNotNull()
        session.edit(DocumentEdit.AddAnnotation(PAGE, SQUARE))
        val path = newFile()
        val access = RandomAccessFile(path, "rw")
        session.save(FileDescriptorFile(path.name, access.fd, access))
        assertThat(open(path)).isEqualTo(OpenResult.PasswordRequired)
        assertThat(opened(path, SmokeDocument.PASSWORD).annotations(PAGE)).hasSize(1)
    }

    companion object {
        private const val OPEN = "open sesame"
        private const val OWNER = "the owner's"
        private val PAGE = PageIndex(0)
        private val AES_256 = Encryption(EncryptionMethod.Aes, keyBits = 256)
        private val SQUARE = AnnotationContent(AnnotationKind.Square, Rect(100f, 100f, 200f, 200f))

        /** Passwords with what means something where a password is written down, and with letters of many scripts. */
        val PASSWORDS: List<String> = listOf(
            "a,b,,c",
            "say \"yes\", \"\"",
            "100% & more = 1 + 1?",
            "%41%zz&encrypt=none",
            "back\\slash {json: 1}",
            " spaces around ",
            "pa\u015Fcal\u0131",
            "\u05E1\u05D9\u05E1\u05DE\u05D4",
            "\u5BC6\u7801",
            "\uD83D\uDD11 key",
        )

        private fun passwords(open: String?, owner: String, denied: Set<DocumentPermission> = emptySet()) =
            Protection.Passwords(open?.let(::DocumentPassword), DocumentPassword(owner), denied)
    }
}
