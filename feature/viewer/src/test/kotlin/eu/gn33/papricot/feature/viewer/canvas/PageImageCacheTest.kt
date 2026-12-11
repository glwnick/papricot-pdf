// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PageImageCacheTest {
    private val cache = PageImageCache<String>(budgetBytes = 100)

    private fun key(page: Int) = PageImageKey.base(page, 1f)

    @Test
    fun evictsTheLeastRecentlyUsedImagesFirst() {
        cache.put(key(0), "zero", 40)
        cache.put(key(1), "one", 40)
        cache.put(key(2), "two", 40)
        assertThat(cache[key(0)]).isEqualTo("zero")

        cache.trim(keep = emptySet())

        assertThat(cache.bytes).isEqualTo(80)
        assertThat(key(1) in cache).isFalse()
        assertThat(key(0) in cache).isTrue()
        assertThat(key(2) in cache).isTrue()
    }

    @Test
    fun neverEvictsWhatItIsToldToKeep() {
        cache.put(key(0), "zero", 60)
        cache.put(key(1), "one", 60)
        cache.put(key(2), "two", 60)

        cache.trim(keep = setOf(key(0), key(1)))

        assertThat(cache.size).isEqualTo(2)
        assertThat(cache.bytes).isEqualTo(120)
    }

    @Test
    fun replacingAnImageCountsItsMemoryOnce() {
        cache.put(key(0), "zero", 40)
        cache.put(key(0), "zero again", 30)
        assertThat(cache.bytes).isEqualTo(30)
        assertThat(cache[key(0)]).isEqualTo("zero again")
    }

    @Test
    fun knowsTheImagesOfEachPage() {
        val tile = PageImageKey(3, 2f, 1, 0)
        cache.put(key(3), "base", 10)
        cache.put(tile, "tile", 10)
        cache.put(key(4), "other", 10)
        assertThat(cache.keysOf(3)).containsExactly(key(3), tile)

        cache.retainOnly(keep = setOf(tile))
        assertThat(cache.keysOf(3)).containsExactly(tile)
        assertThat(cache.keysOf(4)).isEmpty()
        assertThat(cache.bytes).isEqualTo(10)

        cache.clear()
        assertThat(cache.size).isEqualTo(0)
        assertThat(cache.bytes).isEqualTo(0)
    }

    @Test
    fun handsOverEveryImageThatLeavesOnce() {
        val dropped = mutableListOf<String>()
        val cache = PageImageCache<String>(budgetBytes = 100, dropped::add)
        (0..3).forEach { cache.put(key(it), "$it", 40) }
        cache.put(key(3), "3 again", 40)
        assertThat(dropped).containsExactly("3")
        cache.trim(keep = setOf(key(0)))
        assertThat(dropped).containsExactly("3", "1", "2").inOrder()
        cache.retainOnly(keep = setOf(key(0)))
        assertThat(dropped).containsExactly("3", "1", "2", "3 again").inOrder()
        cache.clear()
        cache.clear()
        assertThat(dropped).containsExactly("3", "1", "2", "3 again", "0").inOrder()
    }
}
