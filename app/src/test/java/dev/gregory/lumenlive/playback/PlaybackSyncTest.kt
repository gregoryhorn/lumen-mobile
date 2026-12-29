package dev.gregory.lumenlive.playback

import org.junit.Assert.*
import org.junit.Test

class PlaybackSyncTest {
    @Test fun queuedExitWaitsForConfirmedHistory() {
        val session = SyncSession()
        session.playing()
        session.cancelResume()
        val opening = requireNotNull(session.pause(3000, 60000))
        assertFalse(opening.canSend(Result.success(75.0)))
        assertFalse(opening.canSend(Result.failure(Exception())))
        assertTrue(opening.canSend(Result.success(null)))
        assertTrue(opening.canSend(Result.success(2.0)))
    }

    @Test fun skippedResumeProtectsProgressUntilCaughtUpOrRewound() {
        val session = SyncSession()
        session.playing()
        val saved = Result.success(75.0)
        assertNull(session.resume(75.0, 60000, 8000))
        session.seek(8000, 12000)
        val early = requireNotNull(session.pause(12000, 60000))
        assertFalse(early.canSend(saved))
        assertTrue(requireNotNull(session.pause(48000, 60000)).canSend(saved))
        session.seek(48000, 12000)
        val rewind = requireNotNull(session.pause(12000, 60000))
        assertTrue(rewind.canSend(saved))
        assertTrue(rewind.canSend(Result.failure(Exception())))
        assertFalse(early.canSend(saved))
    }

    @Test fun lateProgressCannotOverrideUserInputOrMovePlaybackBack() {
        val session = SyncSession()
        assertNull(session.resume(10.0, 60000, 8000))
        assertNull(session.resume(75.0, 60000, 8000))
        session.cancelResume()
        assertNull(session.resume(75.0, 60000, 0))
        assertFalse(session.finish())
    }

    @Test fun resumePauseAndFinishOnlyOnce() {
        val session = SyncSession()
        assertEquals(24000L, session.resume(40.0, 60000))
        assertNull(session.resume(40.0, 60000))
        assertNull(session.pause(24000, 60000))
        session.playing()
        assertEquals(50.0, session.pause(30000, 60000)!!.progress, 0.0)
        assertNull(session.pause(30000, 60000))
        session.playing()
        assertTrue(session.finish())
        assertFalse(session.finish())
        assertNull(session.pause(60000, 60000))
    }
}
