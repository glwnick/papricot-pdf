// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.SharedMemory
import android.system.OsConstants
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.Stamp
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import java.nio.ByteBuffer

/**
 * Stamps to add as [StampParcel]s, each way across the binder: a picture, up to [Stamp.MAX_PICTURE_BYTES], goes in shared
 * memory, as a binder transaction holds a megabyte at most.
 */
internal object StampParcels {
    private const val RECT_FLOATS = 4

    /** [edit] as a parcel, and its picture in read-only shared memory the caller closes, if it has one. */
    fun encode(edit: DocumentEdit.AddStamp): Pair<StampParcel, SharedMemory?> {
        val parcel = StampParcel().apply {
            bounds = encodeBox(edit.bounds)
            author = edit.author
        }
        return when (val stamp = edit.stamp) {
            is Stamp.Words -> parcel.apply {
                name = stamp.name
                title = stamp.title
                detail = stamp.detail
                color = stamp.color
            } to null
            is Stamp.Picture -> parcel to shared(stamp.image)
            is Stamp.Signature -> parcel.apply {
                title = stamp.title
                detail = stamp.date
                color = stamp.color
            } to shared(stamp.image)
        }
    }

    /** [bytes] in read-only shared memory, which the caller closes. */
    fun shared(bytes: ByteArray): SharedMemory {
        val memory = SharedMemory.create("papricot-stamp", bytes.size)
        try {
            val mapping = memory.mapReadWrite()
            try {
                mapping.put(bytes)
            } finally {
                SharedMemory.unmap(mapping)
            }
            check(memory.setProtect(OsConstants.PROT_READ)) { "Shared memory that stays writable" }
            return memory
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            memory.close()
            throw e
        }
    }

    /** The stamp [parcel] and [picture] say for [page]; one of the wrong shape throws [IllegalArgumentException]. */
    fun decode(page: PageIndex, parcel: StampParcel, picture: SharedMemory?): DocumentEdit.AddStamp {
        val box = requireNotNull(parcel.bounds) { "A stamp without a box" }
        val title = parcel.title
        val stamp = when {
            picture == null -> Stamp.Words(
                requireNotNull(parcel.name) { "Words without a name" },
                requireNotNull(title) { "Words without a title" },
                parcel.detail.orEmpty(),
                parcel.color,
            )
            title != null -> Stamp.Signature(bytesOf(picture), title, parcel.detail.orEmpty(), parcel.color)
            else -> Stamp.Picture(bytesOf(picture))
        }
        return DocumentEdit.AddStamp(page, decodeBox(box), stamp, parcel.author.orEmpty())
    }

    /** The bytes of a picture [shared] with this process. */
    fun bytesOf(picture: SharedMemory): ByteArray {
        require(picture.size in 1..Stamp.MAX_PICTURE_BYTES) { "A picture of ${picture.size} bytes" }
        val mapping: ByteBuffer = picture.mapReadOnly()
        try {
            return ByteArray(mapping.remaining()).also { mapping.get(it) }
        } finally {
            SharedMemory.unmap(mapping)
        }
    }

    fun encodeBox(box: Rect): FloatArray = with(box) { floatArrayOf(left, top, right, bottom) }

    /** The rectangle [box] gives as left, top, right and bottom, as [encodeBox] writes it. */
    fun decodeBox(box: FloatArray): Rect {
        require(box.size == RECT_FLOATS) { "A box of ${box.size} values" }
        val (left, top) = box
        val (right, bottom) = box.drop(2)
        return Rect(left, top, right, bottom)
    }
}
