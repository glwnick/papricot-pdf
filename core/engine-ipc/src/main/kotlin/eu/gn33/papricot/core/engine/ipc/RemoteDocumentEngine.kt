// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.system.OsConstants
import android.util.Log
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.engine.api.FileDescriptorFile
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.FontReader
import eu.gn33.papricot.core.engine.api.FontReading
import eu.gn33.papricot.core.engine.api.NewDocument
import eu.gn33.papricot.core.engine.api.OpenFailure
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.WritableDocumentFile
import eu.gn33.papricot.core.engine.api.openUninterruptibly
import eu.gn33.papricot.core.model.Certification
import eu.gn33.papricot.core.model.DocumentInfo
import eu.gn33.papricot.core.model.DocumentMetadata
import eu.gn33.papricot.core.model.DocumentPermission
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.Encryption
import eu.gn33.papricot.core.model.EncryptionMethod
import eu.gn33.papricot.core.model.PdfVersion
import eu.gn33.papricot.core.model.XfaForm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * [DocumentEngine] that runs MuPDF in the isolated `:engine` process ([EngineService]).
 *
 * It binds the service on first use. If the engine process dies, open sessions fail with `EngineDiedException`
 * and the next [open] starts a new engine process.
 * [FileDescriptorSource]s are handed over as descriptors; other sources are copied into shared memory.
 */
class RemoteDocumentEngine(context: Context) : DocumentEngine, FontReader, AutoCloseable {
    private val context = context.applicationContext
    private val connectionLock = Mutex()
    private val memoryPool = SharedMemoryPool(SHARED_MEMORY_POOL_BYTES)
    private var connection: EngineConnection? = null

    override suspend fun open(source: DocumentSource, password: DocumentPassword?): OpenResult {
        currentCoroutineContext().ensureActive()
        val service = try {
            service()
        } catch (expected: EngineUnavailableException) {
            return OpenResult.Failed(OpenFailure.EngineDied)
        }
        // Like the in-process engine: finish opening so that a session is never lost, then honor cancellation.
        return openUninterruptibly(Dispatchers.IO, close = { (it as? OpenResult.Opened)?.session?.close() }) {
            val cookie = OpenTrace.begin(TRACE_OPEN)
            try {
                openBlocking(service, source, password)
            } finally {
                OpenTrace.end(TRACE_OPEN, cookie)
            }
        }
    }

    override suspend fun create(target: WritableDocumentFile): NewDocument {
        currentCoroutineContext().ensureActive()
        require(target is FileDescriptorFile) { "The isolated engine writes only into a file descriptor" }
        val service = serviceOrDied()
        return openUninterruptibly(Dispatchers.IO, close = NewDocument::close) {
            val reply = try {
                ParcelFileDescriptor.dup(target.fileDescriptor).use(service::create)
            } catch (e: RemoteException) {
                throw EngineDiedException(e)
            }
            RemoteNewDocument.check(reply.error)
            RemoteNewDocument(reply.document ?: throw EngineDiedException(null))
        }
    }

    override suspend fun readFont(source: DocumentSource, target: WritableDocumentFile): FontReading {
        require(target is FileDescriptorFile) { "The isolated engine writes only into a file descriptor" }
        val service = serviceOrDied()
        return withContext(Dispatchers.IO) { FontCalls.ask(service, source, target) }
    }

    private suspend fun serviceOrDied(): IEngineService = try {
        service()
    } catch (e: EngineUnavailableException) {
        throw EngineDiedException(e)
    }

    /**
     * Starts the engine process ahead of the first [open], for example while the user picks a file, so opening does
     * not wait for it. Failures are ignored here; [open] reports them.
     */
    suspend fun warmUp() {
        try {
            service()
        } catch (expected: EngineUnavailableException) {
            // open() will try again and report the failure.
        }
    }

    /** Facts about the current engine process, starting it if needed. For tests and diagnostics. */
    suspend fun describeEngineProcess(): EngineProcessInfo = withContext(Dispatchers.IO) { service().describeProcess() }

    /**
     * Debuggable builds only: ends the engine process with [signal]. SIGSEGV is a native crash, for which Android first
     * writes a report while the engine works on, over 0.1 s; SIGKILL, as when memory runs out, ends it at once.
     */
    suspend fun crashEngineForTesting(signal: Int = OsConstants.SIGSEGV) {
        val service = service()
        withContext(Dispatchers.IO) {
            try {
                service.crashForTesting(signal)
            } catch (expected: RemoteException) {
                // The process died while answering, as intended.
            }
        }
    }

    /** Unbinds the engine; open sessions fail afterwards. */
    override fun close() {
        val current = synchronized(this) { connection.also { connection = null } }
        current?.unbind()
        memoryPool.clear()
    }

