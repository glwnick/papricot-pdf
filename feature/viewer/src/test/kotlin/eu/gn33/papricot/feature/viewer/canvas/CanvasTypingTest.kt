// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.LineEnding
import eu.gn33.papricot.core.model.PageFont
import eu.gn33.papricot.core.model.PageSize
import eu.gn33.papricot.core.model.PageTextStyle
import eu.gn33.papricot.core.model.Point
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.model.TextAlignment
import org.junit.Test

class CanvasTypingTest {
    @Test
    fun aTapOpensABoxFromThereTowardsThePagesEndAsWideAsItsRoomThere() {
        val typing = typing(TextBoxKind.Box)
        val room = typing.roomFor(LETTER, Point(100f, 300f), rightToLeft = false)
        assertThat(room.left).isEqualTo(100f)
        assertThat(room.right).isEqualTo(316f)
        // One line high, around the tap.
        assertThat(room.top).isEqualTo(300f - STYLE.lineBoxHeight / 2)
        assertThat(room.height).isWithin(0.001f).of(STYLE.lineBoxHeight)
        // Near the page's end, it ends at its margin.
        assertThat(typing.roomFor(LETTER, Point(500f, 300f), rightToLeft = false).right).isEqualTo(LETTER.width - 36f)
    }

    @Test
    fun textWrittenRightToLeftGoesFromTheTapTowardsThePagesLeft() {
        val typing = typing(TextBoxKind.Box)
        val room = typing.roomFor(LETTER, Point(500f, 300f), rightToLeft = true)
        assertThat(room.right).isEqualTo(500f)
        assertThat(room.left).isEqualTo(284f)
        assertThat(typing.roomFor(LETTER, Point(100f, 300f), rightToLeft = true).left).isEqualTo(36f)
    }

    @Test
    fun aTappedDraftsRoomIsTheOneItsTextGoesInAndTheLayoutsWhileItHasNone() {
        val typing = typing(TextBoxKind.Box)
        val at = Point(300f, 300f)
        val leftToRight = typing.roomFor(LETTER, at, rightToLeft = false)
        val rightToLeft = typing.roomFor(LETTER, at, rightToLeft = true)
        val draft = TextBoxDraft(0, TextBoxKind.Box, STYLE, TextBoxRoom(leftToRight, rightToLeft), layoutRightToLeft = true)
        assertThat(draft.room()).isEqualTo(rightToLeft)
        assertThat(draft.keeps()).isEqualTo(KeptSide.Right)
        draft.text.edit { replace(0, length, "Note") }
        assertThat(draft.room()).isEqualTo(leftToRight)
        assertThat(draft.keeps()).isEqualTo(KeptSide.Left)
        draft.text.edit { replace(0, length, "שלום") }
        assertThat(draft.room()).isEqualTo(rightToLeft)
        assertThat(draft.keeps()).isEqualTo(KeptSide.Right)
    }

    @Test
    fun aCalloutsBoxKeepsTheSideTowardsWhatItPointsToWhicheverWayItsTextGoes() {
        val room = Rect(36f, 300f, 250f, 316f)
        val draft = TextBoxDraft(0, TextBoxKind.Callout, STYLE, TextBoxRoom(room, keptSide = true), Point(400f, 100f))
        draft.text.edit { replace(0, length, "Note") }
        assertThat(draft.keeps()).isEqualTo(KeptSide.Right)
        assertThat(draft.room()).isEqualTo(room)
    }

    @Test
    fun aBoxStaysOnItsPageAndHasRoomForAWordAtItsEdge() {
        val typing = typing(TextBoxKind.Box)
        val atCorner = typing.roomFor(LETTER, Point(LETTER.width, LETTER.height), rightToLeft = false)
        assertThat(atCorner.bottom).isEqualTo(LETTER.height)
        assertThat(atCorner.right).isAtMost(LETTER.width)
        assertThat(atCorner.width).isAtLeast(48f)
        assertThat(typing.roomFor(LETTER, Point(0f, 0f), rightToLeft = true).top).isEqualTo(0f)
        assertThat(typing.roomFor(LETTER, Point(0f, 0f), rightToLeft = true).width).isAtLeast(48f)
    }

    @Test
    fun aDragAcrossOpensABoxAsWideAsTheDrag() {
        val typing = typing(TextBoxKind.Box)
        for (rightToLeft in listOf(false, true)) {
            val room = typing.roomFor(LETTER, Point(400f, 200f), rightToLeft, Point(150f, 210f))
            assertThat(room).isEqualTo(Rect(150f, 200f, 400f, 200f + STYLE.lineBoxHeight))
        }
        // Too short a drag is a tap.
        assertThat(typing.roomFor(LETTER, Point(400f, 200f), rightToLeft = false, Point(380f, 260f)).left).isEqualTo(400f)
    }

