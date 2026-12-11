// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.ipc

import android.os.SharedMemory
import android.system.ErrnoException

/**
 * Shared memory regions that rendered pixels come back in, kept for reuse (ADR 0008): creating a region costs a system
 * call, and its pages must be faulted in again on first touch. Tiles come in few sizes, so regions are reused only at
 * their exact size; at most [maxBytes] are kept. Thread-safe.
 */
internal class SharedMemoryPool(
    private val maxBytes: Long,
    private val create: (Int) -> SharedMemory = { SharedMemory.create("papricot-tile", it) },
) {
    private val free = ArrayDeque<SharedMemory>()
    private var freeBytes = 0L

    /**
     * A region of exactly [size] bytes; give it back with [give] once nothing reads it any more. If there is no memory
     * or file descriptor left for a new one, the kept regions are given up for it first; an [ErrnoException] if that
     * does not help either.
     */
    fun take(size: Int): SharedMemory = synchronized(this) {
        val index = free.indexOfFirst { it.size == size }
        if (index >= 0) free.removeAt(index).also { freeBytes -= size } else null
    } ?: try {
        create(size)
    } catch (expected: ErrnoException) {
        clear()
        create(size)
    }

    fun give(memory: SharedMemory) {
        val dropped = mutableListOf<SharedMemory>()
        synchronized(this) {
            val size = memory.size.toLong()
            while (freeBytes + size > maxBytes && free.isNotEmpty()) {
                dropped += free.removeFirst().also { freeBytes -= it.size }
            }
            if (size <= maxBytes) {
                free.addLast(memory)
                freeBytes += size
            } else {
                dropped += memory
            }
        }
        dropped.forEach { it.close() }
    }

    /** Closes every kept region. */
    fun clear() {
        val all = synchronized(this) {
            free.toList().also {
                free.clear()
                freeBytes = 0
            }
        }
        all.forEach { it.close() }
    }
}
