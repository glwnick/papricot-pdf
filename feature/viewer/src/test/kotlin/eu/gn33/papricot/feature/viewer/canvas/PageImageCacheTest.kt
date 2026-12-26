// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.model.Rect
import org.junit.Test

class PageImageCacheTest {
    private val cache = PageImageCache<String>(budgetBytes = 100)

    private fun key(page: Int) = PageImageKey.base(page, 1f)

    @Test
    fun anEditMakesStaleOnlyTheImagesOfItsAreaAndKeepsThemUntilReplaced() {
        // Page 0 at zoom 2: a base image and two tiles of 100 by 100 pixels, the second right of the first.
        val tileZoom = 2f
        val left = PageImageKey(0, tileZoom, 0, 0)
        val right = PageImageKey(0, tileZoom, 1, 0)
        cache.put(key(0), "base", 10)
        cache.put(left, "left", 10, PixelRegion(0, 0, 100, 100))
        cache.put(right, "right", 10, PixelRegion(100, 0, 100, 100))
        cache.put(key(1), "other page", 10)

        // Points 60 to 70 are pixels 120 to 140 at zoom 2: inside the right tile only.
        assertThat(cache.markStale(0, Rect(60f, 10f, 70f, 20f))).containsExactly(key(0), right)
        assertThat(cache.isFresh(left)).isTrue()
        assertThat(cache.isFresh(right)).isFalse()
        assertThat(cache.isFresh(key(1))).isTrue()
        assertThat(cache[right]).isEqualTo("right")

        cache.put(right, "right again", 10, PixelRegion(100, 0, 100, 100))
        assertThat(cache.isFresh(right)).isTrue()
    }

    @Test
    fun imagesGoWithTheirPages() {
        val dropped = mutableListOf<String>()
        val cache = PageImageCache<String>(budgetBytes = 100, dropped::add)
        for (page in 0..2) cache.put(key(page), "page $page", 10, PixelRegion(0, 0, 100, 100))
        val _ = cache.markStale(2, Rect(0f, 0f, 10f, 10f))
        cache.movePages { page -> listOf(1, null, 0)[page] }
        assertThat(cache[key(0)]).isEqualTo("page 2")
        assertThat(cache[key(1)]).isEqualTo("page 0")
        assertThat(key(2) in cache).isFalse()
        assertThat(cache.isFresh(key(0))).isFalse()
        assertThat(cache.isFresh(key(1))).isTrue()
        assertThat(cache.keysOf(1)).containsExactly(key(1))
        assertThat(dropped).containsExactly("page 1")
        assertThat(cache.bytes).isEqualTo(20)
    }

    @Test
    fun aSmallChangeIsRenderedAgainAsAPatchOverItsImage() {
        val dropped = mutableListOf<String>()
        val cache = PageImageCache<String>(budgetBytes = 100_000, dropped::add)
        // A tile of 100 by 100 pixels at zoom 2, from pixel 100 to the right.
        val tile = PageImageKey(0, 2f, 1, 0)
        cache.put(tile, "tile", 40_000, PixelRegion(100, 0, 100, 100))
        assertThat(cache.nextRender(tile)).isEqualTo(NextRender.Nothing)

        // Points 60 to 70 by 10 to 20 are pixels 120 to 140 by 20 to 40, and 2 more around for smoothed edges.
        val _ = cache.markStale(0, Rect(60f, 10f, 70f, 20f))
        val region = PixelRegion(118, 18, 24, 24)
        assertThat(cache.nextRender(tile)).isEqualTo(NextRender.Patch(region))

        cache.patch(tile, "patch", region.pixelCount * 4, region)
        assertThat(cache.isFresh(tile)).isTrue()
        assertThat(cache.nextRender(tile)).isEqualTo(NextRender.Nothing)
        assertThat(cache.bytes).isEqualTo(40_000 + region.pixelCount * 4)
        // In the tile's own pixels.
        assertThat(cache.patchesOf(tile).single().region).isEqualTo(PixelRegion(18, 18, 24, 24))
        assertThat(cache[tile]).isEqualTo("tile")

        // A change reaching past the tile is rendered only where it is on the tile.
        val _ = cache.markStale(0, Rect(90f, 0f, 120f, 5f))
        assertThat(cache.nextRender(tile)).isEqualTo(NextRender.Patch(PixelRegion(178, 0, 22, 12)))

        // Replaced, the image goes with its patches.
        cache.put(tile, "tile again", 40_000, PixelRegion(100, 0, 100, 100))
        assertThat(dropped).containsExactly("tile", "patch")
        assertThat(cache.patchesOf(tile)).isEmpty()
        assertThat(cache.bytes).isEqualTo(40_000)
    }

    @Test
    fun anImageMostlyChangedOrPatchedOftenIsRenderedWhole() {
        val cache = PageImageCache<String>(budgetBytes = 1_000_000)
        val base = key(0)
        cache.put(base, "base", 40_000, PixelRegion(0, 0, 100, 100))
        val _ = cache.markStale(0, Rect(0f, 0f, 80f, 80f))
        assertThat(cache.nextRender(base)).isEqualTo(NextRender.Whole)
        assertThat(cache.isFresh(base)).isFalse()

        cache.put(base, "base", 40_000, PixelRegion(0, 0, 100, 100))
        repeat(32) {
            val _ = cache.markStale(0, Rect(10f, 10f, 11f, 11f))
            val region = (cache.nextRender(base) as NextRender.Patch).region
            cache.patch(base, "patch $it", region.pixelCount * 4, region)
            // From the fourth patch on, a whole new image would replace them while nothing waits.
            assertThat(cache.nextRender(base)).isEqualTo(if (it >= 3) NextRender.WholeWhenIdle else NextRender.Nothing)
        }
        val _ = cache.markStale(0, Rect(10f, 10f, 11f, 11f))
        assertThat(cache.nextRender(base)).isEqualTo(NextRender.Whole)
        assertThat(cache.isFresh(base)).isFalse()
    }

    @Test
    fun aPatchForAnImageNoLongerCachedIsDropped() {
        val dropped = mutableListOf<String>()
        val cache = PageImageCache<String>(budgetBytes = 100_000, dropped::add)
        cache.patch(key(0), "patch", 4, PixelRegion(0, 0, 1, 1))
        assertThat(dropped).containsExactly("patch")
        assertThat(cache.bytes).isEqualTo(0)
    }

    @Test
    fun anAreaWithinAPixelOfAnImageTouchesIt() {
        val tile = PageImageKey(0, 1f, 1, 0)
        cache.put(tile, "tile", 10, PixelRegion(100, 0, 100, 100))
        assertThat(cache.markStale(0, Rect(98f, 0f, 99.5f, 10f))).containsExactly(tile)
        assertThat(cache.markStale(0, Rect(50f, 0f, 98f, 10f))).isEmpty()
    }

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
