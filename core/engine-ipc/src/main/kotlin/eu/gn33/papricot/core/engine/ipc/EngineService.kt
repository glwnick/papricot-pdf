// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.app.ActivityManager
import android.app.Service
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SharedMemory
import android.os.Trace
import android.system.Os
import android.util.Log
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenFailure
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.mupdf.MuPdfDocumentEngine
import eu.gn33.papricot.core.engine.mupdf.MuPdfFontReader
import eu.gn33.papricot.core.engine.mupdf.MuPdfSession
import eu.gn33.papricot.core.fonts.BundledFonts
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.DocumentPermission
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch

/**
 * Hosts MuPDF in the isolated `:engine` process. Binder threads block while the engine works, which is what they are for.
 * The app talks to it only through [RemoteDocumentEngine].
 */
class EngineService : Service() {
    private val engine = MuPdfDocumentEngine(
        scriptLimit = ScriptWatchdog::watched,
        bundledFonts = { font, bold, italic -> BundledFonts(assets).read(font, bold, italic) },
    )
    private val fonts = MuPdfFontReader()

    private val binder = object : IEngineService.Stub() {
        override fun openFile(document: ParcelFileDescriptor, password: String?): OpenReply =
            open(FileDescriptorSource("document", document.fileDescriptor, document), password)

        override fun openMemory(document: SharedMemory, password: String?): OpenReply = open(SharedMemorySource(document), password)

        override fun create(target: ParcelFileDescriptor): CreateReply {
            load()
            val reply = CreateReply()
            val file = FileDescriptorFile("new", target.fileDescriptor, target)
            reply.error = EngineCalls().run { reply.document = EngineNewDocumentBinder(engine.create(file), file) }
            if (reply.document == null) target.close()
            return reply
        }

        override fun readFont(file: ParcelFileDescriptor?, memory: SharedMemory?, target: ParcelFileDescriptor): FontReply {
            load()
            return FontCalls.answer(fonts, file, memory, target)
        }

        override fun describeProcess(): EngineProcessInfo = EngineProcessInfo().apply {
            pid = Process.myPid()
            uid = Process.myUid()
            isolated = Process.isIsolated()
            engineLoaded = NativeLibraryProbe.isLoaded(EngineProtocol.MUPDF_LIBRARY, EngineProtocol.apkPaths(applicationInfo))
        }

        override fun crashForTesting(signal: Int) {
            if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) throw SecurityException("Only in debuggable builds")
            Os.kill(Process.myPid(), signal)
            // Never answer: the caller must see the process die, not a reply that races the crash.
            CountDownLatch(1).await()
        }
    }

    override fun onBind(intent: Intent): IBinder = binder

    /**
     * MuPDF's store is only a cache: in the background it is emptied, and under pressure halved, so the engine does
     * not hold memory the system asks for while the reader is elsewhere. What is on screen keeps what it uses.
     * Android 14 stopped sending the levels of a running app, which earlier versions still send.
     */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when {
            level >= TRIM_MEMORY_BACKGROUND -> MuPdfDocumentEngine.trimStore(everything = true)
            level >= TRIM_MEMORY_RUNNING_LOW -> MuPdfDocumentEngine.trimStore(everything = false)
        }
    }

    /**
     * What MuPDF may keep for reuse: a share of the memory class Android gives an app on this device, like the app's
     * page images (`PLAN.md` section 7), rather than MuPDF's fixed 256 MB, which made the engine hold over 300 MB after
     * a long scan on the Android 9 emulator, a phone with 2 GB of memory (ADR 0033).
     */
    private fun storeBytes(): Long =
        getSystemService(ActivityManager::class.java).memoryClass.toLong() * BYTES_PER_MB * STORE_PERCENT / PERCENT

    private fun load() {
        Trace.beginSection(TRACE_LOAD)
        try {
            MuPdfDocumentEngine.loadNativeLibrary(storeBytes())
        } finally {
            Trace.endSection()
        }
    }

    private fun open(source: DocumentSource, password: String?): OpenReply {
        load()
        Trace.beginSection(TRACE_OPEN)
        try {
            return reply(source, password)
        } finally {
            Trace.endSection()
        }
    }

    private fun reply(source: DocumentSource, password: String?): OpenReply {
        val result = try {
            runBlocking { engine.open(source, password?.let(::DocumentPassword)) }
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            // Exceptions other than a few cannot cross binder; an engine bug while parsing means the file is unreadable.
            Log.w(TAG, "Unexpected engine failure while opening", e)
            OpenResult.Failed(OpenFailure.Unreadable)
        }
        val reply = OpenReply()
        when (result) {
            is OpenResult.Opened -> {
                val session = result.session as MuPdfSession
                reply.status = EngineProtocol.OPENED
                reply.session = EngineSessionBinder(session, source)
                reply.pageCount = session.info.pageCount
                reply.repaired = session.info.repaired
                reply.metadata = MetadataReplies.encode(session.info.metadata)
                session.info.version?.let {
                    reply.versionMajor = it.major
                    reply.versionMinor = it.minor
                }
                with(session.info.security) {
                    encryption?.let {
                        reply.encryptionMethod = it.method.ordinal
                        reply.encryptionKeyBits = it.keyBits ?: -1
                    }
                    reply.deniedPermissions = bitsOf(denied)
                    reply.deniedToOthers = bitsOf(deniedToOthers)
                }
                reply.takeForm(session.info)
            }
            else -> {
                source.close()
                reply.status = when (result) {
                    OpenResult.PasswordRequired -> EngineProtocol.PASSWORD_REQUIRED
                    OpenResult.IncorrectPassword -> EngineProtocol.INCORRECT_PASSWORD
                    is OpenResult.Failed ->
                        if (result.reason == OpenFailure.ReadError) EngineProtocol.READ_ERROR else EngineProtocol.UNREADABLE
                    is OpenResult.Opened -> error("handled above")
                }
            }
        }
        return reply
    }

    /** Says what form and signatures the document of [info] has. */
    private fun OpenReply.takeForm(info: DocumentInfo) {
        signatureCount = info.signatureCount
        fillableWidgetCount = info.fillableWidgetCount
        signableWidgetCount = info.signableWidgetCount
        signedCount = info.signedCount
        certification = info.certification?.ordinal ?: -1
        xfa = info.xfa.ordinal
        savedInFull = info.savedInFull
    }

    private companion object {
        const val TAG = "PapricotEngine"
        const val BYTES_PER_MB = 1024L * 1024
        const val STORE_PERCENT = 25
        const val PERCENT = 100

        /** Trace sections in the engine process (docs/adr/0010-startup.md). */
        const val TRACE_LOAD = "Papricot.loadMuPdf"
        const val TRACE_OPEN = "Papricot.openInEngine"
    }
}

/** [permissions] as one number, a bit for each one's ordinal, as [permissionsIn] reads it. */
private fun bitsOf(permissions: Set<DocumentPermission>): Int =
    permissions.fold(0) { bits, permission -> bits or (1 shl permission.ordinal) }
