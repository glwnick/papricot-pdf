// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException

/**
 * A signature's file: [MAGIC], a format version, which key sealed it, and the sealed rest (kind, date, size and PNG). The
 * file's name and its first bytes are authenticated with it, so a file renamed or changed is refused.
 */
internal object SealedSignature {
    fun seal(signature: SavedSignature, key: VaultKey, keys: VaultKeys): ByteArray {
        val plain = ByteArrayOutputStream()
        DataOutputStream(plain).use {
            it.writeByte(signature.kind.code)
            it.writeLong(signature.createdAt)
            it.writeInt(signature.picture.width)
            it.writeInt(signature.picture.height)
            it.write(signature.picture.bytes)
        }
        val header = headerFor(key)
        return header + keys.seal(key, plain.toByteArray(), header + signature.id.encodeToByteArray())
    }

    /** The signature named [id] sealed in [bytes]; null if they can never be read again. */
    fun open(id: String, bytes: ByteArray, keys: VaultKeys): SavedSignature? {
        val header = bytes.copyOf(minOf(HEADER_BYTES, bytes.size))
        val key = VaultKey.entries.firstOrNull { headerFor(it).contentEquals(header) } ?: return null
        val sealed = bytes.copyOfRange(HEADER_BYTES, bytes.size)
        return keys.open(key, sealed, header + id.encodeToByteArray())?.let { parsed(id, it) }
    }

    /** The key [file] was sealed with; null if it is not a signature's file. */
    fun keyOf(file: File): VaultKey? {
        val header = ByteArray(HEADER_BYTES)
        val read = file.inputStream().use { it.read(header) }
        return if (read == HEADER_BYTES) VaultKey.entries.firstOrNull { headerFor(it).contentEquals(header) } else null
    }

    private fun parsed(id: String, plain: ByteArray): SavedSignature? = try {
        DataInputStream(ByteArrayInputStream(plain)).use { input ->
            val code = input.readUnsignedByte()
            val createdAt = input.readLong()
            val width = input.readInt()
            val height = input.readInt()
            val kind = SignatureKind.entries.firstOrNull { it.code == code }
            kind?.let { SavedSignature(id, it, createdAt, StampPicture(input.readBytes(), width, height)) }
        }
    } catch (expected: IOException) {
        null
    }

    private fun headerFor(key: VaultKey) = MAGIC.encodeToByteArray() + byteArrayOf(VERSION, key.code)

    private const val MAGIC = "PSIG"
    private const val VERSION: Byte = 1
    private const val HEADER_BYTES = MAGIC.length + 2
}
