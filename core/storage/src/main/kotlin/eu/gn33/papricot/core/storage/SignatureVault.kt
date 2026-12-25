// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/** What a saved picture signs as; the [code] is what files keep. */
enum class SignatureKind(val code: Int) { Signature(1), Initials(2) }

/** A handwritten signature in the vault: a [picture] with a transparent background, cropped to its ink. */
class SavedSignature(val id: String, val kind: SignatureKind, val createdAt: Long, val picture: StampPicture)

/** What the vault holds: [signatures], newest first, and how many files it can no longer read ([unreadable]). */
class VaultContents(val signatures: List<SavedSignature>, val unreadable: Int)

/** A signature taken out of the vault, as its encrypted file, so it can go back without its key. */
class RemovedSignature internal constructor(internal val id: String, internal val sealed: ByteArray)

/** The vault's key is used only after the user has confirmed it is them, which they have not lately. */
class VaultLockedException(cause: Throwable? = null) : IOException("The signatures are locked", cause)

/**
 * The saved handwritten signatures (docs/adr/0057-signature-vault.md): one file each in [directory], encrypted whole, its
 * kind and date included, with a key from [keys] that never leaves the Android Keystore. With the lock on
 * ([isLocked]), that key works only shortly after the user confirmed it is them; every use of it may then throw
 * [VaultLockedException]. Calls take turns and leave the main thread by themselves.
 */
class SignatureVault(
    directory: File,
    private val keys: VaultKeys,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val folder = VaultFolder(directory)
    private val turns = Mutex()
    private val counted = MutableStateFlow(0)

    /** How many signatures are saved, known without reading them; up to date after [refresh] and every change. */
    val count: StateFlow<Int> = counted.asStateFlow()

    suspend fun refresh(): Int = alone { count() }

    /**
     * Whether reading or adding signatures needs the user to confirm it is them. Files whose locked key is lost do not
     * count: [setLocked] marks the vault before it locks the first file, and unmarks it after it has unlocked the last.
     */
    suspend fun isLocked(): Boolean = alone { folder.isLocked }

    /** Everything saved. Files a change of the lock did not reach, as the app was stopped, are brought up to date. */
    suspend fun contents(): VaultContents = alone {
        val key = currentKey()
        val read = folder.files().map { file -> file to open(file) }
        for ((file, signature) in read) if (signature != null && SealedSignature.keyOf(file) != key) write(signature, key)
        dropUnusedKeys(key)
        val signatures = read.mapNotNull { it.second }.sortedByDescending { it.createdAt }
        VaultContents(signatures, unreadable = read.size - signatures.size)
    }

    suspend fun add(kind: SignatureKind, picture: StampPicture): SavedSignature = alone {
        val signature = SavedSignature(UUID.randomUUID().toString(), kind, now(), picture)
        write(signature, currentKey())
        count()
        signature
    }

    /** Takes a signature out; null if it is not there. */
    suspend fun remove(id: String): RemovedSignature? = alone {
        val file = folder.fileOf(id)
        val removed = if (file.isFile) RemovedSignature(id, file.readBytes()) else null
        if (removed != null) folder.delete(file)
        count()
        removed
    }

    suspend fun restore(removed: RemovedSignature) = alone {
        folder.write(removed.id, removed.sealed)
        count()
    }

    /** Deletes every signature, those that cannot be read included, and the keys they were written with; the lock stays. */
    suspend fun clear() = alone {
        folder.files().forEach(folder::delete)
        VaultKey.entries.forEach(keys::delete)
        count()
    }

    /**
     * Turns the lock on or off, writing every signature again with the other key and deleting the one no longer used, so
     * old copies on the flash memory are lost too. Needs the user to have just confirmed it is them. Files that cannot
     * be read stay as they are.
     */
    suspend fun setLocked(locked: Boolean) = alone {
        val key = if (locked) VaultKey.Locked else VaultKey.Open
        // Everything is read, and the new key tried, before anything changes.
        val signatures = folder.files().mapNotNull(::open)
        keys.seal(key, ByteArray(1), ByteArray(0))
        if (locked) folder.setLocked(true)
        for (signature in signatures) write(signature, key)
        if (!locked) folder.setLocked(false)
        dropUnusedKeys(key)
    }

    private fun currentKey() = if (folder.isLocked) VaultKey.Locked else VaultKey.Open

    private fun dropUnusedKeys(current: VaultKey) {
        val used = folder.files().map { SealedSignature.keyOf(it) }
        for (key in VaultKey.entries) if (key != current && key !in used) keys.delete(key)
    }

    /** The signature in [file]; null if it can never be read again: damaged, or its key is gone. */
    private fun open(file: File): SavedSignature? = SealedSignature.open(folder.idOf(file), file.readBytes(), keys)

    private fun write(signature: SavedSignature, key: VaultKey) =
        folder.write(signature.id, SealedSignature.seal(signature, key, keys))

    private fun count(): Int = folder.files().size.also { counted.value = it }

    private suspend fun <T> alone(block: () -> T): T = turns.withLock { withContext(io) { block() } }

    companion object {
        /** The vault's folder, in storage Android never backs up. */
        const val FOLDER: String = "signatures"
    }
}

/** The vault's files in [directory], named after their signatures' ids, and the mark that says its lock is on. */
private class VaultFolder(private val directory: File) {
    private val lockMark = File(directory, LOCK_MARK)

    val isLocked: Boolean get() = lockMark.exists()

    fun setLocked(locked: Boolean) {
        directory.mkdirs()
        if (locked) lockMark.writeBytes(ByteArray(0)) else delete(lockMark)
    }

    fun files(): List<File> = directory.listFiles { file -> file.name.endsWith(EXTENSION) }.orEmpty().toList()

    fun idOf(file: File): String = file.name.removeSuffix(EXTENSION)

    fun fileOf(id: String): File {
        require(id.all { it.isLetterOrDigit() || it == '-' }) { "Not a signature's id" }
        return File(directory, id + EXTENSION)
    }

    fun delete(file: File) {
        if (file.exists() && !file.delete()) throw IOException("${file.name} could not be deleted")
    }

    /** Writes [bytes] as the file of [id], whole or not at all. */
    fun write(id: String, bytes: ByteArray) {
        directory.mkdirs()
        val target = fileOf(id)
        val partial = File(directory, target.name + PARTIAL)
        try {
            partial.outputStream().use {
                it.write(bytes)
                it.fd.sync()
            }
            if (!partial.renameTo(target)) throw IOException("A signature could not be saved")
        } finally {
            partial.delete()
        }
    }

    private companion object {
        const val EXTENSION = ".signature"
        const val PARTIAL = ".partial"
        const val LOCK_MARK = "locked"
    }
}
