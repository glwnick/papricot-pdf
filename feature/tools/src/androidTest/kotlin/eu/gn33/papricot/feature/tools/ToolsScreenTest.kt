// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.tools

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.waitUntilExactlyOneExists
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.core.app.ActivityOptionsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.ui.READING_WIDTH
import eu.gn33.papricot.core.ui.Tool
import eu.gn33.papricot.core.ui.theme.PapricotTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.core.ui.R as UiR

/** The tools without a document open: which are offered, and what each begins with. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ToolsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val restoration = StateRestorationTester(composeRule)
    private val started = mutableListOf<Any>()
    private var hasPicker = true
    private lateinit var answer: (Uri?) -> Unit

    private val pickers = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int,
                contract: ActivityResultContract<I, O>,
                input: I,
                options: ActivityOptionsCompat?,
            ) {
                if (!hasPicker) throw ActivityNotFoundException()
                answer = { uri ->
                    @Suppress("UNCHECKED_CAST")
                    val _ = dispatchResult(requestCode, uri as O)
                }
            }
        }
    }

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    private fun show(size: DpSize = PHONE) = restoration.setContent {
        DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size)) {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides pickers) {
                PapricotTheme {
                    ToolsRoute(
                        onBack = {},
                        onMakeNew = { started += it },
                        onDocument = { uri, tool -> started += uri to tool },
                        onPickerLaunching = {},
                    )
                }
            }
        }
    }

    private fun click(tool: Tool) {
        // The list has only the tools near the screen.
        composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(context.getString(tool.title)))
        composeRule.onNodeWithText(context.getString(tool.title)).performScrollTo().performClick()
        composeRule.waitForIdle()
    }

    @Test
    fun aToolThatMakesADocumentStartsAtOnceAndTheOthersAskForOne() {
        show()
        click(Tool.Merge)
        click(Tool.PicturesToPdf)
        assertThat(started).containsExactly(Tool.Merge, Tool.PicturesToPdf).inOrder()
        started.clear()

        for (tool in Tool.entries.filterNot { it.makeNew || it.forForms }) {
            click(tool)
            assertThat(started).isEmpty()
            // Android may stop the app behind its picker.
            restoration.emulateSavedInstanceStateRestore()
            composeRule.runOnIdle { answer(URI) }
            assertThat(started).containsExactly(URI to tool)
            started.clear()
        }

        click(Tool.Details)
        composeRule.runOnIdle { answer(null) }
        assertThat(started).isEmpty()
        for (tool in Tool.entries.filter { it.forForms }) composeRule.onNodeWithText(context.getString(tool.title)).assertDoesNotExist()
    }

    @Test
    fun onATabletTheToolsStayInAColumnInTheMiddle() {
        show(TABLET)
        val row = composeRule.onNodeWithText(context.getString(Tool.Merge.title)).getUnclippedBoundsInRoot()
        row.width.assertIsEqualTo(READING_WIDTH, "width of a tool")
        row.left.assertIsEqualTo((TABLET.width - READING_WIDTH) / 2, "left edge of a tool")
        // Not with taps: a tablet's screen is shrunk to fit a phone's here, and its rows would be too small a target.
        for (tool in listOf(Tool.Merge, Tool.Details)) {
            composeRule.onNodeWithText(context.getString(tool.title)).performSemanticsAction(SemanticsActions.OnClick)
        }
        composeRule.runOnIdle { answer(URI) }
        assertThat(started).containsExactly(Tool.Merge, URI to Tool.Details).inOrder()
    }

    @Test
    fun aDeviceWithoutAPickerIsToldSo() {
        hasPicker = false
        show()
        click(Tool.Split)
        composeRule.waitUntilExactlyOneExists(hasText(context.getString(UiR.string.ui_no_picker)), TIMEOUT_MS)
        assertThat(started).isEmpty()
    }

    private companion object {
        val URI: Uri = Uri.parse("content://files/report.pdf")
        val PHONE = DpSize(360.dp, 640.dp)
        val TABLET = DpSize(1280.dp, 800.dp)
        const val TIMEOUT_MS = 10_000L
    }
}