    @Test
    fun aCalloutsBoxGoesOnTheSideOfItsDragAwayFromWhatItPointsTo() {
        val typing = typing(TextBoxKind.Callout)
        val right = typing.calloutRoomFor(LETTER, Point(100f, 100f), Point(250f, 300f))
        assertThat(right.left).isEqualTo(250f)
        assertThat(right.right).isEqualTo(466f)
        val left = typing.calloutRoomFor(LETTER, Point(400f, 100f), Point(250f, 300f))
        assertThat(left.right).isEqualTo(250f)
        assertThat(left.left).isEqualTo(36f)
    }

    @Test
    fun aCalloutsLineMeetsItsBoxOnTheWayToItsCenterAsMuPdfDrawsIt() {
        val box = Rect(100f, 100f, 300f, 140f)
        // Straight above and to the left: on the edge facing it.
        assertThat(calloutEnd(box, Point(200f, 20f))).isEqualTo(Point(200f, 100f))
        assertThat(calloutEnd(box, Point(20f, 120f))).isEqualTo(Point(100f, 120f))
        // From below left, along the line to the center (200, 120): it crosses the bottom edge at x = 140.
        val end = calloutEnd(box, Point(0f, 220f))
        assertThat(end.y).isEqualTo(140f)
        assertThat(end.x).isWithin(0.01f).of(160f)
        // Inside, the line goes to the center.
        assertThat(calloutEnd(box, Point(150f, 110f))).isEqualTo(Point(200f, 120f))
    }

    @Test
    fun aCalloutsLineLooksLikeALineFromWhatItPointsToEndingInItsEnding() {
        val look =
            calloutLook(Rect(100f, 100f, 300f, 140f), Point(200f, 20f), STYLE.copy(borderWidth = 2f, ending = LineEnding.ClosedArrow))
        assertThat(look.kind).isEqualTo(AnnotationKind.Line)
        assertThat(checkNotNull(look.line).start).isEqualTo(Point(200f, 20f))
        assertThat(checkNotNull(look.line).end).isEqualTo(Point(200f, 100f))
        assertThat(look.lineStart).isEqualTo(LineEnding.ClosedArrow)
        assertThat(look.borderWidth).isEqualTo(2f)
        assertThat(look.color).isEqualTo(RED)
    }

    @Test
    fun aDraftWritesItsTextFittedFromTheSideItStartsOnWithItsStyle() {
        val draft = TextBoxDraft(0, TextBoxKind.Box, STYLE.copy(fill = YELLOW), TextBoxRoom(Rect(100f, 300f, 316f, 316f)))
        draft.text.edit { replace(0, length, "Check this\r\n") }
        draft.size = PageSize(60f, 18f)
        val content = checkNotNull(draft.content("Ana"))
        assertThat(content.kind).isEqualTo(AnnotationKind.FreeText)
        // Trailing space and lines are left out.
        assertThat(content.text).isEqualTo("Check this")
        assertThat(content.author).isEqualTo("Ana")
        assertThat(content.color).isEqualTo(RED)
        assertThat(content.interiorColor).isEqualTo(YELLOW)
        assertThat(content.fontSize).isEqualTo(STYLE.fontSize)
        assertThat(content.callout).isNull()
        assertThat(content.lineStart).isEqualTo(LineEnding.None)
        // From the shown box's left, a little wider than it for the font's own widths, within the room.
        assertThat(content.bounds.left).isEqualTo(100f)
        assertThat(content.bounds.right).isGreaterThan(160f)
        assertThat(content.bounds.right).isAtMost(316f)
        assertThat(content.bounds.top).isEqualTo(300f)
    }

    @Test
    fun aRightToLeftDraftKeepsItsRightSide() {
        val draft = TextBoxDraft(0, TextBoxKind.Box, STYLE, TextBoxRoom(Rect(100f, 300f, 316f, 316f)))
        draft.text.edit { replace(0, length, "שלום") }
        draft.size = PageSize(36f, 18f)
        val bounds = checkNotNull(draft.content("")).bounds
        assertThat(bounds.right).isEqualTo(316f)
        assertThat(bounds.left).isLessThan(280f)
        assertThat(bounds.left).isAtLeast(100f)
    }

    @Test
    fun aCalloutDraftPointsWhereItWasDraggedFromWithItsEnding() {
        val draft =
            TextBoxDraft(
                1,
                TextBoxKind.Callout,
                STYLE.copy(borderWidth = 1f, ending = LineEnding.OpenArrow),
                TextBoxRoom(Rect(250f, 300f, 466f, 320f)),
                callout = Point(100f, 100f),
            )
        draft.text.edit { replace(0, length, "See") }
        val content = checkNotNull(draft.content(""))
        assertThat(content.callout).isEqualTo(Point(100f, 100f))
        assertThat(content.lineStart).isEqualTo(LineEnding.OpenArrow)
        assertThat(content.borderWidth).isEqualTo(1f)
    }

