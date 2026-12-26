// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.testing.engine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import eu.gn33.papricot.core.engine.api.ByteArraySource
import eu.gn33.papricot.core.engine.api.DocumentEngine
import eu.gn33.papricot.core.engine.api.DocumentPassword
import eu.gn33.papricot.core.engine.api.DocumentSession
import eu.gn33.papricot.core.engine.api.DocumentSource
import eu.gn33.papricot.core.engine.api.OpenFailure
import eu.gn33.papricot.core.engine.api.OpenResult
import eu.gn33.papricot.core.engine.api.PageAreaKind
import eu.gn33.papricot.core.engine.api.PixelRegion
import eu.gn33.papricot.core.engine.api.RenderRequest
import eu.gn33.papricot.core.engine.api.SearchExcerpt
import eu.gn33.papricot.core.engine.api.SearchQuery
import eu.gn33.papricot.core.model.DocumentSecurity
import eu.gn33.papricot.core.model.LinkTarget
import eu.gn33.papricot.core.model.OutlineItem
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.PageLabels
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.Rect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import kotlin.math.abs

/**
 * Behavior every [DocumentEngine] must show, checked against the content of `smoke.pdf` described by [SmokeDocument].
 *
 * Subclass it once per engine: `FakeDocumentEngineTest` on the JVM and the MuPDF engine in instrumented tests.
 * The fake must never pass a case the real engine fails, so tests written against the fake stay meaningful.
 */
// One function per contract case; splitting the suite would only scatter the contract.
@Suppress("TooManyFunctions")
abstract class DocumentEngineContract {
    /** Called once per test. */
    protected abstract fun createEngine(): DocumentEngine

    /** A new source with the content of `smoke.pdf`. */
    protected abstract fun smokeSource(): DocumentSource

    /** A new source with the content of `smoke-protected.pdf`, which opens with [SmokeDocument.PASSWORD]. */
    protected abstract fun protectedSmokeSource(): DocumentSource

    /** A new source with the content of `smoke-damaged.pdf`: `smoke.pdf` with its cross-reference data lost. */
    protected abstract fun damagedSmokeSource(): DocumentSource

    /** A new source with the content of `page-labels.pdf`, described by [PageLabelsDocument]. */
    protected abstract fun pageLabelsSource(): DocumentSource

    /** A new source with the content of `two-columns.pdf`, described by [TwoColumnsDocument]. */
    protected abstract fun twoColumnsSource(): DocumentSource

    /** A new source with the content of `contents.pdf`, described by [ContentsDocument]. */
    protected abstract fun contentsSource(): DocumentSource

    /** A new source with the content of `search.pdf`, described by [SearchDocument]. */
    protected abstract fun searchableSource(): DocumentSource

    /** A new source with the content of `tagged.pdf`, described by [TaggedDocument]. */
    protected abstract fun taggedSource(): DocumentSource

    /** A new source with the content of `pictures.pdf`, described by [PicturesDocument]. */
    protected abstract fun picturesSource(): DocumentSource

    /** A new source with the content of `properties.pdf`, described by [PropertiesDocument]. */
    protected abstract fun propertiesSource(): DocumentSource

    /** A new source with the content of `properties-protected.pdf`, described by [PropertiesDocument]. */
    protected abstract fun protectedPropertiesSource(): DocumentSource

    /** Runs after each test once its sources are closed; the fake checks for leaked sessions and pixels here. */
    protected open fun verifyAfterTest() = Unit

    protected val engine: DocumentEngine by lazy { createEngine() }

    private val sources = mutableListOf<DocumentSource>()

    private fun smoke(): DocumentSource = smokeSource().also(sources::add)

    private fun protectedSmoke(): DocumentSource = protectedSmokeSource().also(sources::add)

    private fun damagedSmoke(): DocumentSource = damagedSmokeSource().also(sources::add)

    private fun labeled(): DocumentSource = pageLabelsSource().also(sources::add)

    private fun twoColumns(): DocumentSource = twoColumnsSource().also(sources::add)

    private fun contents(): DocumentSource = contentsSource().also(sources::add)

    private fun searchable(): DocumentSource = searchableSource().also(sources::add)

    private fun tagged(): DocumentSource = taggedSource().also(sources::add)

