// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.e2e

import android.annotation.SuppressLint
import android.app.Instrumentation
import android.content.Intent
import android.content.res.Resources
import android.graphics.Bitmap
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/** The installed app, driven from outside its process as a user and Android do, so tests can stop and start it. */
internal class InstalledApp(private val instrumentation: Instrumentation) {
    val device: UiDevice = UiDevice.getInstance(instrumentation)

    /** The app's own words and pictures. */
    val resources: Resources = instrumentation.context.packageManager.getResourcesForApplication(PACKAGE)

    /** As after installing: no recent documents, no permissions kept. Stops the app too. */
    fun clear() {
        shell("pm clear $PACKAGE")
    }

    /** Starts the app afresh, at home. */
    fun start() = launch(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

    /** Returns to the app as tapping its launcher icon does: to the screen it was left at, if Android kept it. */
    fun resume() = launch(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    private fun launch(flags: Int) {
        val launch = checkNotNull(instrumentation.context.packageManager.getLaunchIntentForPackage(PACKAGE)) { "$PACKAGE is not installed" }
        instrumentation.context.startActivity(launch.setFlags(flags))
    }

    /** Stops the app at once, whatever it is doing, and forgets its screens. */
    fun forceStop() {
        shell("am force-stop $PACKAGE")
        check(device.wait(Until.gone(By.pkg(PACKAGE)), TIMEOUT_MS)) { "The app did not stop" }
        check(processId().isBlank()) { "The app's process is still running" }
    }

    /** Leaves the app and stops its process as Android does when it needs the memory: its screens can come back. */
    fun leaveAndKill() {
        device.pressHome()
        check(device.wait(Until.gone(By.pkg(PACKAGE)), TIMEOUT_MS)) { "The app is still on screen" }
        // Android spares an app it still counts as in front, for a moment after it left the screen.
        val deadline = System.nanoTime() + TIMEOUT_MS * NANOS_PER_MS
        while (processId().isNotBlank()) {
            check(System.nanoTime() < deadline) { "Android did not stop the app's process" }
            shell("am kill $PACKAGE")
            Thread.sleep(POLL_MS)
        }
    }

    private fun processId() = shell("pidof $PACKAGE")

    /** Waits until the app's process has ended on its own, as when Android deleted its data. */
    fun waitUntilEnded() {
        val deadline = System.nanoTime() + TIMEOUT_MS * NANOS_PER_MS
        while (processId().isNotBlank()) {
            check(System.nanoTime() < deadline) { "The app's process is still running" }
            Thread.sleep(POLL_MS)
        }
    }

    /**
     * Makes the app crash as an uncaught error in its main thread would (`am crash`), and waits until its process is
     * gone. Android may say so in a dialog, which is closed.
     */
    fun crash() {
        shell("am crash $PACKAGE")
        val deadline = System.nanoTime() + TIMEOUT_MS * NANOS_PER_MS
        while (processId().isNotBlank()) {
            check(System.nanoTime() < deadline) { "The app did not crash" }
            Thread.sleep(POLL_MS)
        }
        device.wait(Until.findObject(By.res("android", "aerr_close")), DIALOG_TIMEOUT_MS)?.click()
    }

    /** Waits for an element of the app matching [selector]. */
    fun find(selector: BySelector): UiObject2 =
        checkNotNull(device.wait(Until.findObject(selector.pkg(PACKAGE)), TIMEOUT_MS)) { "Not shown: $selector" }

    /** Whether the app shows an element matching [selector] now. */
    fun shows(selector: BySelector): Boolean = device.hasObject(selector.pkg(PACKAGE))

    /** The app's own text, so tests follow its wording. */
    @SuppressLint("DiscouragedApi")
    fun string(name: String, vararg values: Any): String {
        val id = resources.getIdentifier(name, "string", PACKAGE)
        check(id != 0) { "The app has no string $name" }
        return resources.getString(id, *values)
    }

    /** The screen once it has settled, with pixels that can be read. */
    fun screenshot(): Bitmap {
        device.waitForIdle()
        return checkNotNull(instrumentation.uiAutomation.takeScreenshot()).copy(Bitmap.Config.ARGB_8888, false)
    }

    /** Runs [command] as the shell user, as `adb shell` does, and returns what it wrote. */
    fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.readBytes().decodeToString()
        }

    private companion object {
        const val PACKAGE = APP_PACKAGE
        const val TIMEOUT_MS = 20_000L
        const val POLL_MS = 200L
        const val DIALOG_TIMEOUT_MS = 2_000L
        const val NANOS_PER_MS = 1_000_000L
    }
}

/**
 * Scrolls the app's list down until an element matching [selector] shows, and returns it. The list says it stands at its end
 * before Android knows of the rows there, so those are waited for. What shows already needs no list.
 */
internal fun InstalledApp.scrolledTo(selector: BySelector): UiObject2 =
    device.findObject(selector) ?: find(By.scrollable(true)).scrollUntil(Direction.DOWN, Until.findObject(selector)) ?: find(selector)

/** The element described as [description] once it stands still, so a tap does not land where it was. */
internal fun InstalledApp.findStill(description: String): UiObject2 {
    val deadline = System.nanoTime() + STILL_TIMEOUT_NS
    var place = find(By.desc(description)).visibleBounds
    while (true) {
        // Longer than a few frames, in which what is moving has moved.
        Thread.sleep(STILL_MS)
        val found = find(By.desc(description))
        val now = found.visibleBounds
        if (now == place) return found
        check(System.nanoTime() < deadline) { "$description keeps moving" }
        place = now
    }
}

private const val STILL_MS = 100L
private const val STILL_TIMEOUT_NS = 20_000_000_000L

private const val APP_PACKAGE = "eu.gn33.papricot"

/** The app's plural [name] for [count]. */
@SuppressLint("DiscouragedApi")
internal fun InstalledApp.plural(name: String, count: Int): String {
    val id = resources.getIdentifier("$APP_PACKAGE:plurals/$name", null, null)
    check(id != 0) { "The app has no plural $name" }
    return resources.getQuantityString(id, count, count)
}

/** Where the shared Download folder is, as the shell sees it. */
internal const val DOWNLOADS = "/storage/emulated/0/Download"

/** Deletes [name] from Downloads; Android lists what the shell deleted for as long as it is not told to look again. */
internal fun InstalledApp.deleteFromDownloads(name: String) {
    shell("rm -rf $DOWNLOADS/$name")
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        shell("content call --uri content://media/external/file --method scan_file --arg $DOWNLOADS/$name")
    }
}
