// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager

/** An app the reader installed that does something with text, such as translating it, and what it calls that. */
internal data class TextApp(val label: String, val component: ComponentName)

private val processText get() = Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain")

/** The apps that offer to do something with a selected text (the manifest asks to see them), by name. */
internal fun Context.textApps(): List<TextApp> =
    packageManager.queryIntentActivities(processText, 0).map { it.activityInfo to it.loadLabel(packageManager).toString() }
        .filter { (activity, label) -> label.isNotBlank() && activity.packageName != packageName && canStart(activity) }
        .map { (activity, label) -> TextApp(label, ComponentName(activity.packageName, activity.name)) }
        .sortedBy { it.label.lowercase() }

private fun Context.canStart(activity: ActivityInfo): Boolean =
    activity.exported && (activity.permission == null || checkSelfPermission(activity.permission) == PackageManager.PERMISSION_GRANTED)

/** Opens [app] with [text]; false if it is gone or lets no other app start it. */
internal fun Context.send(text: String, app: TextApp): Boolean = start(
    processText.setComponent(app.component)
        .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
        .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true),
)

/** Lets the reader choose an app to send [text] with. */
internal fun Context.share(text: String): Boolean =
    start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))

/** Starts [intent] of another app; false if there is none for it, or it lets no other app start it. */
internal fun Context.start(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (expected: ActivityNotFoundException) {
    false
} catch (expected: SecurityException) {
    false
}