    private fun pictures(): DocumentSource = picturesSource().also(sources::add)

    private fun withProperties(): DocumentSource = propertiesSource().also(sources::add)

    private fun protectedWithProperties(): DocumentSource = protectedPropertiesSource().also(sources::add)

    @After
    fun closeSourcesAndVerify() {
        sources.forEach { it.close() }
        verifyAfterTest()
    }

    @Test
    fun opensDocumentAndReportsPageCount() = runTest {
        engine.openOrFail(smoke()).use { session ->
            assertThat(session.info.pageCount).isEqualTo(SmokeDocument.PAGE_COUNT)
        }
    }

    @Test
    fun reportsTheDocumentsProperties() = runTest {
        engine.openOrFail(withProperties()).use { session ->
            assertThat(session.info.metadata).isEqualTo(PropertiesDocument.METADATA)
            assertThat(session.info.version).isEqualTo(PropertiesDocument.VERSION)
            assertThat(session.info.security).isEqualTo(PropertiesDocument.SECURITY)
            assertThat(session.info.pageCount).isEqualTo(PropertiesDocument.SIZES.size)
            assertThat(session.pageSizes(PageIndex(0), PropertiesDocument.SIZES.size)).isEqualTo(PropertiesDocument.SIZES)
        }
    }

    @Test
    fun aDocumentDeniesWhatItDeniesToItsReaderAndNothingToItsOwner() = runTest {
        engine.openOrFail(protectedWithProperties(), DocumentPassword(PropertiesDocument.PASSWORD)).use { session ->
            assertThat(session.info.security).isEqualTo(PropertiesDocument.SECURITY)
        }
        engine.openOrFail(protectedWithProperties(), DocumentPassword(PropertiesDocument.OWNER_PASSWORD)).use { session ->
            val toOwner = PropertiesDocument.SECURITY.copy(denied = emptySet())
            assertThat(session.info.security).isEqualTo(toOwner)
            assertThat(toOwner.deniedToOthers).isEqualTo(PropertiesDocument.SECURITY.denied)
        }
    }

    @Test
    fun aDocumentThatIsNotEncryptedDeniesNothing() = runTest {
        engine.openOrFail(smoke()).use { session ->
            assertThat(session.info.version).isEqualTo(SmokeDocument.VERSION)
            assertThat(session.info.security).isEqualTo(DocumentSecurity())
        }
    }

    @Test
    fun aDocumentOpenedWithItsPasswordReportsItsEncryption() = runTest {
        engine.openOrFail(protectedSmoke(), DocumentPassword(SmokeDocument.PASSWORD)).use { session ->
            // Opened with the user password, which may do everything this file allows: everything.
            assertThat(session.info.security).isEqualTo(SmokeDocument.PROTECTED_SECURITY)
        }
    }

    @Test
    fun reportsPageSizeInPoints() = runTest {
        engine.openOrFail(smoke()).use { session ->
            for (page in 0 until SmokeDocument.PAGE_COUNT) {
                assertThat(session.pageSize(PageIndex(page))).isEqualTo(PageSize(SmokeDocument.PAGE_WIDTH, SmokeDocument.PAGE_HEIGHT))
            }
        }
    }

