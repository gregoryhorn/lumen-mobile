package dev.gregory.lumenlive.metadata

import android.content.Context
import android.os.ParcelFileDescriptor
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel

/** Process-lifetime APK channel. Only the index is retained, grouped by account and kind. */
internal class SeedCatalogue(channel: FileChannel, start: Long, length: Long) {
    internal class Record(
        private val channel: FileChannel,
        private val position: Long,
        val length: Int,
        val modified: Long,
    ) {
        fun bytes(): ByteArray {
            val target = ByteBuffer.allocate(length)
            while (target.hasRemaining()) {
                if (channel.read(target, position + target.position()) <= 0) throw EOFException()
            }
            return target.array()
        }
    }

    private val folders = HashMap<String, MutableMap<String, Record>>()

    init {
        require(start >= 0 && length >= 8 && start <= channel.size() - length)
        // Sequential only during construction. Do not close the wrapper: it owns the shared channel.
        val input = DataInputStream(Channels.newInputStream(channel.position(start)).buffered(65536))
        require(input.readInt() == 0x4c554d31) // LUM1
        val count = input.readInt()
        require(count >= 0 && count <= (length - 8) / 22)
        var indexEnd = 8L
        var firstPayload = length
        repeat(count) {
            val path = input.readUTF()
            val modified = input.readLong()
            val offset = input.readLong()
            val size = input.readInt()
            indexEnd += 22L + path.length // ASCII path, UTF length prefix, two longs and an int
            firstPayload = minOf(firstPayload, offset)
            require(indexEnd <= firstPayload && size >= 0 && offset <= length - size)
            val folder = folders.getOrPut(path.substringBeforeLast('/')) { HashMap() }
            folder[path.substringAfterLast('/')] = Record(channel, start + offset, size, modified)
        }
    }

    fun folder(directory: File): Map<String, Record> =
        folder("${directory.parentFile!!.name}/${directory.name}")

    fun folder(path: String): Map<String, Record> = folders[path].orEmpty()

    companion object {
        private var instance: Lazy<SeedCatalogue?>? = null
        private var publicInstance: Lazy<SeedCatalogue?>? = null

        @Synchronized
        fun shared(context: Context): Lazy<SeedCatalogue?> = instance ?: lazy {
            open(context, "catalogue.lumen")
        }.also { instance = it }

        @Synchronized
        fun sharedPublic(context: Context): Lazy<SeedCatalogue?> = publicInstance ?: lazy {
            open(context, "public-catalogue.lumen")
        }.also { publicInstance = it }

        private fun open(context: Context, name: String): SeedCatalogue? {
            val asset = try {
                context.assets.openFd(name)
            } catch (_: IOException) {
                return null
            }
            // Use the raw APK descriptor, not an asset-relative stream: offsets need the base exactly once.
            val stream = ParcelFileDescriptor.AutoCloseInputStream(asset.parcelFileDescriptor)
            return try {
                SeedCatalogue(stream.channel, asset.startOffset, asset.length)
            } catch (_: Exception) {
                runCatching { stream.close() }
                null
            }
        }
    }
}
