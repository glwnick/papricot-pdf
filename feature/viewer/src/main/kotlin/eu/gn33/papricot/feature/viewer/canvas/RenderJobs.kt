// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer.canvas

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The renders of a [PageRenderer] on their way, one per image and at most [max] at once, in [scope]; [onFinished] runs
 * after each one recorded its result. Used on the main thread only.
 */
internal class RenderJobs(private val scope: CoroutineScope, private val max: Int, private val onFinished: (PageImageKey) -> Unit) {
    private val jobs = HashMap<PageImageKey, Job>()

    operator fun contains(key: PageImageKey): Boolean = key in jobs

    /** Starts [render] for the first of [images] while fewer than [max] renders are on their way. */
    fun start(images: List<PlannedImage>, render: suspend (PlannedImage) -> Unit) {
        for (image in images.take((max - jobs.size).coerceAtLeast(0))) {
            // Started lazily, so the job is registered before it can finish.
            val job = scope.launch(start = CoroutineStart.LAZY) { render(image) }
            jobs[image.key] = job
            job.start()
        }
    }

    /** Cancels the renders of the images that are [stale]. */
    fun cancel(stale: (PageImageKey) -> Boolean) {
        jobs.entries.removeAll { (key, job) -> stale(key).also { if (it) job.cancel() } }
    }

    /**
     * Records the result of [job], the render of [key], with [record], then runs [onFinished]. A job that is no longer
     * the one registered for [key] was abandoned (cancelled, or everything was), and its result is dropped: false.
     */
    inline fun finish(key: PageImageKey, job: Job, record: () -> Unit): Boolean {
        if (jobs[key] !== job) return false
        jobs.remove(key)
        record()
        onFinished(key)
        return true
    }
}

/** Coroutines waiting for something that happens again and again, all let go each time it does ([release]). */
internal class Waiters {
    private val waiting = mutableListOf<CompletableDeferred<Unit>>()

    suspend fun await() {
        val waiter = CompletableDeferred<Unit>()
        waiting += waiter
        waiter.await()
    }

    fun release() {
        val all = waiting.toList()
        waiting.clear()
        all.forEach { it.complete(Unit) }
    }
}
