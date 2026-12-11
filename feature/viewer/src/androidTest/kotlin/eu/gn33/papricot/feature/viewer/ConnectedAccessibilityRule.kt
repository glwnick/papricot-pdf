// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.rules.ExternalResource

/**
 * Connects the accessibility service through which a test reads the accessibility tree, and waits until the app sees
 * accessibility on. Give it a lower order than the rule that starts the activity: connected while the activity's window
 * was taking focus, Android 9 sometimes never learned which window is active, and `rootInActiveWindow` stayed null
 * (about 1 run in 20).
 */
class ConnectedAccessibilityRule : ExternalResource() {
    override fun before() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.uiAutomation
        val accessibility = checkNotNull(instrumentation.targetContext.getSystemService(AccessibilityManager::class.java))
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MS
        while (!accessibility.isEnabled) {
            check(SystemClock.uptimeMillis() < deadline) { "Accessibility did not turn on" }
            SystemClock.sleep(POLL_MS)
        }
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
        const val POLL_MS = 20L
    }
}
