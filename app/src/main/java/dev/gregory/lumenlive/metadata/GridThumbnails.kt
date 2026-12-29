package dev.gregory.lumenlive.metadata

import android.graphics.Bitmap
import android.util.Log
import dev.gregory.lumenlive.BuildConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore

internal const val MAX_GRID_HEIGHT = 320
internal const val MAX_THUMB_BYTES = 24 * 1024

// Direct-mapped slots bound storage across accounts without directory scans or an LRU journal.
// A collision must be a miss: compare the complete account/source/size digest before decoding.
internal class ThumbnailSlot(directory: File, digest: String) {
    val file = File(directory, "grid-v1/${digest.take(3)}")
    val header = digest.toByteArray()

    fun read(): ByteArray? {
        if (file.length() !in (header.size + 1L)..MAX_THUMB_BYTES.toLong()) return null
        val bytes = file.readBytes()
        if (!header.indices.all { bytes[it] == header[it] }) return null
        return bytes.copyOfRange(header.size, bytes.size)
    }
}

internal class GridArtwork(val bytes: ByteArray, val slot: ThumbnailSlot?, val compact: Boolean = false)

/** Keep a small number of already displayed bitmaps, never a queue of full source files. */
internal class GridThumbnails(private val scope: CoroutineScope, private val store: TitleMetadataCache,
                              private val yieldToRemote: suspend () -> Unit) {
    private val encoder = Dispatchers.IO.limitedParallelism(1)
    private val capacity = Semaphore(6)
    @Volatile private var owner = SupervisorJob(scope.coroutineContext[Job])

    fun reset() {
        val previous = owner
        owner = SupervisorJob(scope.coroutineContext[Job])
        previous.cancel()
    }

    fun schedule(slot: ThumbnailSlot, bitmap: Bitmap, height: Int, originalSize: Int, current: () -> Boolean) {
        val session = owner
        if (!current() || !capacity.tryAcquire()) return
        scope.launch(session + encoder) {
            try {
                yieldToRemote()
                if (!current()) return@launch
                val edge = height * 5 / 4
                val longest = maxOf(bitmap.width, bitmap.height)
                val small = if (longest <= edge) bitmap else Bitmap.createScaledBitmap(
                    bitmap, (bitmap.width * edge / longest).coerceAtLeast(1),
                    (bitmap.height * edge / longest).coerceAtLeast(1), true,
                )
                val output = ByteArrayOutputStream()
                output.write(slot.header)
                try {
                    currentCoroutineContext().ensureActive()
                    val format = if (small.hasAlpha()) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.JPEG
                    if (!small.compress(format, 85, output)) return@launch
                } finally {
                    if (small !== bitmap) small.recycle()
                }
                if (output.size() > MAX_THUMB_BYTES || output.size() >= originalSize) return@launch
                store.saveThumbnail(slot, output.toByteArray())
                GridStats.written(originalSize, output.size())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Optional derivative: keep the displayed image even on a full disk.
            }
        }.invokeOnCompletion { capacity.release() }
    }
}

internal object GridStats {
    private val enabled = BuildConfig.DEBUG || Log.isLoggable("LumenGrid", Log.DEBUG)
    private val hits = AtomicLong()
    private val originals = AtomicLong()
    private val writes = AtomicLong()
    private val sourceBytes = AtomicLong()
    private val storedBytes = AtomicLong()

    fun displayed(compact: Boolean) {
        if (!enabled) return
        (if (compact) hits else originals).incrementAndGet()
        report()
    }

    fun written(source: Int, stored: Int) {
        if (!enabled) return
        sourceBytes.addAndGet(source.toLong())
        storedBytes.addAndGet(stored.toLong())
        writes.incrementAndGet()
        report()
    }

    private fun report() {
        Log.d("LumenGrid", "hits=$hits originals=$originals writes=$writes sourceBytes=$sourceBytes storedBytes=$storedBytes")
    }
}
