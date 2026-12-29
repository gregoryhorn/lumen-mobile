package dev.gregory.lumenlive.playback

import kotlinx.coroutines.*

internal class SyncQueue {
    // One TV player and one linked account. Reserve order before dispatch,
    // including when titles alias the same remote ID. Never block Media3.
    private var tail: Job? = null

    @Synchronized fun submit(scope: CoroutineScope, work: suspend CoroutineScope.() -> Unit): Job {
        val previous = tail
        val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // A cancelled middle entry must not let later reads overtake a write.
            if (previous != null) withContext(NonCancellable) { previous.join() }
            ensureActive()
            yield() // dispatch even the first worker off the caller thread
            work()
        }
        tail = job
        job.invokeOnCompletion { synchronized(this) { if (tail === job) tail = null } }
        return job
    }
}
