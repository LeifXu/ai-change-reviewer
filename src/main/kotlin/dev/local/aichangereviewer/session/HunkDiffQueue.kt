package dev.local.aichangereviewer.session

import com.intellij.openapi.application.ReadAction
import com.intellij.util.concurrency.AppExecutorUtil
import java.util.concurrent.Callable
import java.util.concurrent.atomic.AtomicInteger

/**
 * Computes hunks off the EDT and keeps only the latest request per path.
 *
 * Callers use this when the two texts are large enough that [HunkComputer]
 * could stall the UI. A newer submit for the same path bumps [generation] and
 * the older result is dropped when it arrives.
 */
internal class HunkDiffQueue(
    private val onReady: (path: String, generation: Long, baseline: String, current: String, hunks: List<ReviewHunk>) -> Unit,
) {
    private val inFlight = AtomicInteger()

    val pending: Int
        get() = inFlight.get()

    fun submit(path: String, generation: Long, baseline: String, current: String) {
        inFlight.incrementAndGet()
        val executor = AppExecutorUtil.getAppExecutorService()
        ReadAction.nonBlocking(Callable {
            HunkComputer.compute(baseline, current)
        }).submit(executor)
            .onSuccess { hunks ->
                executor.execute {
                    finish(path, generation, baseline, current, hunks)
                }
            }
            .onError {
                inFlight.decrementAndGet()
            }
    }

    private fun finish(
        path: String,
        generation: Long,
        baseline: String,
        current: String,
        hunks: List<ReviewHunk>,
    ) {
        try {
            onReady(path, generation, baseline, current, hunks)
        } finally {
            inFlight.decrementAndGet()
        }
    }

}
