// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.accessibility.enableAccessibilityChecks
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import eu.gn33.papricot.feature.home.R as HomeR

@RunWith(AndroidJUnit4::class)
class MainActivityTest {
    @get:Rule(order = 0)
    val freshInstall = FreshInstallRule()

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun checkAccessibility() {
        composeRule.enableAccessibilityChecks()
    }

    @Test
    fun launch_showsWelcomeAndOpenButton() {
        val activity = composeRule.activity
        composeRule.onNodeWithText(activity.getString(HomeR.string.home_title)).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(HomeR.string.home_tagline)).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(HomeR.string.home_promise)).assertIsDisplayed()
        composeRule.onNodeWithText(activity.getString(HomeR.string.home_open_pdf)).assertIsDisplayed()
    }
}
