// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.Protection
import eu.gn33.papricot.core.model.DocumentPermission
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.Encryption
import eu.gn33.papricot.core.model.EncryptionMethod
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.testing.engine.DocumentProtectingContract
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/**
 * Gives every encrypted corpus file whose passwords are known new ones and AES-256 (docs/adr/0074-password-protection.md), and
 * `smoke.pdf` each password that has something unusual in it. Each reads as before here; tools/corpus/check-protected.py opens
 * them with both passwords in qpdf, Poppler, PDFium and pdf.js.
 */
@RunWith(AndroidJUnit4::class)
class CorpusProtectionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val written = CorpusForms.results("protected")

    /** How many files only their owner may change. */
    private var refused = 0

    @Test
    fun everyOlderEncryptionBecomesAes256() = runBlocking<Unit> {
        val engine = RemoteDocumentEngine(instrumentation.targetContext)
        val problems = mutableListOf<String>()
        var changed = 0
        try {
            for ((path, file) in CorpusForms.files().filterValues(::isEncrypted)) {
                problems += withDocument(engine, file) { session, password ->
                    changed++
                    try {
                        problemsOf(engine, path, session, password, NEW_PASSWORDS[changed % NEW_PASSWORDS.size])
                    } catch (refused: DocumentDamagedException) {
                        Log.w(TAG, path, refused)
                        listOf("$path: refused")
                    }
                }.orEmpty()
            }
            val smoke = File(instrumentation.targetContext.cacheDir, "to-protect.pdf")
            smoke.outputStream().use { output -> instrumentation.context.assets.open(SmokeDocument.ASSET).use { it.copyTo(output) } }
            for ((index, password) in NEW_PASSWORDS.withIndex()) {
                val path = "$CHARACTERS/$index.pdf"
                problems += checkNotNull(withDocument(engine, smoke) { session, _ -> problemsOf(engine, path, session, null, password) })
            }
            smoke.delete()
        } finally {
            engine.close()
        }
        CorpusForms.handToHost(written, FOR_HOST)
        Log.i(TAG, "Changed ${changed - refused} files, and $refused only their owners may")
        problems.forEach { Log.e(TAG, it) }
        assertThat(problems).isEmpty()
        assertThat(changed - refused).isAtLeast(MIN_FILES)
    }

    /** The trailer, which is never encrypted, says so. */
    private fun isEncrypted(file: File): Boolean = "/Encrypt" in file.readBytes().toString(Charsets.ISO_8859_1)

    /**
     * Runs [block] on [file], opened with the password it is given too; null for one that is damaged, not encrypted after all,
     * or whose password nobody knows.
     */
    private suspend fun <T> withDocument(
        engine: RemoteDocumentEngine,
        file: File,
        block: suspend (session: DocumentSession, password: String?) -> T,
    ): T? {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).use { source ->
            openedWithOneOf(listOf(null) + KNOWN, engine, source)?.let { (session, password) -> session.use { block(it, password) } }
        }
    }

    private suspend fun openedWithOneOf(
        passwords: List<String?>,
        engine: RemoteDocumentEngine,
        source: FileDescriptorSource,
    ): Pair<DocumentSession, String?>? {
        for (password in passwords) {
            val opened = engine.open(source, password?.let(::DocumentPassword))
            if (opened is OpenResult.Opened) return opened.session to password
            if (opened is OpenResult.Failed) return null
        }
        return null
    }

    private suspend fun problemsOf(
        engine: RemoteDocumentEngine,
        path: String,
        session: DocumentSession,
        password: String?,
        new: String,
    ): List<String> {
        val file = File(written, path)
        check(file.parentFile?.run { isDirectory || mkdirs() } == true) { "No folder for $file" }
        val owner = "owner of $new"
        val protection = Protection.Passwords(DocumentPassword(new), DocumentPassword(owner), DENIED)
        val isOwner = (listOf(null) + KNOWN).any { known ->
            RandomAccessFile(file, "rw").use {
                session.protect(protection, FileDescriptorFile(file.name, it.fd, it), known?.let(::DocumentPassword))
            }
        }
        if (!isOwner) {
            // Only the owner may, whose password nobody knows: nothing may be written, and the document must say what it denies.
            val left = file.length()
            check(file.delete()) { "$file stays" }
            refused++
            val isRight = left == 0L && session.info.security.denied.isNotEmpty()
            return listOfNotNull("$path: refused, though it denies nothing or was written".takeUnless { isRight })
        }
        val described = JSONObject().put("before", password ?: "").put("open", new).put("owner", owner)
        File(written, path.removeSuffix(".pdf") + ".json").writeText(described.toString())
        val access = RandomAccessFile(file, "r")
        return FileDescriptorSource(file.name, access.fd, access).use { source ->
            val result = engine.open(source, DocumentPassword(new)) as? OpenResult.Opened ?: return listOf("$path: does not open")
            result.session.use { now ->
                listOfNotNull(
                    "$path: ${now.info.security}".takeUnless { now.info.security == DocumentSecurity(AES_256, DENIED) },
                    "$path: damaged".takeIf { now.info.repaired },
                    "$path: reads differently".takeIf { textOf(now) != textOf(session) },
                )
            }
        }
    }

    private suspend fun textOf(session: DocumentSession): List<String?> = List(minOf(session.pageCount, MAX_PAGES)) { page ->
        try {
            session.text(PageIndex(page))
        } catch (expected: DocumentDamagedException) {
            null
        }
    }

    private companion object {
        const val TAG = "CorpusProtectionTest"

        /** Where tools/corpus/check-protected.py finds the files. */
        const val FOR_HOST = "/data/local/tmp/papricot-protected"

        /** The folder of `smoke.pdf` with each password. */
        const val CHARACTERS = "characters"
        const val MAX_PAGES = 5
        const val MIN_FILES = 30
        val DENIED = setOf(DocumentPermission.Edit, DocumentPermission.Assemble)
        val AES_256 = Encryption(EncryptionMethod.Aes, keyBits = 256)
        val NEW_PASSWORDS = DocumentProtectingContract.PASSWORDS

        /** The passwords of the corpus's files, the owner's where a file has two. */
        val KNOWN = listOf(
            "owner", "owner1", "owner2", "owner3", "master", "\u00E2ge", "5678", "o", "test", "a", "view", "attachment", "wwwww",
            "asdf asdf asdf asdf asdf asdf qwer", "asdfqwer",
        )
    }
}
