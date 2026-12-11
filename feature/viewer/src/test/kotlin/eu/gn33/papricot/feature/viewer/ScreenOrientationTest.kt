// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.view.Surface
import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.settings.OrientationLock
import org.junit.Test

class ScreenOrientationTest {
    @Test
    fun aPhoneLocksTheWayItIsHeld() {
        // A phone is portrait at rotation 0, landscape at 90 (turned left) and 270 (turned right), upside down at 180.
        assertThat(ScreenOrientation.lockFor(Configuration.ORIENTATION_PORTRAIT, Surface.ROTATION_0)).isEqualTo(OrientationLock.Portrait)
        assertThat(ScreenOrientation.lockFor(Configuration.ORIENTATION_LANDSCAPE, Surface.ROTATION_90))
            .isEqualTo(OrientationLock.Landscape)
        assertThat(ScreenOrientation.lockFor(Configuration.ORIENTATION_PORTRAIT, Surface.ROTATION_180))
            .isEqualTo(OrientationLock.ReversePortrait)
        assertThat(ScreenOrientation.lockFor(Configuration.ORIENTATION_LANDSCAPE, Surface.ROTATION_270))
            .isEqualTo(OrientationLock.ReverseLandscape)
    }

    @Test
    fun aTabletThatIsLandscapeByNatureLocksTheWayItIsHeld() {
        assertThat(ScreenOrientation.lockFor(Configuration.ORIENTATION_LANDSCAPE, Surface.ROTATION_0))
            .isEqualTo(OrientationLock.Landscape)
        // Turned a quarter, such a device shows portrait, upside down from the other quarter.
        assertThat(ScreenOrientation.lockFor(Configuration.ORIENTATION_PORTRAIT, Surface.ROTATION_90)).isEqualTo(OrientationLock.Portrait)
        assertThat(ScreenOrientation.lockFor(Configuration.ORIENTATION_PORTRAIT, Surface.ROTATION_270))
            .isEqualTo(OrientationLock.ReversePortrait)
    }

    @Test
    fun eachLockAsksAndroidForItsOrientation() {
        assertThat(OrientationLock.entries.map(ScreenOrientation::requested)).containsExactly(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
        ).inOrder()
    }

    @Test
    fun largeScreensFromAndroid16CannotBeLocked() {
        assertThat(ScreenOrientation.canLock(sdk = 28, smallestWidthDp = 800, multiWindow = false)).isTrue()
        assertThat(ScreenOrientation.canLock(sdk = 35, smallestWidthDp = 800, multiWindow = false)).isTrue()
        assertThat(ScreenOrientation.canLock(sdk = 36, smallestWidthDp = 599, multiWindow = false)).isTrue()
        assertThat(ScreenOrientation.canLock(sdk = 36, smallestWidthDp = 600, multiWindow = false)).isFalse()
        assertThat(ScreenOrientation.canLock(sdk = 37, smallestWidthDp = 840, multiWindow = false)).isFalse()
    }

    @Test
    fun aWindowThatSharesTheScreenCannotBeLocked() {
        // Its shape is not how the device is held, and Android ignores the orientation it asks for.
        assertThat(ScreenOrientation.canLock(sdk = 28, smallestWidthDp = 411, multiWindow = true)).isFalse()
        assertThat(ScreenOrientation.canLock(sdk = 37, smallestWidthDp = 411, multiWindow = true)).isFalse()
    }
}
