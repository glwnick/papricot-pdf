// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.settings

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import eu.gn33.papricot.core.ui.ExternalLinkDialog
import eu.gn33.papricot.core.ui.LinkRow
import eu.gn33.papricot.core.ui.ListScreen
import eu.gn33.papricot.core.ui.screenMargin
import eu.gn33.papricot.core.ui.sectionHeading
import kotlinx.coroutines.launch

/** The address of the app's source code, shown in About; it opens only after the user confirms (docs/design.md section 11). */
const val SOURCE_CODE_ADDRESS = "https://github.com/glwnick/papricot-pdf"

/**
 * The privacy policy on the publisher's site (docs/PRIVACY.md), the same address Google Play lists; it opens only after
 * the user confirms, as every address does.
 */
const val PRIVACY_POLICY_ADDRESS = "https://gn33.eu/papricot/privacy.html"

/**
 * About (docs/adr/0030-settings-about-licenses.md): what the app is and its version, the plain-language privacy statement
 * (`PLAN.md` section 4.1) and the full privacy policy, the source code, the app's license and the licenses of everything it is built with.
 */
@Composable
fun AboutScreen(navigation: AboutNavigation, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val version = remember(context) { context.versionName() }
    var opening by rememberSaveable { mutableStateOf<String?>(null) }
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    ListScreen(stringResource(R.string.about_title), navigation.back, modifier, snackbars) {
        item(key = "app") {
            Column(Modifier.padding(start = screenMargin(), end = screenMargin(), top = 8.dp, bottom = 8.dp)) {
                Text(stringResource(R.string.about_app_name), style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.about_tagline),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    stringResource(R.string.about_version, version),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        sectionHeading(R.string.about_privacy)
        for (paragraph in PRIVACY) {
            item(key = "privacy-$paragraph") {
                Text(
                    stringResource(paragraph),
                    style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Paragraph),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = screenMargin(), vertical = 4.dp),
                )
            }
        }
        links(navigation, open = { opening = it })
    }
    opening?.let { address ->
        ExternalLinkDialog(
            address,
            onMessage = { message -> scope.launch { snackbars.showSnackbar(message) } },
            onClose = { opening = null },
        )
    }
}

/** The privacy policy, the source code and the licenses; an address opens through [open], after the user confirms. */
private fun LazyListScope.links(navigation: AboutNavigation, open: (address: String) -> Unit) {
    item(key = "links-space") { Spacer(Modifier.height(16.dp)) }
    item(key = "privacy-policy") {
        LinkRow(
            stringResource(R.string.about_privacy_policy),
            PRIVACY_POLICY_ADDRESS.removePrefix("https://"),
            { open(PRIVACY_POLICY_ADDRESS) },
        )
    }
    item(key = "source") {
        LinkRow(stringResource(R.string.about_source_code), SOURCE_CODE_ADDRESS.removePrefix("https://"), { open(SOURCE_CODE_ADDRESS) })
    }
    item(key = "license") {
        LinkRow(stringResource(R.string.about_license), stringResource(R.string.about_license_name), navigation.license)
    }
    item(key = "third-party") {
        LinkRow(
            stringResource(R.string.about_third_party),
            stringResource(R.string.about_third_party_summary),
            navigation.thirdPartyLicenses
        )
    }
}

/** The privacy statement, one paragraph each, in the order a reader would ask. */
private val PRIVACY = listOf(
    R.string.about_privacy_network,
    R.string.about_privacy_collect,
    R.string.about_privacy_device,
    R.string.about_privacy_crashes,
    R.string.about_privacy_others,
)

/** The app's version as people see it, such as "0.1.0". */
private fun Context.versionName(): String = try {
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0)
    }
    info.versionName.orEmpty()
} catch (@Suppress("SwallowedException") unknown: PackageManager.NameNotFoundException) {
    ""
}
