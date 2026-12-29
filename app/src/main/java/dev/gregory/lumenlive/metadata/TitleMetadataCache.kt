package dev.gregory.lumenlive.metadata

import android.content.Context
import dev.gregory.lumenlive.xtream.Account
import dev.gregory.lumenlive.xtream.DemandEpisode
import dev.gregory.lumenlive.xtream.DemandKind
import dev.gregory.lumenlive.xtream.DemandTitle
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal data class TitleMetadata(
    val genres: List<String> = emptyList(),
    val releaseDate: String? = null,
    val description: String? = null,
    val rating: Double? = null,
    val posterUrl: String? = null,
    val fromPublicCatalogue: Boolean = false,
)

internal const val PAGE_LIFETIME = 12 * 3600_000L
private const val MAX_PUBLIC_POSTER_BYTES = 16 * 1024 * 1024

/** Local writes overlay an optional read-only catalogue. Only category pages expire. */
internal class TitleMetadataCache private constructor(
    directoryProvider: () -> File,
    seedProvider: Lazy<SeedCatalogue?>,
    publicProvider: Lazy<SeedCatalogue?>,
) {
    constructor(context: Context) : this(
        directoryProvider = context.applicationContext.let { app -> { app.noBackupFilesDir } },
        seedProvider = SeedCatalogue.shared(context.applicationContext),
        publicProvider = SeedCatalogue.sharedPublic(context.applicationContext),
    )
    internal constructor(context: Context, noBackupDirectory: File) :
        this({ noBackupDirectory }, SeedCatalogue.shared(context.applicationContext),
            SeedCatalogue.sharedPublic(context.applicationContext))
    internal constructor(noBackupDirectory: File, seed: SeedCatalogue? = null, publicCatalogue: SeedCatalogue? = null) :
        this({ noBackupDirectory }, lazyOf(seed), lazyOf(publicCatalogue))

    private val seed by seedProvider
    private val publicCatalogue by publicProvider
    private val directory by lazy { File(directoryProvider(), "title-metadata-v1") }

    // Only reuse pages after the current category list has authorized the category.
    suspend fun page(account: Account, kind: DemandKind, group: String): List<DemandTitle>? = withContext(Dispatchers.IO) {
        val file = entry(account, kind, group, "page")
        readOrMiss {
            val bundled = if (file.isFile) null else file.bundled() ?: return@readOrMiss null
            val modified = bundled?.modified ?: file.lastModified()
            if (System.currentTimeMillis() - modified !in 0L until PAGE_LIFETIME) return@readOrMiss null
            val stream = bundled?.bytes()?.inputStream() ?: file.inputStream().buffered()
            DataInputStream(stream).use { input ->
                // Pre-grid pages lack cover references. Refill once under the current account.
                val format = input.readInt()
                if (format != PAGE_FORMAT && format != LEGACY_PAGE_FORMAT) return@readOrMiss null
                val count = input.readInt()
                if (count !in 0..30_000) return@readOrMiss null
                List(count) {
                    ensureActive()
                    DemandTitle(input.readUTF(), input.readUTF(), input.readUTF(),
                        input.readUTF().takeIf(publicCover::matches)?.let { COVER_BASE + it },
                        identityTrusted = format == PAGE_FORMAT && input.readBoolean(),
                        legacyPage = format == LEGACY_PAGE_FORMAT,
                        alternateYear = if (format == PAGE_FORMAT) input.readInt().takeUnless { it == 0 } else null)
                }
            }
        }
    }

    suspend fun writePage(account: Account, kind: DemandKind, group: String, rows: List<DemandTitle>) =
        withContext(Dispatchers.IO) {
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { output ->
                output.writeInt(PAGE_FORMAT)
                output.writeInt(rows.size)
                for (row in rows) {
                    ensureActive()
                    output.writeUTF(row.id)
                    output.writeUTF(row.name)
                    output.writeUTF(row.extension)
                    // Never persist arbitrary provider URLs, which can contain account data.
                    val path = row.posterUrl?.takeIf { it.startsWith(COVER_BASE) }?.removePrefix(COVER_BASE)
                    output.writeUTF(path?.takeIf(publicCover::matches).orEmpty())
                    output.writeBoolean(row.identityTrusted)
                    output.writeInt(row.alternateYear ?: 0)
                }
            }
            onDisk { writeAtomically(entry(account, kind, group, "page"), bytes.toByteArray()) }
        }

    suspend fun roomForIdleWork(): Boolean = withContext(Dispatchers.IO) {
        directory.parentFile!!.usableSpace > 512L * 1024 * 1024
    }

    suspend fun complete(account: Account, kind: DemandKind, id: String): Boolean = onDisk {
        val details = entry(account, kind, id, "details")
        readOrMiss {
            val record = JSONObject(details.cachedText() ?: return@readOrMiss false)
            record.has("genres") && (!record.optBoolean("posterExpected") ||
                entry(account, kind, id, "poster").hasBytes())
        } == true
    }

    // Idle freshness is separate from foreground availability. A manual episode refresh
    // counts too, even when the details came from the bundled catalogue.
    suspend fun seriesRefreshDue(account: Account, id: String): Boolean = onDisk {
        fun modified(type: String): Long {
            val file = entry(account, DemandKind.Series, id, type)
            return if (file.isFile) file.lastModified() else file.bundled()?.modified ?: 0L
        }
        val checked = maxOf(modified("details"), modified("episodes"))
        System.currentTimeMillis() - checked !in 0L until 24 * 3600_000L
    }

    suspend fun hasPoster(account: Account, kind: DemandKind, id: String): Boolean = onDisk {
        entry(account, kind, id, "poster").hasBytes()
    }

    suspend fun read(account: Account, kind: DemandKind, id: String): TitleMetadata? = onDisk {
        cachedDetails(entry(account, kind, id, "details"))
    }

    // Only row-aware presentation reads can consult the portable catalogue. Never write it back
    // under a provider ID or use it to satisfy category, episode or idle freshness checks.
    suspend fun read(account: Account, kind: DemandKind, title: DemandTitle): TitleMetadata? = onDisk {
        cachedDetails(entry(account, kind, title.id, "details")) ?: publicDetails(publicFolder(kind), title)
    }

    private fun cachedDetails(file: File) = readOrMiss { file.cachedText()?.let(::parseDetails) }

    private fun publicDetails(records: Map<String, SeedCatalogue.Record>, title: DemandTitle) = readOrMiss {
        val metadata = publicRecord(records, title, "details")?.takeIf { it.length in 1..64 * 1024 }?.bytes()
            ?.decodeToString()?.let(::parseDetails) ?: return@readOrMiss null
        // Art-only bundles must not suppress the provider details request.
        metadata.takeUnless { it == TitleMetadata() }?.copy(fromPublicCatalogue = true)
    }

    private fun parseDetails(text: String): TitleMetadata {
        val record = JSONObject(text)
        val genres = record.getJSONArray("genres")
        return TitleMetadata(
            genres = List(genres.length()) { genres.getString(it) },
            releaseDate = record.opt("releaseDate") as? String,
            description = record.opt("description") as? String,
            rating = (record.opt("rating") as? Number)?.toDouble()?.takeIf { it.isFinite() },
        )
    }

    suspend fun write(account: Account, kind: DemandKind, id: String, details: TitleMetadata): Unit = onDisk {
        // A provider may embed account data in a poster path even with no query or userinfo.
        val record = JSONObject()
            .put("genres", JSONArray(details.genres))
            .put("posterExpected", details.posterUrl != null)
            .put("releaseDate", details.releaseDate)
            .put("description", details.description)
            .put("rating", details.rating?.takeIf { it.isFinite() })
        writeAtomically(entry(account, kind, id, "details"), record.toString().toByteArray())
    }

    suspend fun readPoster(account: Account, kind: DemandKind, id: String): ByteArray? = onDisk {
        val file = entry(account, kind, id, "poster")
        readPosterFile(file)
    }

    suspend fun hasPublicPoster(kind: DemandKind, title: DemandTitle): Boolean = withContext(Dispatchers.IO) {
        publicRecord(publicFolder(kind), title, "poster")?.length?.let { it in 1..MAX_PUBLIC_POSTER_BYTES } == true
    }

    suspend fun readPublicPoster(kind: DemandKind, title: DemandTitle): ByteArray? = withContext(Dispatchers.IO) {
        publicPoster(publicFolder(kind), title, "poster")
    }

    suspend fun publicGridArtwork(kind: DemandKind, title: DemandTitle, height: Int): GridArtwork? =
        withContext(Dispatchers.IO) {
            val records = publicFolder(kind)
            val compact = if (height == 244) publicPoster(records, title, "poster.244") else null
            if (compact != null) GridArtwork(compact, null, compact = true)
            else publicPoster(records, title, "poster")?.let { GridArtwork(it, null) }
        }

    private fun publicPoster(records: Map<String, SeedCatalogue.Record>, title: DemandTitle, type: String) = readOrMiss {
        publicRecord(records, title, type)?.takeIf { it.length in 1..MAX_PUBLIC_POSTER_BYTES }?.bytes()
    }

    fun readPosterFile(file: File) = readOrMiss {
        file.approved(false)?.bytes() ?: if (file.isFile) file.readBytes() else file.bundled()?.bytes()
    }

    // A downloaded cover wins unless it is exactly the old image reviewed by Glimmer.
    private fun File.approved(grid: Boolean): SeedCatalogue.Record? {
        val folder = seed?.folder(parentFile!!) ?: return null
        val source = folder["$name.source"] ?: return null
        if (isFile && !approvedSources.computeIfAbsent(path + ":" + lastModified() + ":" + length()) {
            MessageDigest.getInstance("SHA-256").digest(readBytes()).toHexString() == source.bytes().decodeToString()
        }) return null
        return folder[if (grid) "$name.244" else name]
    }

    private val approvedSources = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    suspend fun gridArtwork(account: Account, kind: DemandKind, id: String, height: Int): GridArtwork? = onDisk {
        val file = entry(account, kind, id, "poster")
        gridFile(file, height)
    }

    fun gridFile(file: File, height: Int): GridArtwork? = readOrMiss {
        if (height == 244) file.approved(true)?.let { return@readOrMiss GridArtwork(it.bytes(), null, true) }
        file.approved(false)?.let { return@readOrMiss GridArtwork(it.bytes(), null) }
        val bundled = if (file.isFile) null else file.bundled() ?: return@readOrMiss null
        val slot = if (height in 1..MAX_GRID_HEIGHT) thumbnailSlot(file, bundled, height) else null
        readOrMiss { slot?.read() }?.let { return@readOrMiss GridArtwork(it, slot, compact = true) }
        GridArtwork(bundled?.bytes() ?: file.readBytes(), slot)
    }

    private fun thumbnailSlot(file: File, bundled: SeedCatalogue.Record?, height: Int): ThumbnailSlot {
        val version = if (bundled != null) "seed:${bundled.modified}:${bundled.length}"
            else "local:${file.lastModified()}:${file.length()}"
        return ThumbnailSlot(directory, digest("${file.relativeTo(directory).path}:$version:$height"))
    }

    suspend fun saveThumbnail(slot: ThumbnailSlot, bytes: ByteArray) = onDisk {
        // A cache miss after power loss is harmless. Don't stall other reads on fsync.
        writeAtomically(slot.file, bytes, durable = false)
    }

    suspend fun writePoster(account: Account, kind: DemandKind, id: String, bytes: ByteArray) {
        writeGridPoster(account, kind, id, bytes, 0)
    }

    suspend fun writeGridPoster(
        account: Account, kind: DemandKind, id: String, bytes: ByteArray, height: Int,
    ): ThumbnailSlot? = onDisk {
        val file = entry(account, kind, id, "poster")
        writeAtomically(file, bytes)
        if (height in 1..MAX_GRID_HEIGHT) thumbnailSlot(file, null, height) else null
    }

    suspend fun readEpisodes(account: Account, id: String): List<DemandEpisode>? = onDisk {
        readOrMiss {
            val records = JSONArray(entry(account, DemandKind.Series, id, "episodes").cachedText() ?: return@readOrMiss null)
            List(records.length()) { index ->
                val record = records.getJSONObject(index)
                DemandEpisode(
                    id = record.getString("id"),
                    name = record.getString("name"),
                    season = record.getInt("season"),
                    number = record.getInt("number"),
                    extension = record.getString("extension"),
                    // Legacy records discarded the bucket season. Only a fresh parse can restore trust.
                    coordinatesTrusted = record.opt("coordinatesTrusted") == true,
                )
            }
        }
    }

    suspend fun writeEpisodes(account: Account, id: String, episodes: List<DemandEpisode>): Unit = onDisk {
        val records = JSONArray()
        for (episode in episodes) {
            records.put(JSONObject()
                .put("id", episode.id)
                .put("name", episode.name)
                .put("season", episode.season)
                .put("number", episode.number)
                .put("coordinatesTrusted", episode.coordinatesTrusted)
                .put("extension", episode.extension))
        }
        writeAtomically(entry(account, DemandKind.Series, id, "episodes"), records.toString().toByteArray())
    }

    suspend fun saved(account: Account, kind: DemandKind, titles: List<DemandTitle>) = withContext(Dispatchers.IO) {
        val folder = entry(account, kind, "", "details").parentFile!!
        val names = folder.list()?.filterTo(hashSetOf()) { it.endsWith(".details") }.orEmpty()
        val bundled = seed?.folder(folder).orEmpty()
        val portable = publicFolder(kind)
        buildMap {
            if (names.isEmpty() && bundled.isEmpty() && portable.isEmpty()) return@buildMap
            for (title in titles) {
                ensureActive()
                val name = if (names.isEmpty() && bundled.isEmpty()) "" else "${digest(title.id)}.details"
                val cached = if (name in names || name in bundled) read(account, kind, title.id) else null
                val details = cached ?: publicDetails(portable, title)
                if (details != null) put(title.id, details.copy(description = null))
            }
        }
    }

    private fun publicFolder(kind: DemandKind) = publicCatalogue?.folder("public/${kind.name}").orEmpty()

    private fun publicRecord(records: Map<String, SeedCatalogue.Record>, title: DemandTitle, type: String): SeedCatalogue.Record? {
        if (records.isEmpty() || !title.identityTrusted && !title.legacyPage) return null
        val key = publicTitleKey(title.name)
        return if (key.isEmpty()) null else records["${digest(key)}.$type"]
    }

    suspend fun clear(): Unit = onDisk {
        if (!directory.deleteRecursively()) throw IOException("Could not clear saved title data.")
    }

    private fun File.bundled() = seed?.folder(parentFile!!)?.get(name)

    private fun File.cachedText() = if (isFile) readText() else bundled()?.bytes()?.decodeToString()

    private fun File.hasBytes() = if (isFile) length() > 0 else (bundled()?.length ?: 0) > 0

    private fun entry(account: Account, kind: DemandKind, id: String, type: String): File {
        val accountKey = digest("${account.portal.url}\u0000${account.username}")
        return File(File(File(directory, accountKey), kind.name), "${digest(id)}.$type")
    }

    private suspend fun writeAtomically(file: File, bytes: ByteArray, durable: Boolean = true) {
        Files.createDirectories(file.parentFile!!.toPath())
        val staged = File(file.parentFile, "${file.name}.new")
        try {
            FileOutputStream(staged).use {
                it.write(bytes)
                if (durable) it.fd.sync()
            }
            currentCoroutineContext().ensureActive()
            Files.move(staged.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally {
            staged.delete()
        }
    }

    private suspend fun <T> onDisk(action: suspend () -> T): T = withContext(Dispatchers.IO) {
        diskLock.withLock {
            ensureActive()
            action()
        }
    }

    private inline fun <T> readOrMiss(read: () -> T): T? = try {
        read()
    } catch (_: IOException) {
        null
    } catch (_: JSONException) {
        null
    }

    private companion object {
        // Serializes file operations and clearing across cache instances in this process.
        val diskLock = Mutex()
        const val LEGACY_PAGE_FORMAT = -2
        const val PAGE_FORMAT = -3
        const val COVER_BASE = "https://image.tmdb.org/t/p/"
        val publicCover = Regex("(original|w[0-9]{2,4})/[a-zA-Z0-9_-]{16,64}[.](jpg|png|webp)")

        fun digest(value: String): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            val hex = "0123456789abcdef"
            return buildString(bytes.size * 2) {
                for (byte in bytes) {
                    val octet = byte.toInt() and 255
                    append(hex[octet ushr 4])
                    append(hex[octet and 15])
                }
            }
        }
    }
}