    /**
     * Opens [source] in [service], the untrusted side: a reply of the wrong shape, or an exception the engine sends
     * instead of one, counts as a file that cannot be read.
     */
    internal fun openBlocking(service: IEngineService, source: DocumentSource, password: DocumentPassword?): OpenResult {
        val reply = try {
            SourceTransfer.send(
                source,
                service.asBinder(),
                file = { service.openFile(it, password?.value) },
                memory = { service.openMemory(it, password?.value) },
            ) ?: return OpenResult.Failed(OpenFailure.Unreadable)
        } catch (expected: IOException) {
            return OpenResult.Failed(OpenFailure.ReadError)
        } catch (expected: RemoteException) {
            return OpenResult.Failed(OpenFailure.EngineDied)
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            Log.w(TAG, "The engine failed to open the document", e)
            return OpenResult.Failed(OpenFailure.Unreadable)
        }
        return when (reply.status) {
            EngineProtocol.OPENED -> opened(reply)
            EngineProtocol.PASSWORD_REQUIRED -> OpenResult.PasswordRequired
            EngineProtocol.INCORRECT_PASSWORD -> OpenResult.IncorrectPassword
            EngineProtocol.READ_ERROR -> OpenResult.Failed(OpenFailure.ReadError)
            else -> OpenResult.Failed(OpenFailure.Unreadable)
        }
    }

    private fun opened(reply: OpenReply): OpenResult {
        val remote = reply.session ?: return OpenResult.Failed(OpenFailure.Unreadable)
        if (reply.pageCount < 1) {
            try {
                remote.close()
            } catch (expected: RemoteException) {
                // The engine is gone, and the document with it.
            }
            return OpenResult.Failed(OpenFailure.Unreadable)
        }
        return OpenResult.Opened(RemoteSession(remote, reply.toInfo(), memoryPool))
    }

    /**
     * The connected engine, binding it first if needed. Runs on [Dispatchers.IO] so that the connection timeout is
     * measured in real time whatever the caller's dispatcher is (a test dispatcher would skip it instantly).
     */
    private suspend fun service(): IEngineService = withContext(Dispatchers.IO) { connectedService() }

    private suspend fun connectedService(): IEngineService = connectionLock.withLock {
        val current = synchronized(this) { connection }
        if (current != null && current.isAlive) return current.service()
        current?.unbind()
        val fresh = EngineConnection(context)
        if (!bind(fresh)) {
            context.unbindService(fresh)
            throw EngineUnavailableException("The engine service could not be bound")
        }
        synchronized(this) { connection = fresh }
        OpenTrace.section(TRACE_BIND) { fresh.service() }
    }

    /**
     * Binds the engine service. From Android 10 the connection is reported on a background thread: on the main thread
     * it would wait behind the first frame when the app starts with a document (docs/adr/0010-startup.md).
     */
    private fun bind(connection: EngineConnection): Boolean {
        val intent = Intent(context, EngineService::class.java)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.bindService(intent, Context.BIND_AUTO_CREATE, Dispatchers.Default.asExecutor(), connection)
        } else {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }
    }

    private companion object {
        const val TAG = "PapricotEngine"

        /** Shared memory kept for reuse: a screenful of tiles, or a phone-width page or two. */
        const val SHARED_MEMORY_POOL_BYTES = 32L * 1024 * 1024

        /** Trace sections (docs/adr/0010-startup.md): starting the engine process, and opening a document in it. */
        const val TRACE_BIND = "Papricot.engineBind"
        const val TRACE_OPEN = "Papricot.engineOpen"

        fun OpenReply.toInfo() = DocumentInfo(
            pageCount = pageCount,
            metadata = metadata?.let(MetadataReplies::decode) ?: DocumentMetadata(),
            repaired = repaired,
            version = if (versionMajor >= 0 && versionMinor >= 0) PdfVersion(versionMajor, versionMinor) else null,
            security = DocumentSecurity(
                // From the engine's process, so checked: an ordinal not known is an encryption not known.
                encryption = if (encryptionMethod < 0) {
                    null
                } else {
                    Encryption(
                        method = EncryptionMethod.entries.getOrElse(encryptionMethod) { EncryptionMethod.Unknown },
                        keyBits = encryptionKeyBits.takeIf { it > 0 },
                    )
                },
                denied = permissionsIn(deniedPermissions),
                deniedToOthers = permissionsIn(deniedToOthers),
            ),
            // From the engine's process: a negative count is no signature at all.
            signatureCount = signatureCount.coerceAtLeast(0),
            // From the engine's process: a repaired document is saved in full, whatever it says.
            savedInFull = savedInFull || repaired,
            fillableWidgetCount = fillableWidgetCount.coerceAtLeast(0),
            signableWidgetCount = signableWidgetCount.coerceAtLeast(0),
            signedCount = signedCount.coerceIn(0, signatureCount.coerceAtLeast(0)),
            certification = Certification.entries.getOrNull(certification),
            xfa = XfaForm.entries.getOrElse(xfa) { XfaForm.None },
        )
    }
}

/** The permissions whose bits are set in [bits]. */
private fun permissionsIn(bits: Int): Set<DocumentPermission> =
    DocumentPermission.entries.filterTo(mutableSetOf()) { bits and (1 shl it.ordinal) != 0 }
