// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.benchmark.engine

import android.os.Bundle
import androidx.benchmark.junit4.AndroidBenchmarkRunner
import eu.gn33.papricot.benchmark.common.BenchmarkOutput

/** The microbenchmark runner, with a results folder the test app owns (see [BenchmarkOutput]). */
class EngineBenchmarkRunner : AndroidBenchmarkRunner() {
    private var arguments: Bundle? = null

    override fun onCreate(arguments: Bundle?) {
        this.arguments = arguments
        super.onCreate(arguments)
    }

    override fun onStart() {
        BenchmarkOutput.prepare(this, arguments)
        super.onStart()
    }
}
