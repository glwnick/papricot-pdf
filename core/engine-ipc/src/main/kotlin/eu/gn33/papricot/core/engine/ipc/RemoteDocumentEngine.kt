// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SharedMemory
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.FileDescriptorSource
import eu.gn33.papricot.core.engine.api.OpenFailure
import eu.gn33.papricot.core.engine.api.OpenResult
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
import java.nio.ByteBuffer

/**
 * [DocumentEngine] that runs MuPDF in the isolated `:engine` process ([EngineService]).
 *
 * It binds the service on first use. If the engine process dies, open sessions fail with `EngineDiedException`
 * and the next [open] starts a new engine process.
 * [FileDescriptorSource]s are handed over as descriptors; other sources are copied into shared memory.
 */
class RemoteDocumentEngine(context: Context) : DocumentEngine, AutoCloseable {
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
            send(service, source, password) ?: return OpenResult.Failed(OpenFailure.Unreadable)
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

    /** Hands [source] to the engine; null for an empty source, which no engine can read. */
    private fun send(service: IEngineService, source: DocumentSource, password: DocumentPassword?): OpenReply? = when {
        source is FileDescriptorSource -> sendDescriptor(service, source, password)
        source.size == 0L -> null
        else -> copyToSharedMemory(source).use { service.openMemory(it, password?.value) }
    }

    /**
     * Hands the descriptor itself to the engine (binder sends a duplicate, which the engine keeps while the document is
     * open). SELinux may forbid the isolated engine from receiving a descriptor with the file's label, and binder then
     * reports the refused transfer exactly like a dead process. If the engine still answers, the file is copied into
     * shared memory instead, as for sources without a descriptor.
     */
    private fun sendDescriptor(service: IEngineService, source: FileDescriptorSource, password: DocumentPassword?): OpenReply? = try {
        ParcelFileDescriptor.dup(source.fileDescriptor).use { service.openFile(it, password?.value) }
    } catch (e: RemoteException) {
        if (!service.asBinder().pingBinder()) throw e
        Log.i(TAG, "The engine may not receive this file's descriptor; copying it instead")
        if (source.size == 0L) null else copyToSharedMemory(source).use { service.openMemory(it, password?.value) }
    }

    /** Copies [source] into memory the engine can read; an [IOException] if there is not enough for it. */
    private fun copyToSharedMemory(source: DocumentSource): SharedMemory {
        if (source.size > Int.MAX_VALUE) throw IOException("${source.name} is too large to copy into memory")
        var memory: SharedMemory? = null
        var copied = false
        try {
            memory = SharedMemory.create("papricot-document", source.size.toInt())
            val mapping = memory.mapReadWrite()
            try {
                copyInto(source, mapping)
            } finally {
                SharedMemory.unmap(mapping)
            }
            copied = true
            return memory
        } catch (e: ErrnoException) {
            throw IOException("No memory to copy ${source.name} into", e)
        } finally {
            if (!copied) memory?.close()
        }
    }

    private fun copyInto(source: DocumentSource, target: ByteBuffer) {
        val chunk = ByteArray(COPY_CHUNK_BYTES)
        var position = 0L
        while (position < source.size) {
            val count = source.read(position, chunk, 0, minOf(chunk.size.toLong(), source.size - position).toInt())
            if (count <= 0) throw IOException("${source.name} ended early")
            target.put(chunk, 0, count)
            position += count
        }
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
        const val COPY_CHUNK_BYTES = 64 * 1024

        /** Shared memory kept for reuse: a screenful of tiles, or a phone-width page or two. */
        const val SHARED_MEMORY_POOL_BYTES = 32L * 1024 * 1024

        /** Trace sections (docs/adr/0010-startup.md): starting the engine process, and opening a document in it. */
        const val TRACE_BIND = "Papricot.engineBind"
        const val TRACE_OPEN = "Papricot.engineOpen"

        fun OpenReply.toInfo() = DocumentInfo(
            pageCount = pageCount,
            metadata = DocumentMetadata(
                title = title,
                author = author,
                subject = subject,
                keywords = keywords,
                creator = creator,
                producer = producer,
                creationDate = creationDate,
                modificationDate = modificationDate,
            ),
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
                denied = DocumentPermission.entries.filterTo(mutableSetOf()) { deniedPermissions and (1 shl it.ordinal) != 0 },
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
