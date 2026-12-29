package app.quietrelay.android.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun combineDeliveryResults(results: Collection<SubmitKind?>): SubmitKind = when {
    SubmitKind.ACCEPTED in results -> SubmitKind.ACCEPTED
    SubmitKind.UNCERTAIN in results -> SubmitKind.UNCERTAIN
    SubmitKind.RETRYABLE_REJECT in results -> SubmitKind.RETRYABLE_REJECT
    else -> SubmitKind.REJECTED
}

/** Serialise updates of one Android notification, not all unrelated notifications. */
internal class DeliveryQueue(private val scope: CoroutineScope, private val capacity: Int = 20) {
    private val jobs = mutableSetOf<Job>()
    private val tails = mutableMapOf<String, Job>()

    fun offer(key: String, action: suspend () -> Unit): Boolean = enqueue(key, action) != null

    @Synchronized fun enqueue(key: String, action: suspend () -> Unit): Job? {
        if (jobs.size >= capacity) return null
        val previous = tails[key]
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previous?.join()
            action()
        }
        jobs.add(job)
        tails[key] = job
        job.invokeOnCompletion {
            synchronized(this) {
                jobs.remove(job)
                if (tails[key] === job) tails.remove(key)
            }
        }
        job.start()
        return job
    }

    @Synchronized fun cancel(): Int {
        val pending = jobs.toList()
        jobs.clear()
        tails.clear()
        pending.forEach { it.cancel() }
        return pending.size
    }
}
