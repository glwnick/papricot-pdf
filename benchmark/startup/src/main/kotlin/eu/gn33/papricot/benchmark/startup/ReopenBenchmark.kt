// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.startup

import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.gn33.papricot.benchmark.common.BenchmarkDocument
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Opening the 1,000-page text document again at page 900, where the reader left it
 * (docs/adr/0018-remembered-place.md): `PLAN.md` section 7, under 1 s for 1,000-page files, as for page 1.
 */
@RunWith(AndroidJUnit4::class)
class ReopenBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    private val copy = UUID.randomUUID().toString()
    private var leftAtPage900 = false

    @Test
    fun reopenAtPage900() = rule.measureStartup(
        StartupMode.WARM,
        OPEN_STEPS,
        setup = {
            if (!leftAtPage900) {
                openDocument(BenchmarkDocument.Text, copy)
                device.goToPage(PAGE)
                // Leaving the app keeps the place.
                pressHome()
                leftAtPage900 = true
            }
        },
    ) { openDocument(BenchmarkDocument.Text, copy, page = PAGE) }

    private companion object {
        const val PAGE = 900
    }
}
