package dev.gregory.lumenlive.playback

import kotlinx.coroutines.*
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncQueueTest {
    @Test fun reopenDoesNotReadBeforeFinalPause() = runBlocking {
        val queue = SyncQueue()
        val release = CompletableDeferred<Unit>()
        var saved = 20.0
        var resumed: Double? = null
        queue.submit(this) { release.await(); saved = 60.0 }
        val reopened = queue.submit(this) {
            resumed = saved
            if (Checkpoint(21.0).canSend(Result.success(resumed))) saved = 21.0
        }
        yield()
        release.complete(Unit)
        reopened.join()
        assertEquals(60.0, resumed)
        assertEquals(60.0, saved, 0.0)
    }
}
