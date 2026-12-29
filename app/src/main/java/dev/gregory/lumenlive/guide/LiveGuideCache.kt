package dev.gregory.lumenlive.guide

import dev.gregory.lumenlive.xtream.Account
import dev.gregory.lumenlive.xtream.Channel
import dev.gregory.lumenlive.xtream.Group
import dev.gregory.lumenlive.xtream.LiveLabels
import dev.gregory.lumenlive.xtream.Program
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest

internal fun guideIsFresh(programs: List<Program>, fetchedAt: Long, now: Long): Boolean {
    val ttl = if (programs.any { it.isOn(now) }) 180L else 60L
    return now - fetchedAt in 0L until ttl
}

/** Recent short EPG for visible, ordinary channels only. The caller supplies no-backup storage. */
internal class LiveGuideCache(
    noBackupDir: File,
    private val now: () -> Long = { System.currentTimeMillis() / 1000 },
    private val maxEntries: Int = 128,
) {
    internal data class Entry(val fetchedAt: Long, val programs: List<Program>)

    private val folder = File(noBackupDir, "live-epg-v1")
    private val lock = Any()

    suspend fun read(account: Account, group: Group?, channel: Channel): Entry? = withContext(Dispatchers.IO) {
        val file = fileFor(account, group, channel) ?: return@withContext null
        synchronized(lock) {
            if (!file.isFile || file.length() !in 1L..MAX_FILE_BYTES) return@synchronized null
            try {
                DataInputStream(file.inputStream().buffered()).use { input ->
                    val fetchedAt = input.readLong()
                    if (fetchedAt <= 0 || now() - fetchedAt !in 0L until RETENTION_SECONDS) return@synchronized null
                    val count = input.readInt()
                    if (count !in 1..MAX_PROGRAMS) return@synchronized null
                    val programs = List(count) {
                        val start = input.readLong()
                        val end = input.readLong()
                        val title = input.readUTF()
                        val description = if (input.readBoolean()) input.readUTF() else null
                        Program(title, start, end, description)
                    }
                    if (input.read() != -1 || programs.any { it.end <= it.start || it.title.isBlank() }) null
                    else Entry(fetchedAt, programs)
                }
            } catch (_: IOException) { null }
        }
    }

    // Only call with a successful provider response. An explicit empty result invalidates the old entry.
    suspend fun record(account: Account, group: Group?, channel: Channel, fetchedAt: Long, programs: List<Program>): Unit =
        withContext(Dispatchers.IO) {
            val file = fileFor(account, group, channel) ?: return@withContext
            synchronized(lock) {
                ensureActive()
                if (programs.isEmpty()) {
                    Files.deleteIfExists(file.toPath())
                    return@synchronized
                }
                if (!folder.isDirectory && !folder.mkdirs()) return@synchronized
                // Same-directory atomic rename keeps the previous entry intact if writing is interrupted.
                val pending = File(folder, ".pending")
                try {
                    DataOutputStream(pending.outputStream().buffered()).use { output ->
                        output.writeLong(fetchedAt)
                        output.writeInt(programs.size.coerceAtMost(MAX_PROGRAMS))
                        for (program in programs.take(MAX_PROGRAMS)) {
                            output.writeLong(program.start)
                            output.writeLong(program.end)
                            output.writeUTF(program.title.take(512))
                            output.writeBoolean(program.description != null)
                            program.description?.let { output.writeUTF(it.take(720)) }
                        }
                    }
                    ensureActive()
                    Files.move(pending.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                } finally {
                    pending.delete()
                }
                folder.listFiles { candidate -> candidate.extension == "epg" && candidate != file }
                    ?.sortedByDescending(File::lastModified)?.drop(maxEntries - 1)?.forEach { it.delete() }
            }
        }

    suspend fun clear(): Unit = withContext(Dispatchers.IO) {
        synchronized(lock) { folder.listFiles()?.forEach { it.delete() } }
    }

    private fun fileFor(account: Account, group: Group?, channel: Channel): File? {
        if (group == null || group.id != channel.groupId || LiveLabels.privateLabel(group.name) ||
            LiveLabels.privateLabel(channel.name)) return null
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("${account.portal.url}\u0000${account.username}\u0000${group.id}\u0000${channel.id}".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(folder, "$hash.epg")
    }

    private companion object {
        const val MAX_PROGRAMS = 32
        const val MAX_FILE_BYTES = 128L * 1024
        const val RETENTION_SECONDS = 12L * 60 * 60
    }
}
