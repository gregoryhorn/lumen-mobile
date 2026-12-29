package dev.gregory.lumenlive.playback

/** Snapshot intent when queued: a later seek cannot authorize an earlier pause. */
internal class Checkpoint(val progress: Double, private val rewound: Boolean = false) {
    fun canSend(remote: Result<Double?>): Boolean {
        if (progress == 100.0 || rewound) return true
        val saved = remote.getOrElse { return false }
        return saved == null || progress > saved
    }
}

/** One Media3 item. Buffering is not a pause; only real playback arms a write. */
internal class SyncSession {
    private var mayResume = true
    private var rewound = false
    private var played = false
    private var finished = false
    private var lastPause: Double? = null

    fun cancelResume() { mayResume = false }

    fun seek(from: Long, to: Long) {
        cancelResume()
        // Automatic resume only ever seeks forward.
        if (to < from) {
            rewound = true
            lastPause = null
        }
    }

    fun resume(progress: Double, duration: Long, current: Long = 0): Long? {
        if (!mayResume || duration <= 0 || !(progress > 0 && progress < 100)) return null
        cancelResume()
        val target = (duration * (progress / 100)).toLong()
        if (current > 5000 || target <= current || target >= duration) return null
        lastPause = target * 100.0 / duration
        return target
    }

    fun playing() { played = true }

    fun pause(position: Long, duration: Long): Checkpoint? {
        if (!played || finished || position <= 0 || position >= duration) return null
        val progress = position * 100.0 / duration
        if (lastPause == progress) return null
        lastPause = progress
        return Checkpoint(progress, rewound)
    }

    fun finish(): Boolean {
        if (!played || finished) return false
        finished = true
        cancelResume()
        return true
    }
}
