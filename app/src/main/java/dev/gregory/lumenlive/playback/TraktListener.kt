package dev.gregory.lumenlive.playback

import androidx.media3.common.Player
import dev.gregory.lumenlive.trakt.PlaybackSync
import dev.gregory.lumenlive.trakt.SyncTitle
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

private val playbackQueue = SyncQueue()

/** All player access is on main. The final checkpoint may outlive release, never the player reference. */
internal class TraktListener(
    player: Player,
    title: SyncTitle,
    api: PlaybackSync,
    private val enabled: () -> Boolean,
) : Player.Listener {
    private var active: Player? = player
    private val session = SyncSession()
    private var remote: Double? = null
    // Only the newest pending pause matters. Completion supersedes an unsent pause.
    private val checkpoints = Channel<Checkpoint>(Channel.CONFLATED)
    private val worker: Job

    init {
        player.addListener(this)
        worker = playbackQueue.submit(CoroutineScope(Dispatchers.IO)) {
            try {
                val item = api.match(title) ?: return@submit
                val lookup = runCatching { api.progress(item) }
                ensureActive()
                val progress = lookup.getOrNull()
                if (progress != null) withContext(Dispatchers.Main.immediate) {
                    remote = progress
                    tryResume()
                }
                for (point in checkpoints) {
                    if (!point.canSend(lookup)) continue
                    try {
                        if (point.progress == 100.0) api.finish(item) else api.pause(item, point.progress)
                    } catch (e: Exception) {
                        // No retries after a potentially accepted scrobble.
                        ensureActive()
                    }
                }
            } catch (e: Exception) {
                // A missing link, malformed result or failed lookup must not affect playback.
                ensureActive()
            } finally {
                checkpoints.close()
            }
        }
    }

    private fun tryResume() {
        val player = active ?: return
        val progress = remote ?: return
        if (enabled() && player.playbackState == Player.STATE_READY && player.isCurrentMediaItemSeekable) {
            session.resume(progress, player.duration, player.currentPosition)?.let { player.seekTo(it) }
        }
    }

    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
        if (reason == Player.DISCONTINUITY_REASON_SEEK) {
            session.seek(oldPosition.positionMs, newPosition.positionMs)
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (active == null) return
        if (!enabled()) {
            worker.cancel()
            close()
            return
        }
        if (player.isPlaying) session.playing()
        when {
            player.playbackState == Player.STATE_ENDED -> finish()
            !player.playWhenReady -> {
                session.cancelResume()
                pause(player)
            }
            else -> tryResume()
        }
    }

    private fun pause(player: Player) {
        session.pause(player.currentPosition, player.duration)?.let { checkpoints.trySend(it) }
    }

    private fun finish() {
        if (session.finish()) checkpoints.trySend(Checkpoint(100.0))
    }

    fun close() {
        val player = active ?: return
        active = null
        player.removeListener(this)
        if (enabled()) {
            if (player.playbackState == Player.STATE_ENDED) finish() else pause(player)
        }
        checkpoints.close()
    }
}