    @Test
    fun textOnThePageKeepsTheSideItsLinesStandAt() {
        val typing = typing(TextBoxKind.Page)
        val at = Point(300f, 300f)
        val rooms = TextBoxRoom(
            typing.roomFor(LETTER, at, rightToLeft = false),
            typing.roomFor(LETTER, at, rightToLeft = true),
            centered = typing.centeredRoomFor(LETTER, at),
        )
        fun draft(text: String, alignment: TextAlignment) =
            TextBoxDraft(0, TextBoxKind.Page, STYLE.copy(page = PageTextStyle(alignment = alignment)), rooms).apply {
                this.text.edit { replace(0, length, text) }
            }
        for ((text, alignment) in listOf("abc" to TextAlignment.Start, "שלום" to TextAlignment.End)) {
            val draft = draft(text, alignment)
            assertThat(draft.keeps()).isEqualTo(KeptSide.Left)
            assertThat(draft.room().left).isEqualTo(at.x)
        }
        for ((text, alignment) in listOf("abc" to TextAlignment.End, "שלום" to TextAlignment.Start)) {
            val draft = draft(text, alignment)
            assertThat(draft.keeps()).isEqualTo(KeptSide.Right)
            assertThat(draft.room().right).isEqualTo(at.x)
        }
        val centered = draft("abc", TextAlignment.Center)
        assertThat(centered.keeps()).isEqualTo(KeptSide.Middle)
        assertThat((centered.room().left + centered.room().right) / 2).isWithin(0.01f).of(at.x)
        centered.size = PageSize(40f, 17f)
        val content = checkNotNull(centered.content("Ana"))
        assertThat((content.bounds.left + content.bounds.right) / 2).isWithin(0.01f).of(at.x)
        assertThat(content.kind).isEqualTo(AnnotationKind.PageText)
        assertThat(content.author).isEmpty()
    }

    @Test
    fun anAlignmentChosenWhileWritingMovesTheBoxAtOnce() {
        val rooms = TextBoxRoom(Rect(300f, 300f, 516f, 317f), Rect(84f, 300f, 300f, 317f), centered = Rect(192f, 300f, 408f, 317f))
        val draft = TextBoxDraft(0, TextBoxKind.Page, STYLE.copy(page = PageTextStyle()), rooms)
        draft.text.edit { replace(0, length, "abc") }
        draft.size = PageSize(40f, 17f)
        assertThat(draft.shown()).isEqualTo(Rect(300f, 300f, 340f, 317f))
        fun shown(alignment: TextAlignment) = draft.shown(STYLE.copy(page = PageTextStyle(alignment = alignment)))
        assertThat(shown(TextAlignment.End)).isEqualTo(Rect(260f, 300f, 300f, 317f))
        assertThat(shown(TextAlignment.Center)).isEqualTo(Rect(280f, 300f, 320f, 317f))
    }

    @Test
    fun textInAFontOnlyTheEngineOpensHasAllItsRoom() {
        val style = STYLE.copy(page = PageTextStyle(PageFont.Added("0a1b")))
        val draft = TextBoxDraft(0, TextBoxKind.Page, style, TextBoxRoom(Rect(100f, 300f, 316f, 316f)))
        draft.text.edit { replace(0, length, "Wide") }
        draft.size = PageSize(30f, 17f)
        assertThat(checkNotNull(draft.content("")).bounds.right).isEqualTo(316f)
    }

    @Test
    fun aDraftWithNothingButSpaceWritesNothing() {
        val draft = TextBoxDraft(0, TextBoxKind.Box, STYLE, TextBoxRoom(Rect(100f, 300f, 316f, 316f)))
        assertThat(draft.content("")).isNull()
        draft.text.edit { replace(0, length, " \n\t ") }
        assertThat(draft.content("")).isNull()
    }

    @Test
    fun theDirectionOfTextIsThatOfItsFirstCharacterWithOne() {
        assertThat(startsRightToLeft("12 שלום abc")).isTrue()
        assertThat(startsRightToLeft("(مرحبا)")).isTrue()
        assertThat(startsRightToLeft("abc ש")).isFalse()
        assertThat(startsRightToLeft("日本")).isFalse()
        assertThat(startsRightToLeft("12 - 3")).isNull()
        assertThat(startsRightToLeft("")).isNull()
    }

    private fun typing(kind: TextBoxKind) = CanvasTyping(kind, STYLE, null, emptyList(), rightToLeft = false, NOT_PLACING)

    private companion object {
        const val RED = 0xD32F2F
        const val YELLOW = 0xFFEB3B
        val STYLE = TextBoxStyle(color = RED, opacity = 1f, fontSize = 12f)
        val LETTER = PageSize(612f, 792f)

        val NOT_PLACING = object : TextBoxPlacing {
            override fun open(draft: TextBoxDraft) = Unit

            override fun finish() = Unit

            override fun tappedCallout() = Unit
        }
    }
}
