package dev.gregory.lumenlive

import androidx.media3.common.PlaybackException
import dev.gregory.lumenlive.playback.playbackDiagnostic
import dev.gregory.lumenlive.xtream.MediaPolicyReason
import dev.gregory.lumenlive.xtream.MediaPolicyRejected
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

class PlaybackDiagnosticTest {
    @Test fun `reports an unsupported HTTP destination without provider details`() {
        val rejected = MediaPolicyRejected(MediaPolicyReason.CLEARTEXT_MEDIA_DESTINATION, 302)
        assertEquals("playback_failure stage=player route=live code=2001 category=ConnectionBlocked http=302 cause=policy policy=CLEARTEXT_MEDIA_DESTINATION",
            playbackDiagnostic(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, IOException(rejected), "live"))
    }

    @Test fun `classifies rejected redirects without leaking an underlying message`() {
        val rejected = MediaPolicyRejected(MediaPolicyReason.CROSS_ORIGIN_QUERY, 302)
        val error = IOException("https://private.example/username/password?token=sensitive", rejected)
        assertEquals("playback_failure stage=player route=movie code=2001 category=ConnectionBlocked http=302 cause=policy policy=CROSS_ORIGIN_QUERY",
            playbackDiagnostic(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, error, "movie"))
    }

    @Test fun `does not log unfamiliar route labels or DNS error text`() {
        assertEquals("playback_failure stage=player route=other code=2001 category=Network http=none cause=dns policy=none",
            playbackDiagnostic(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                UnknownHostException("private.example"), "raw-provider-label"))
    }
}
