// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import android.security.KeyChain
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/** Certificates installed in Android itself, with Android's own screens, as a person's employer has them do. */
internal class AndroidCredentials(private val instrumentation: Instrumentation, private val app: InstalledApp) {
    /** Installs the PKCS#12 file in the test asset [asset], which [password] opens, as [NAME]. */
    fun install(asset: String, password: String) {
        // Old versions keep certificates only behind a screen lock.
        if (needsLock) app.shell("locksettings set-pin $PIN")
        val bytes = instrumentation.context.assets.open(asset).use { it.readBytes() }
        instrumentation.context.startActivity(
            KeyChain.createInstallIntent().putExtra(KeyChain.EXTRA_PKCS12, bytes).putExtra(KeyChain.EXTRA_NAME, NAME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        checkNotNull(find(By.pkg(INSTALLER).clazz("android.widget.EditText"))) { "Android asks for no password" }.text = password
        // The password, what the certificate is for (on newer versions), then its name.
        repeat(MAX_SCREENS) {
            if (!app.device.wait(Until.hasObject(By.pkg(INSTALLER)), NEXT_SCREEN_MS)) return
            checkNotNull(find(By.pkg(INSTALLER).res("android", "button1"))) { "Android's screen has no button to go on" }.click()
            val _ = app.device.wait(Until.gone(By.pkg(INSTALLER)), NEXT_SCREEN_MS)
        }
        check(!app.device.hasObject(By.pkg(INSTALLER))) { "Android did not install the certificate" }
    }

    /** Chooses the only certificate there is, as Android asks which one the app may use. */
    fun choose() {
        checkNotNull(find(By.pkg(CHOOSER).text(NAME))) { "Android does not offer the certificate" }.click()
        checkNotNull(find(By.pkg(CHOOSER).res("android", "button1").enabled(true))) { "It cannot be chosen" }.click()
    }

    /** Removes the screen lock, and with it, where one was needed, the certificates. */
    fun clear() {
        if (needsLock) app.shell("locksettings clear --old $PIN")
    }

    private val needsLock get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.R

    private fun find(selector: BySelector): UiObject2? =
        app.device.wait(Until.findObject(selector), TIMEOUT_MS)

    companion object {
        /** Under which Android keeps the certificate. */
        const val NAME = "papricot-test"
        private const val INSTALLER = "com.android.certinstaller"
        private const val CHOOSER = "com.android.keychain"
        private const val PIN = "2580"
        private const val MAX_SCREENS = 4
        private const val TIMEOUT_MS = 10_000L

        /** Longer than one of Android's screens takes to follow another. */
        private const val NEXT_SCREEN_MS = 2_000L
    }
}
