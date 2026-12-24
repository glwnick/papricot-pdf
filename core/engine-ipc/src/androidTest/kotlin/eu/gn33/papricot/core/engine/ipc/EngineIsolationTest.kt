// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.system.OsConstants
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.testing.engine.SmokeDocument
import eu.gn33.papricot.core.testing.engine.StressDocuments
import eu.gn33.papricot.core.testing.engine.argbAt
import eu.gn33.papricot.core.testing.engine.assertColorNear
import eu.gn33.papricot.core.testing.engine.assertThrowsSuspending
import eu.gn33.papricot.core.testing.engine.copyAssetToFile
import eu.gn33.papricot.core.testing.engine.leadingBytesOf
import eu.gn33.papricot.core.testing.engine.openOrFail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/** The security and resilience properties that are the reason the engine runs in its own process. */
@RunWith(AndroidJUnit4::class)
class EngineIsolationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val engine = RemoteDocumentEngine(instrumentation.targetContext)
    private val sources = mutableListOf<DocumentSource>()

    @After
    fun tearDown() {
        engine.close()
        sources.forEach { it.close() }
    }

    @Test
    fun engineRunsIsolatedUnderAnotherUid() = runTest {
        val info = engine.describeEngineProcess()
        assertThat(info.isolated).isTrue()
        assertThat(info.pid).isNotEqualTo(Process.myPid())
        assertThat(info.uid).isNotEqualTo(Process.myUid())
        assertThat(Process.isIsolated()).isFalse()
    }

    @Test
    fun mupdfIsLoadedOnlyInTheEngineProcess() = runTest {
        engine.openOrFail(smoke()).use { it.text(PageIndex(0)) }
        assertThat(engine.describeEngineProcess().engineLoaded).isTrue()
        val apks = EngineProtocol.apkPaths(instrumentation.targetContext.applicationInfo)
        assertThat(NativeLibraryProbe.isLoaded(EngineProtocol.MUPDF_LIBRARY, apks)).isFalse()
    }

    @Test
    fun engineCrashFailsOpenSessionsAndTheNextOpenStartsAFreshEngine() = runTest {
        val before = engine.openOrFail(smoke())
        val crashedPid = engine.describeEngineProcess().pid

        engine.crashEngineForTesting()

        assertThrowsSuspending<EngineDiedException> { before.text(PageIndex(0)) }
        before.close()

        val started = SystemClock.elapsedRealtime()
        engine.openOrFail(smoke()).use { after ->
            Log.i(TAG, "Engine restarted after a crash in ${SystemClock.elapsedRealtime() - started} ms")
            assertThat(after.text(PageIndex(0)).trim()).isEqualTo(SmokeDocument.PAGE_1_TEXT)
            after.render(RenderRequest(PageIndex(0), 1f, PixelRegion(300, 240, 1, 1))).use { pixel ->
                assertColorNear(pixel.argbAt(0, 0), SmokeDocument.GREEN)
            }
        }
        assertThat(engine.describeEngineProcess().pid).isNotEqualTo(crashedPid)
    }

    /**
     * SELinux decides which file descriptors the isolated engine may receive; a file with a label it may not read
     * (here a shell file in /data/local/tmp, in real use some other apps' shared files) makes binder refuse the
     * transfer with the same exception as a dead process. The engine is alive, so the file must be copied instead.
     */
    @Test
    fun fileTheEngineMayNotReceiveIsCopiedInstead() = runTest {
        withShellFile { path ->
            val pidBefore = engine.describeEngineProcess().pid
            shellFileSource(path).use { source ->
                engine.openOrFail(source).use { session ->
                    assertThat(session.info.pageCount).isEqualTo(SmokeDocument.PAGE_COUNT)
                    assertThat(session.text(PageIndex(0)).trim()).isEqualTo(SmokeDocument.PAGE_1_TEXT)
                }
            }
            assertThat(engine.describeEngineProcess().pid).isEqualTo(pidBefore)
        }
    }

    /**
     * The same file right after a crash, as when the reader opens another document after the last one stopped the
     * engine: the refused transfer meets an engine that is still starting, and the file must open all the same.
     */
    @Test
    fun fileTheEngineMayNotReceiveOpensRightAfterACrash() = runTest {
        withShellFile { path ->
            repeat(CRASH_ROUNDS) { round ->
                engine.crashEngineForTesting()
                shellFileSource(path).use { source ->
                    val result = engine.open(source)
                    check(result is OpenResult.Opened) { "Round ${round + 1}: expected the file to open right after a crash, got $result" }
                    result.session.close()
                }
            }
        }
    }

    /** Runs [block] with a copy of smoke.pdf at a path labelled as a shell file, which the engine may not receive. */
    private suspend fun withShellFile(block: suspend (path: String) -> Unit) {
        // executeShellCommand runs no shell (no quoting or redirection), so the file is staged where the shell can read it.
        val stagingDir = checkNotNull(instrumentation.targetContext.externalCacheDir)
        val staged = instrumentation.context.copyAssetToFile(SmokeDocument.ASSET, stagingDir)
        val path = "/data/local/tmp/papricot-isolation-smoke.pdf"
        shell("cp ${staged.absolutePath} $path")
        shell("chmod 644 $path")
        staged.delete()
        try {
            block(path)
        } finally {
            shell("rm -f $path")
        }
    }

    private fun shellFileSource(path: String): FileDescriptorSource {
        val descriptor = ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource("shell-file.pdf", descriptor.fileDescriptor, descriptor)
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            // Reading the output to its end waits for the command to finish.
            val _ = it.readBytes()
        }
    }

    @Test
    fun engineSurvivesRepeatedCrashes() = runTest {
        repeat(3) {
            engine.openOrFail(smoke()).use { session -> assertThat(session.info.pageCount).isEqualTo(SmokeDocument.PAGE_COUNT) }
            engine.crashEngineForTesting()
        }
        engine.openOrFail(smoke()).use { session -> assertThat(session.info.pageCount).isEqualTo(SmokeDocument.PAGE_COUNT) }
    }

    /**
     * What a user does after "The PDF engine stopped": tap "Try again" at once. The open must start a new engine even
     * if the death notice for the old one has not arrived yet.
     */
    @Test
    fun openRightAfterACrashStartsANewEngine() = runTest {
        repeat(CRASH_ROUNDS) { round ->
            engine.crashEngineForTesting()
            val result = engine.open(smoke())
            check(result is OpenResult.Opened) { "Round ${round + 1}: expected smoke.pdf to open right after a crash, got $result" }
            result.session.close()
        }
    }

    /**
     * The engine killed while it writes a save (docs/adr/0036-saving.md): the save fails as the engine's death, the
     * document it was saving is untouched, and the next open starts a fresh engine. The document has bytes before its
     * header, so MuPDF writes all of its 5,000 pages anew, about 0.2 s, and the kill takes effect at once, so it comes
     * mid-write.
     */
    @Test
    fun engineKilledWhileSavingFailsTheSaveAndLeavesTheDocumentAsItWas() = runTest {
        val directory = File(instrumentation.targetContext.cacheDir, "killed-while-saving").apply { mkdirs() }
        try {
            val written = File(directory, "written.pdf")
            StressDocuments.text(written, KILLED_SAVE_PAGES)
            val original = File(directory, "original.pdf")
            original.writeBytes(leadingBytesOf(written.readBytes()))
            written.delete()
            val before = original.readBytes()
            val session = engine.openOrFail(readOnly(original))
            assertThat(session.info.savedInFull).isTrue()
            session.edit(DocumentEdit.AddAnnotation(PageIndex(0), SQUARE))

            val saved = File(directory, "saved.pdf")
            val access = RandomAccessFile(saved, "rw")
            FileDescriptorFile(saved.name, access.fd, access).use { target ->
                val saving = async(Dispatchers.IO) { runCatching { session.save(target) } }
                // runTest's clock is virtual, so the real wait for the first written bytes runs on Dispatchers.IO.
                withContext(Dispatchers.IO) {
                    val deadline = SystemClock.elapsedRealtime() + WRITE_START_TIMEOUT_MS
                    while (saved.length() == 0L) {
                        check(SystemClock.elapsedRealtime() < deadline) { "The engine wrote nothing" }
                        Thread.sleep(1)
                    }
                }
                engine.crashEngineForTesting(OsConstants.SIGKILL)
                assertThat(saving.await().exceptionOrNull()).isInstanceOf(EngineDiedException::class.java)
            }
            session.close()
            assertThat(original.readBytes()).isEqualTo(before)
            engine.openOrFail(readOnly(original)).use { again ->
                assertThat(again.info.pageCount).isEqualTo(KILLED_SAVE_PAGES)
                assertThat(again.annotations(PageIndex(0))).isEmpty()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun readOnly(file: File): DocumentSource {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).also(sources::add)
    }

    private fun smoke(): DocumentSource {
        val file = instrumentation.context.copyAssetToFile(SmokeDocument.ASSET, instrumentation.targetContext.cacheDir)
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return FileDescriptorSource(file.name, descriptor.fileDescriptor, descriptor).also(sources::add)
    }

    private companion object {
        const val TAG = "EngineIsolationTest"
        const val CRASH_ROUNDS = 30
        const val KILLED_SAVE_PAGES = 5_000
        const val WRITE_START_TIMEOUT_MS = 30_000L
        val SQUARE = AnnotationContent(kind = AnnotationKind.Square, bounds = Rect(56f, 56f, 156f, 156f), color = 0xFF0000)
    }
}
