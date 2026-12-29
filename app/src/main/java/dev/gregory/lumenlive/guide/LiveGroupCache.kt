package dev.gregory.lumenlive.guide

import android.content.Context
import android.util.AtomicFile
import dev.gregory.lumenlive.xtream.Account
import dev.gregory.lumenlive.xtream.Channel
import dev.gregory.lumenlive.xtream.Group
import dev.gregory.lumenlive.xtream.LiveLabels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** A disposable metadata cache, never a credential store or a source of entitlement. */
internal class LiveGroupCache(context: Context) {
    private val folder = File(context.noBackupFilesDir, "live-groups-v1")
    private val lock = Any()

    suspend fun read(account: Account, group: String): List<Channel>? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val file = entry(account, group)
            val base = file.baseFile
            val age = System.currentTimeMillis() - base.lastModified()
            if (!base.isFile || base.length() !in 4L..MAX_FILE_BYTES || age !in 0L..FRESH_MS) return@synchronized null
            runCatching {
                DataInputStream(file.openRead().buffered()).use { input ->
                    val count = input.readInt()
                    check(count in 0..MAX_ROWS)
                    List(count) { Channel(input.readUTF(), input.readUTF(), group, input.readUTF()) }
                        .also { check(input.read() == -1) }
                }
            }.getOrNull()
        }
    }

    suspend fun startupGroup(account: Account, id: String): Group? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val file = entry(account, id, "label")
            if (file.baseFile.length() !in 1L..MAX_LABEL_BYTES) return@synchronized null
            runCatching {
                DataInputStream(file.openRead().buffered()).use { input ->
                    val name = input.readUTF()
                    check(input.read() == -1 && name.isNotBlank() && !LiveLabels.privateLabel(name))
                    Group(id, name)
                }
            }.getOrNull()
        }
    }

    suspend fun write(account: Account, group: String, channels: List<Channel>, startupLabel: String? = null) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            ensureActive()
            if (channels.size > MAX_ROWS || (!folder.exists() && !folder.mkdirs())) return@synchronized
            val saved = writeEntry(entry(account, group)) { output ->
                output.writeInt(channels.size)
                for (channel in channels) {
                    output.writeUTF(channel.id)
                    output.writeUTF(channel.name)
                    output.writeUTF(channel.extension)
                    if (output.size().toLong() > MAX_FILE_BYTES) throw IOException("Live cache entry exceeds its size limit")
                }
                ensureActive()
            }
            if (saved && startupLabel != null && !LiveLabels.privateLabel(startupLabel)) {
                writeEntry(entry(account, group, "label")) { output ->
                    output.writeUTF(startupLabel)
                    check(output.size() <= MAX_LABEL_BYTES)
                }
            }
            ensureActive()
            folder.listFiles { candidate -> candidate.name.endsWith(".channels") }
                ?.sortedByDescending(File::lastModified)?.drop(MAX_GROUPS)?.forEach {
                    AtomicFile(File(folder, it.nameWithoutExtension + ".label")).delete()
                    AtomicFile(it).delete()
                }
        }
    }

    private fun writeEntry(file: AtomicFile, block: (DataOutputStream) -> Unit): Boolean = runCatching {
        val stream = file.startWrite()
        try {
            val output = DataOutputStream(stream.buffered())
            block(output)
            output.flush()
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }.isSuccess

    suspend fun invalidate(account: Account, group: String) = withContext(Dispatchers.IO) {
        synchronized(lock) { entry(account, group, "label").delete(); entry(account, group).delete() }
    }

    suspend fun clear(): Unit = withContext(Dispatchers.IO) {
        synchronized(lock) { folder.listFiles()?.forEach { it.delete() } }
    }

    private fun entry(account: Account, group: String, suffix: String = "channels"): AtomicFile {
        val key = "${account.portal.url}\u0000${account.username}\u0000$group"
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
        return AtomicFile(File(folder, "$hash.$suffix"))
    }

    private companion object {
        const val MAX_GROUPS = 12
        const val MAX_ROWS = 100_000
        const val MAX_FILE_BYTES = 4L * 1024 * 1024
        const val MAX_LABEL_BYTES = 4 * 1024
        const val FRESH_MS = 12L * 60 * 60 * 1000
    }
}