    @Test
    fun reportsSizesOfManyPagesInOneCall() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val oneByOne = (0 until SmokeDocument.PAGE_COUNT).map { session.pageSize(PageIndex(it)) }
            assertThat(session.pageSizes(PageIndex(0), SmokeDocument.PAGE_COUNT)).containsExactlyElementsIn(oneByOne).inOrder()
            assertThat(session.pageSizes(PageIndex(1), 1)).containsExactly(oneByOne[1])
        }
    }

    @Test
    fun rejectsPageOutsideDocument() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val outside = PageIndex(SmokeDocument.PAGE_COUNT)
            assertThrowsSuspending<IllegalArgumentException> { session.pageSize(outside) }
            assertThrowsSuspending<IllegalArgumentException> { session.pageSizes(outside, 1) }
            assertThrowsSuspending<IllegalArgumentException> { session.pageSizes(PageIndex(1), SmokeDocument.PAGE_COUNT) }
            assertThrowsSuspending<IllegalArgumentException> { session.pageSizes(PageIndex(0), 0) }
            assertThrowsSuspending<IllegalArgumentException> { session.text(outside) }
            assertThrowsSuspending<IllegalArgumentException> { session.textLayout(outside) }
            assertThrowsSuspending<IllegalArgumentException> { session.areas(outside, PageAreaKind.Pictures) }
            assertThrowsSuspending<IllegalArgumentException> { session.search(outside, SearchQuery("smoke")) }
            assertThrowsSuspending<IllegalArgumentException> { session.links(outside) }
            assertThrowsSuspending<IllegalArgumentException> {
                session.render(RenderRequest(outside, 1f, PixelRegion(0, 0, 10, 10))).close()
            }
        }
    }

    @Test
    fun extractsTextOfEachPage() = runTest {
        engine.openOrFail(smoke()).use { session ->
            assertThat(session.text(PageIndex(0)).trim()).isEqualTo(SmokeDocument.PAGE_1_TEXT)
            assertThat(session.text(PageIndex(1)).trim()).isEqualTo(SmokeDocument.PAGE_2_TEXT)
        }
    }

    @Test
    fun searchIgnoresCaseAndLocatesTheMatch() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val hits = session.search(PageIndex(0), SearchQuery("SMOKE"))
            assertThat(hits).hasSize(1)
            assertThat(SmokeDocument.FIRST_LINE_AREA.contains(hits.single().bounds)).isTrue()

            // "smoke" covers a strict part of the line, after "Papricot ".
            val line = session.search(PageIndex(0), SearchQuery(SmokeDocument.PAGE_1_TEXT)).single().bounds
            assertThat(hits.single().bounds.left).isGreaterThan(line.left)
            assertThat(hits.single().bounds.right).isLessThan(line.right)

            assertThat(session.search(PageIndex(1), SearchQuery("smoke"))).isEmpty()
        }
    }

    private suspend fun DocumentSession.excerptsOf(query: SearchQuery, page: Int = 0) = search(PageIndex(page), query).map { it.excerpt }

    /** The matches as the document writes them. */
    private suspend fun DocumentSession.matchesOf(query: SearchQuery) = excerptsOf(query).map { it.text.substring(it.start, it.end) }

    @Test
    fun searchFindsEveryOccurrenceInReadingOrderWithTheTextAroundIt() = runTest {
        engine.openOrFail(searchable()).use { session ->
            val hits = session.search(PageIndex(0), SearchQuery("cat"))
            assertThat(hits.map { it.excerpt }).containsExactly(
                SearchExcerpt(SearchDocument.CATS, 4, 7),
                SearchExcerpt(SearchDocument.CATS, 27, 30),
                // The words more than a few before the match are left out.
                SearchExcerpt("…" + SearchDocument.CATS.substring(8), 39, 42),
            ).inOrder()
            assertThat(hits.map { it.bounds.left }).isInStrictOrder()
            assertThat(session.excerptsOf(SearchQuery("cat"), page = 1).map { it.text }).containsExactly(SearchDocument.OTHER_PAGE)
        }
    }

    @Test
    fun searchMatchesCaseAndWholeWordsWhenAskedTo() = runTest {
        engine.openOrFail(searchable()).use { session ->
            assertThat(session.matchesOf(SearchQuery("cat", matchCase = true))).containsExactly("cat", "cat").inOrder()
            assertThat(session.matchesOf(SearchQuery("cat", wholeWords = true))).containsExactly("cat", "Cat").inOrder()
            assertThat(session.matchesOf(SearchQuery("cat", matchCase = true, wholeWords = true))).containsExactly("cat")
            assertThat(session.matchesOf(SearchQuery("the cat", wholeWords = true))).containsExactly("The cat", "the Cat").inOrder()
        }
    }

    @Test
    fun searchIgnoresAccentsUnlessCaseMatters() = runTest {
        engine.openOrFail(searchable()).use { session ->
            assertThat(session.matchesOf(SearchQuery("cafe"))).containsExactly("café", "cafe", "CAFÉ").inOrder()
            assertThat(session.matchesOf(SearchQuery("Café"))).containsExactly("café", "cafe", "CAFÉ").inOrder()
            assertThat(session.matchesOf(SearchQuery("café", matchCase = true))).containsExactly("café")
        }
    }

    @Test
    fun documentWithoutOutlineOrLinksReportsNone() = runTest {
        engine.openOrFail(smoke()).use { session ->
            assertThat(session.outline()).isEmpty()
            assertThat(session.links(PageIndex(0))).isEmpty()
        }
    }

    @Test
    fun readsTheLinksOfAPageAndWhereTheyLead() = runTest {
        engine.openOrFail(contents()).use { session ->
            val links = session.links(PageIndex(0))
            assertThat(links).hasSize(ContentsDocument.LINKS.size)
            links.zip(ContentsDocument.LINKS).forEach { (link, expected) ->
                assertTargetNear(link.target, expected.target, where = "link")
                assertWithMessage("left of $link").that(link.bounds.left).isWithin(POINT_TOLERANCE).of(expected.bounds.left)
                assertWithMessage("top of $link").that(link.bounds.top).isWithin(POINT_TOLERANCE).of(expected.bounds.top)
                assertWithMessage("right of $link").that(link.bounds.right).isWithin(POINT_TOLERANCE).of(expected.bounds.right)
                assertWithMessage("bottom of $link").that(link.bounds.bottom).isWithin(POINT_TOLERANCE).of(expected.bounds.bottom)
            }
            assertThat(session.links(PageIndex(1))).isEmpty()
        }
    }

    @Test
    fun readsTheOutlineWithItsNestingAndWhereItLeads() = runTest {
        engine.openOrFail(contents()).use { session -> assertOutlineNear(session.outline(), ContentsDocument.OUTLINE) }
    }

    private fun assertOutlineNear(items: List<OutlineItem>, expected: List<OutlineItem>) {
        assertThat(items.map { it.title }).containsExactlyElementsIn(expected.map { it.title }).inOrder()
        items.zip(expected).forEach { (item, other) ->
            assertTargetNear(item.target, other.target, where = item.title)
            assertOutlineNear(item.children, other.children)
        }
    }

    private fun assertTargetNear(target: LinkTarget?, expected: LinkTarget?, where: String) {
        val point = (target as? LinkTarget.Page)?.point
        val expectedPoint = (expected as? LinkTarget.Page)?.point
        if (point == null || expectedPoint == null) {
            assertWithMessage(where).that(target).isEqualTo(expected)
            return
        }
        assertWithMessage("page of $where").that(target.page).isEqualTo(expected.page)
        assertWithMessage("x of $where").that(point.x).isWithin(POINT_TOLERANCE).of(expectedPoint.x)
        assertWithMessage("y of $where").that(point.y).isWithin(POINT_TOLERANCE).of(expectedPoint.y)
    }

    @Test
    fun documentWithoutPageLabelsIsLabeledWithPageNumbers() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val labels = session.pageLabels()
            assertThat(labels).isEqualTo(PageLabels.numbers(SmokeDocument.PAGE_COUNT))
            assertThat(labels.arePageNumbers).isTrue()
        }
    }

    @Test
    fun readsPageLabelsAsTheDocumentDefinesThem() = runTest {
        engine.openOrFail(labeled()).use { session ->
            val labels = session.pageLabels()
            assertThat(labels.ranges).containsExactlyElementsIn(PageLabelsDocument.RANGES).inOrder()
            assertThat((0 until session.info.pageCount).map { labels.label(PageIndex(it)) })
                .containsExactlyElementsIn(PageLabelsDocument.LABELS).inOrder()
        }
    }

    @Test
    fun textBlocksCoverTheTextOfEachPage() = runTest {
        engine.openOrFail(smoke()).use { session ->
            for (page in 0 until SmokeDocument.PAGE_COUNT) {
                val blocks = session.areas(PageIndex(page), PageAreaKind.TextBlocks)
                assertThat(blocks).isNotEmpty()
                assertThat(blocks.any { it.intersects(SmokeDocument.FIRST_LINE_AREA) }).isTrue()
            }
        }
    }

    @Test
    fun picturesAreImagesInTheirOwnColorsAsClipped() = runTest {
        engine.openOrFail(pictures()).use { session ->
            val found = session.areas(PageIndex(0), PageAreaKind.Pictures)
            assertWithMessage("pictures $found").that(found).hasSize(PicturesDocument.FIRST_PAGE.size)
            for ((picture, expected) in found.zip(PicturesDocument.FIRST_PAGE)) {
                assertWithMessage("pictures $found").that(picture.isNear(expected)).isTrue()
            }
        }
    }

    @Test
    fun aScanIsOnePictureOverTheWholePage() = runTest {
        engine.openOrFail(pictures()).use { session ->
            val found = session.areas(PageIndex(1), PageAreaKind.Pictures)
            assertWithMessage("pictures $found").that(found).hasSize(1)
            assertWithMessage("pictures $found").that(found.single().isNear(PicturesDocument.SCAN)).isTrue()
        }
    }

    @Test
    fun aPageWithoutImagesHasNoPictures() = runTest {
        engine.openOrFail(twoColumns()).use { session ->
            assertThat(session.areas(PageIndex(0), PageAreaKind.Pictures)).isEmpty()
        }
    }

    @Test
    fun textBlocksFollowColumns() = runTest {
        engine.openOrFail(twoColumns()).use { session ->
            val blocks = session.areas(PageIndex(0), PageAreaKind.TextBlocks)
            // No block reaches across the middle, and each column has its blocks within it.
            val message = "text blocks $blocks"
            assertWithMessage(
                message
            ).that(blocks.none { it.left < TwoColumnsDocument.MIDDLE && it.right > TwoColumnsDocument.MIDDLE }).isTrue()
            val left = blocks.filter { it.right <= TwoColumnsDocument.MIDDLE }
            val right = blocks.filter { it.left >= TwoColumnsDocument.MIDDLE }
            assertWithMessage(message).that(left).isNotEmpty()
            assertWithMessage(message).that(right).isNotEmpty()
            assertWithMessage(message).that(left.all { it in TwoColumnsDocument.LEFT_COLUMN }).isTrue()
            assertWithMessage(message).that(right.all { it in TwoColumnsDocument.RIGHT_COLUMN }).isTrue()
        }
    }

    @Test
    fun textLayoutPlacesEachCharacterOfTheText() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val layout = session.textLayout(PageIndex(0))
            assertThat(layout.text.trimEnd()).isEqualTo(SmokeDocument.PAGE_1_TEXT)
            val boxes = SmokeDocument.PAGE_1_TEXT.indices.map { layout.quad(it).bounds }
            assertThat(boxes.all { SmokeDocument.FIRST_LINE_AREA.contains(it) }).isTrue()
            for ((before, after) in boxes.zipWithNext()) {
                assertThat(before.width).isGreaterThan(0f)
                assertThat(after.left).isWithin(POINT_TOLERANCE).of(before.right)
            }
            // The place of a word is the one where searching finds it.
            val word = session.search(PageIndex(0), SearchQuery("smoke")).single().bounds
            val start = SmokeDocument.PAGE_1_TEXT.indexOf("smoke")
            assertThat(boxes[start].left).isWithin(POINT_TOLERANCE).of(word.left)
            assertThat(boxes[start + "smoke".length - 1].right).isWithin(POINT_TOLERANCE).of(word.right)
        }
    }

    @Test
    fun textLayoutHasALineOfTextForEachLineOfThePage() = runTest {
        engine.openOrFail(searchable()).use { session ->
            val layout = session.textLayout(PageIndex(0))
            val lines = layout.text.lines().map { it.trimEnd() }.filter { it.isNotEmpty() }
            assertThat(
                lines
            ).containsExactlyElementsIn(listOf(SearchDocument.CATS, SearchDocument.CAFES) + SearchDocument.WRAPPED).inOrder()
            val tops = layout.text.indices.filter { layout.text[it] == 'a' }.map { layout.quad(it).bounds.top }
            assertThat(tops).isInOrder()
        }
    }

    @Test
    fun textLayoutReadsOneColumnAfterTheOther() = runTest {
        engine.openOrFail(twoColumns()).use { session ->
            val layout = session.textLayout(PageIndex(0))
            val isLeft = layout.text.indices.filter { !layout.text[it].isWhitespace() }
                .map { layout.quad(it).bounds.right < TwoColumnsDocument.MIDDLE }
            assertThat(isLeft.first()).isTrue()
            assertThat(isLeft.last()).isFalse()
            assertWithMessage("changes of column").that(isLeft.zipWithNext().count { (before, after) -> before != after }).isEqualTo(1)
        }
    }

    /** A tagged page is read as its structure tree says, which screen readers and copied text depend on. */
    @Test
    fun textLayoutFollowsTheStructureTreeOfATaggedPage() = runTest {
        engine.openOrFail(tagged()).use { session ->
            val lines = session.textLayout(PageIndex(0)).text.lines().map { it.trim() }.filter { it.isNotEmpty() }
            assertThat(lines).containsExactlyElementsIn(TaggedDocument.PARAGRAPHS).inOrder()
        }
    }

    @Test
    fun rendersWholePageAtOnePixelPerPoint() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val size = session.pageSize(PageIndex(0))
            session.render(RenderRequest.wholePage(PageIndex(0), size, zoom = 1f)).use { pixels ->
                assertThat(pixels.width).isEqualTo(595)
                assertThat(pixels.height).isEqualTo(842)
                assertThat(pixels.rowBytes).isAtLeast(pixels.width * 4)
                assertThat(pixels.pixels.position()).isEqualTo(0)
                assertThat(pixels.pixels.remaining()).isEqualTo(pixels.rowBytes * pixels.height)
                assertThat(pixels.pixels.isReadOnly).isTrue()

                assertColorNear(pixels.argbAt(10, 10), WHITE, where = "top-left margin")
                assertColorNear(pixels.argbAt(300, 240), SmokeDocument.GREEN, where = "center of the green box")
                assertColorNear(pixels.argbAt(300, 400), WHITE, where = "below the green box")
            }
        }
    }

    @Test
    fun rendersTileAtItsOffsetWhenZoomed() = runTest {
        engine.openOrFail(smoke()).use { session ->
            // At zoom 2 the green box spans x 144..1046 and y 284..684 in page pixels.
            val inside = RenderRequest(PageIndex(0), zoom = 2f, region = PixelRegion(left = 500, top = 400, width = 64, height = 64))
            session.render(inside).use { tile ->
                assertThat(tile.width).isEqualTo(64)
                assertThat(tile.height).isEqualTo(64)
                for ((x, y) in listOf(0 to 0, 63 to 0, 0 to 63, 63 to 63, 32 to 32)) {
                    assertColorNear(tile.argbAt(x, y), SmokeDocument.GREEN, where = "($x, $y) of a tile inside the box")
                }
            }

            // A tile straddling the box's left edge at page pixel x 144: white on the left, green on the right.
            val edge = RenderRequest(PageIndex(0), zoom = 2f, region = PixelRegion(left = 128, top = 400, width = 32, height = 8))
            session.render(edge).use { tile ->
                assertColorNear(tile.argbAt(4, 4), WHITE, where = "left of the edge")
                assertColorNear(tile.argbAt(28, 4), SmokeDocument.GREEN, where = "right of the edge")
            }
        }
    }

    @Test
    fun rendersTileTouchingThePageCorner() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val size = session.pageSize(PageIndex(0))
            val zoom = 1.5f
            val region = PixelRegion(size.pixelWidth(zoom) - 16, size.pixelHeight(zoom) - 16, 16, 16)
            session.render(RenderRequest(PageIndex(0), zoom, region)).use { tile ->
                assertColorNear(tile.argbAt(0, 0), WHITE, where = "bottom-right tile")
            }
        }
    }

    @Test
    fun rejectsRegionOutsideThePage() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val size = session.pageSize(PageIndex(0))
            val zoom = 1f
            val tooWide = PixelRegion(size.pixelWidth(zoom) - 8, 0, 16, 16)
            assertThrowsSuspending<IllegalArgumentException> { session.render(RenderRequest(PageIndex(0), zoom, tooWide)).close() }
            val tooLow = PixelRegion(0, size.pixelHeight(zoom), 16, 16)
            assertThrowsSuspending<IllegalArgumentException> { session.render(RenderRequest(PageIndex(0), zoom, tooLow)).close() }
        }
    }

    @Test
    fun renderedPixelsCannotBeReadAfterClose() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val pixels = session.render(RenderRequest(PageIndex(0), 1f, PixelRegion(0, 0, 8, 8)))
            pixels.close()
            pixels.close()
            assertThrowsSuspending<IllegalStateException> { pixels.pixels }
        }
    }

    @Test
    fun concurrentCallsOnOneSessionAllSucceed() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val results = (0 until 16).map { index ->
                async(Dispatchers.Default) {
                    val page = PageIndex(index % SmokeDocument.PAGE_COUNT)
                    session.render(RenderRequest(page, zoom = 0.5f, region = PixelRegion(0, 0, 64, 64))).use { it.argbAt(5, 5) } to
                        session.text(page).trim()
                }
            }.awaitAll()
            results.forEachIndexed { index, (color, text) ->
                assertColorNear(color, WHITE, where = "request $index")
                assertThat(text).isEqualTo(if (index % 2 == 0) SmokeDocument.PAGE_1_TEXT else SmokeDocument.PAGE_2_TEXT)
            }
        }
    }

    @Test
    fun tilesRenderedInParallelMatchTheSameTilesRenderedOneByOne() = runTest {
        engine.openOrFail(smoke()).use { session ->
            // Tiles of both pages, several across the green box's edges at zoom 2, some requested twice.
            val requests = (0 until 24).map { index ->
                val page = PageIndex(index % SmokeDocument.PAGE_COUNT)
                RenderRequest(
                    page,
                    zoom = 2f,
                    region = PixelRegion(left = 96 + (index % 6) * 32, top = 260 + (index / 6) * 24, width = 48, height = 40)
                )
            }
            val oneByOne = requests.map { request -> session.render(request).use { it.bytes() } }
            val parallel = requests.map { request -> async(Dispatchers.Default) { session.render(request).use { it.bytes() } } }.awaitAll()
            requests.indices.forEach { index ->
                assertThat(parallel[index].contentEquals(oneByOne[index])).isTrue()
            }
        }
    }

    @Test
    fun cancelledRenderLeavesTheSessionUsable() = runTest {
        engine.openOrFail(smoke()).use { session ->
            val size = session.pageSize(PageIndex(0))
            val large = async(Dispatchers.Default) { session.render(RenderRequest.wholePage(PageIndex(0), size, zoom = 4f)).close() }
            large.cancel()
            large.join()
            session.render(RenderRequest(PageIndex(0), zoom = 2f, region = PixelRegion(500, 400, 16, 16))).use { tile ->
                assertColorNear(tile.argbAt(8, 8), SmokeDocument.GREEN, where = "tile rendered after a cancelled one")
            }
        }
    }

    @Test
    fun closingWhileRenderingIsSafe() = runTest {
        val session = engine.openOrFail(smoke())
        val renders = (0 until 8).map { index ->
            async(Dispatchers.Default) {
                runCatching {
                    session.render(
                        RenderRequest(PageIndex(index % SmokeDocument.PAGE_COUNT), 2f, PixelRegion(0, 0, 256, 256))
                    ).close()
                }
            }
        }
        session.close()
        renders.awaitAll().forEach { result ->
            val failure = result.exceptionOrNull()
            // A render that started before the close may finish; one that did not may only report the closed session.
            assertWithMessage("A render failed with %s", failure).that(failure == null || failure is IllegalStateException).isTrue()
        }
        engine.openOrFail(smoke()).use { assertThat(it.text(PageIndex(1)).trim()).isEqualTo(SmokeDocument.PAGE_2_TEXT) }
    }

    @Test
    fun sessionsOfTheSameSourceAreIndependent() = runTest {
        val source = smoke()
        val first = engine.openOrFail(source)
        engine.openOrFail(source).use { second ->
            first.close()
            assertThat(second.text(PageIndex(1)).trim()).isEqualTo(SmokeDocument.PAGE_2_TEXT)
        }
    }

    @Test
    fun closedSessionRejectsCallsAndCloseIsIdempotent() = runTest {
        val session = engine.openOrFail(smoke())
        session.close()
        session.close()
        assertThrowsSuspending<IllegalStateException> { session.pageSize(PageIndex(0)) }
        assertThrowsSuspending<IllegalStateException> { session.pageSizes(PageIndex(0), 1) }
        assertThrowsSuspending<IllegalStateException> { session.text(PageIndex(0)) }
        assertThrowsSuspending<IllegalStateException> { session.outline() }
        assertThrowsSuspending<IllegalStateException> { session.pageLabels() }
        assertThrowsSuspending<IllegalStateException> { session.areas(PageIndex(0), PageAreaKind.TextBlocks) }
        assertThrowsSuspending<IllegalStateException> { session.textLayout(PageIndex(0)) }
        assertThrowsSuspending<IllegalStateException> { session.areas(PageIndex(0), PageAreaKind.Pictures) }
        assertThrowsSuspending<IllegalStateException> { session.render(RenderRequest(PageIndex(0), 1f, PixelRegion(0, 0, 8, 8))).close() }
        assertThat(session.info.pageCount).isEqualTo(SmokeDocument.PAGE_COUNT)
    }

    @Test
    fun passwordIsIgnoredForUnprotectedDocument() = runTest {
        engine.openOrFail(smoke(), DocumentPassword("anything")).use { session ->
            assertThat(session.info.pageCount).isEqualTo(SmokeDocument.PAGE_COUNT)
        }
    }

    @Test
    fun protectedDocumentAsksForPassword() = runTest {
        assertThat(engine.open(protectedSmoke())).isEqualTo(OpenResult.PasswordRequired)
    }

    @Test
    fun protectedDocumentRejectsWrongPassword() = runTest {
        assertThat(engine.open(protectedSmoke(), DocumentPassword("wrong"))).isEqualTo(OpenResult.IncorrectPassword)
    }

    @Test
    fun protectedDocumentOpensWithPasswordAndReadsLikeTheOriginal() = runTest {
        engine.openOrFail(protectedSmoke(), DocumentPassword(SmokeDocument.PASSWORD)).use { session ->
            assertThat(session.info.pageCount).isEqualTo(SmokeDocument.PAGE_COUNT)
            assertThat(session.text(PageIndex(0)).trim()).isEqualTo(SmokeDocument.PAGE_1_TEXT)
            session.render(RenderRequest(PageIndex(0), 1f, PixelRegion(300, 240, 1, 1))).use { pixel ->
                assertColorNear(pixel.argbAt(0, 0), SmokeDocument.GREEN)
            }
        }
    }

    @Test
    fun damagedDocumentIsRepairedAndReadsLikeTheOriginal() = runTest {
        engine.openOrFail(damagedSmoke()).use { session ->
            assertThat(session.info.repaired).isTrue()
            assertThat(session.info.pageCount).isEqualTo(SmokeDocument.PAGE_COUNT)
            assertThat(session.text(PageIndex(0)).trim()).isEqualTo(SmokeDocument.PAGE_1_TEXT)
            session.render(RenderRequest(PageIndex(0), 1f, PixelRegion(300, 240, 1, 1))).use { pixel ->
                assertColorNear(pixel.argbAt(0, 0), SmokeDocument.GREEN)
            }
        }
    }

    @Test
    fun intactDocumentsAreNotReportedAsRepaired() = runTest {
        for (source in listOf(smoke(), labeled(), twoColumns(), contents())) {
            engine.openOrFail(source).use { session -> assertWithMessage(source.name).that(session.info.repaired).isFalse() }
        }
        engine.openOrFail(protectedSmoke(), DocumentPassword(SmokeDocument.PASSWORD)).use { session ->
            assertWithMessage("protected").that(session.info.repaired).isFalse()
        }
    }

    @Test
    fun contentThatIsNotADocumentIsUnreadable() = runTest {
        val text = ByteArraySource("notes.pdf", "These are plain-text notes, not a PDF.\n".repeat(20).encodeToByteArray())
        assertThat(engine.open(text)).isEqualTo(OpenResult.Failed(OpenFailure.Unreadable))
        assertThat(engine.open(ByteArraySource("empty.pdf", ByteArray(0)))).isEqualTo(OpenResult.Failed(OpenFailure.Unreadable))
    }

    private companion object {
        const val WHITE: Int = -0x1

        /** In points: places in links are rounded on their way through MuPDF. */
        const val POINT_TOLERANCE = 0.5f
    }

    /** Within half a point on every side: engines round where clipping meets an image. */
    private fun Rect.isNear(other: Rect): Boolean = listOf(left - other.left, top - other.top, right - other.right, bottom - other.bottom)
        .all { abs(it) <= PicturesDocument.TOLERANCE }

    private fun Rect.intersects(other: Rect): Boolean = left < other.right && right > other.left && top < other.bottom && bottom > other.top
}
