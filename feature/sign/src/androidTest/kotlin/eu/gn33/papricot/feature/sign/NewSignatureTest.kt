// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.sign

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.storage.SignatureKind
import eu.gn33.papricot.core.storage.StampPicture
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import eu.gn33.papricot.core.ui.R as UiR

/** Making a signature by drawing, typing and importing it, and the picture each way makes. */
@RunWith(AndroidJUnit4::class)
class NewSignatureTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val draft = SignatureDraft(CoroutineScope(Dispatchers.Main))
    private var saves = 0

    private fun show() = composeRule.setContent {
        PapricotTheme { NewSignatureScreen(draft, onSave = { saves++ }, onBack = {}) }
    }

    private fun text(id: Int) = context.getString(id)

    @Test
    fun aDrawnSignatureIsWhatWasDrawnCroppedOnATransparentBackground() {
        show()
        composeRule.onNodeWithText(text(R.string.sign_save)).assertIsNotEnabled()

        draw(from = Offset(0.2f, 0.3f), to = Offset(0.8f, 0.7f))
        composeRule.onNodeWithText(text(R.string.sign_save)).assertIsEnabled().performClick()

        assertThat(saves).isEqualTo(1)
        val picture = bitmap()
        val pad = composeRule.onNodeWithTag(PAD_TAG).fetchSemanticsNode().size
        val drawn = (0.6f * pad.width) / (0.4f * pad.height)
        assertThat(picture.width.toFloat() / picture.height).isWithin(drawn * 0.1f).of(drawn)
        assertThat(maxOf(picture.width, picture.height)).isIn(SignaturePictures.MAX_SIDE - 2..SignaturePictures.MAX_SIDE + 1)
        // From the top left to the bottom right, and clear beside the line.
        assertThat(Color.alpha(picture.getPixel(picture.width / 2, picture.height / 2))).isEqualTo(255)
        assertThat(Color.alpha(picture.getPixel(picture.width - 3, 3))).isEqualTo(0)
        assertThat(Color.alpha(picture.getPixel(3, picture.height - 3))).isEqualTo(0)
    }

    @Test
    fun strokesCanBeUndoneClearedAndColoredAgain() {
        show()
        draw(Offset(0.2f, 0.2f), Offset(0.4f, 0.8f))
        draw(Offset(0.6f, 0.2f), Offset(0.8f, 0.8f))
        assertThat(draft.strokes).hasSize(2)

        composeRule.onNodeWithText(text(UiR.string.ui_undo)).performClick()
        assertThat(draft.strokes).hasSize(1)
        composeRule.onNodeWithContentDescription(text(R.string.sign_ink_blue)).performClick().assertIsSelected()
        val picture = bitmap()
        assertThat(picture.getPixel(picture.width / 2, picture.height / 2) and 0xFFFFFF).isEqualTo(InkColor.Blue.rgb)

        composeRule.onNodeWithText(text(R.string.sign_clear)).performClick()
        assertThat(draft.strokes).isEmpty()
        composeRule.onNodeWithText(text(R.string.sign_save)).assertIsNotEnabled()
    }

    @Test
    fun typedInitialsAreWrittenInTheChosenHandwriting() {
        show()
        composeRule.onNodeWithText(text(R.string.sign_kind_initials)).performClick()
        composeRule.onNodeWithText(text(R.string.sign_type)).performClick()
        composeRule.onNodeWithText(text(R.string.sign_type_label)).performTextInput("ȘĂ")
        val first = bitmap()

        val font = hasContentDescription(Handwriting.Caveat.title)
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription(Handwriting.Caveat.title))
        composeRule.onNode(font).performClick().assertIsSelected()

        assertThat(draft.kind).isEqualTo(SignatureKind.Initials)
        val second = bitmap()
        assertThat(first.sameAs(second)).isFalse()
        assertThat(Color.alpha(second.getPixel(0, 0))).isEqualTo(0)
        assertThat(inkShare(second)).isGreaterThan(0.02f)
    }

    @Test
    fun namesInOtherScriptsAreWrittenToo() {
        for (name in listOf("Мария", "נועה", "سارة", "山田太郎", "😀")) {
            draft.way = SignatureWay.Type
            draft.type(name)
            assertThat(inkShare(bitmap())).isGreaterThan(0.02f)
        }
    }

    @Test
    fun aPhotoOfASignatureLosesItsPaper() {
        show()
        composeRule.onNodeWithText(text(R.string.sign_picture)).performClick()
        composeRule.onNodeWithText(text(R.string.sign_picture_hint)).assertIsDisplayed()

        composeRule.runOnUiThread { draft.usePicture(context.contentResolver, photo(withInk = true)) }
        composeRule.waitUntil(TIMEOUT_MS) { !draft.reading }

        composeRule.onNodeWithContentDescription(text(R.string.sign_picture_found)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.sign_save)).assertIsEnabled()
        val picture = bitmap()
        assertThat(picture.width).isIn(395..415)
        assertThat(Color.alpha(picture.getPixel(picture.width / 2, 0))).isEqualTo(0)
    }

    @Test
    fun aPictureStillBeingReadIsNotLostWhenTheStrengthChanges() {
        composeRule.runOnUiThread { draft.usePicture(context.contentResolver, photo(withInk = true)) }
        composeRule.waitUntil(TIMEOUT_MS) { !draft.reading }
        assertThat(draft.found).isNotNull()

        // What is read comes back on this thread, so the strength changes before it.
        composeRule.runOnUiThread {
            draft.usePicture(context.contentResolver, photo(withInk = false))
            draft.changeStrength(0.7f)
        }
        composeRule.waitUntil(TIMEOUT_MS) { !draft.reading }
        assertThat(draft.found).isNull()
        assertThat(draft.problem).isEqualTo(R.string.sign_picture_empty)
        assertThat(draft.strength).isEqualTo(0.7f)
    }

    @Test
    fun aPictureWithoutASignatureAndOneThatCannotBeReadSaySo() {
        show()
        composeRule.onNodeWithText(text(R.string.sign_picture)).performClick()
        composeRule.runOnUiThread { draft.usePicture(context.contentResolver, photo(withInk = false)) }
        composeRule.waitUntil(TIMEOUT_MS) { !draft.reading }
        composeRule.onNodeWithText(text(R.string.sign_picture_empty)).assertIsDisplayed()
        composeRule.onNodeWithText(text(R.string.sign_save)).assertIsNotEnabled()

        val broken = File(context.cacheDir, "broken.png").apply { writeText("Not a picture") }
        composeRule.runOnUiThread { draft.usePicture(context.contentResolver, Uri.fromFile(broken)) }
        composeRule.waitUntil(TIMEOUT_MS) { !draft.reading }
        composeRule.onNodeWithText(text(R.string.sign_picture_unreadable)).assertIsDisplayed()
    }

    /** Draws a line on the pad between two places given as shares of it. */
    private fun draw(from: Offset, to: Offset) {
        val before = draft.strokes.size
        composeRule.onNodeWithTag(PAD_TAG).performTouchInput {
            down(Offset(from.x * width, from.y * height))
            for (step in 1..STEPS) {
                val share = step / STEPS.toFloat()
                moveTo(Offset((from.x + (to.x - from.x) * share) * width, (from.y + (to.y - from.y) * share) * height))
            }
            up()
        }
        composeRule.waitUntil(TIMEOUT_MS) { draft.strokes.size == before + 1 }
    }

    private fun bitmap(): Bitmap {
        composeRule.waitForIdle()
        val picture: StampPicture = checkNotNull(runBlocking { draft.picture(context) })
        return BitmapFactory.decodeByteArray(picture.bytes, 0, picture.bytes.size).also {
            assertThat(it.width to it.height).isEqualTo(picture.width to picture.height)
        }
    }

    private fun inkShare(bitmap: Bitmap): Float {
        val pixels = IntArray(
            bitmap.width * bitmap.height
        ).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
        return pixels.count { Color.alpha(it) > 128 } / pixels.size.toFloat()
    }

    /** A photo of paper, a line of ink on it or not. */
    private fun photo(withInk: Boolean): Uri {
        val bitmap = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(228, 222, 210)) }
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 40, 90)
            strokeWidth = 9f
        }
        if (withInk) Canvas(bitmap).drawLine(200f, 280f, 600f, 330f, pen)
        val file = File(context.cacheDir, "photo-$withInk.jpg")
        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
        return Uri.fromFile(file)
    }

    private companion object {
        const val STEPS = 12
        const val TIMEOUT_MS = 10_000L
    }
}
