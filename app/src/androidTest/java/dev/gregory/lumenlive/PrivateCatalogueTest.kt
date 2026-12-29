package dev.gregory.lumenlive

import androidx.test.platform.app.InstrumentationRegistry
import dev.gregory.lumenlive.account.AccountStore
import dev.gregory.lumenlive.metadata.TitleMetadataCache
import dev.gregory.lumenlive.ui.displayTitle
import dev.gregory.lumenlive.ui.filterGenres
import dev.gregory.lumenlive.xtream.*
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.runBlocking
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Test
import org.junit.Assume.assumeTrue

/** Explicit, same-signature ADB operation. Never part of the viewer APK. */
class PrivateCatalogueTest {
    @Test fun curate() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("catalogue") == "curate")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val account = checkNotNull(AccountStore(app).load(false))
        val languages = BrowseLanguages.load(app)
        val cache = TitleMetadataCache(app)
        val api = XtreamClient()
        val out = File(checkNotNull(app.externalCacheDir), "lumen-curate.zip")
        check(out.createNewFile()) { "Remove the previous curation archive first" }
        try {
            val index = File.createTempFile("curate-", ".jsonl", app.cacheDir)
            try {
                ZipOutputStream(out.outputStream().buffered()).use { zip ->
                    zip.setLevel(0)
                    index.bufferedWriter().use { writer ->
                        runBlocking {
                            for (kind in DemandKind.entries) {
                                val groups = api.demandGroups(account, kind).eligibleDemandGroups(languages)
                                writeCuratedKind(account, languages, cache, kind, groups, zip, writer)
                            }
                        }
                    }
                    check(index.length() > 0) { "No eligible cached posters" }
                    // Android 11 can corrupt the next entry if the deflater level changes mid-archive.
                    zip.putNextEntry(ZipEntry("index.jsonl"))
                    index.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            } finally { index.delete() }
        } catch (failure: Throwable) {
            out.delete()
            throw failure
        }
    }

    internal suspend fun writeCuratedKind(
        account: Account, languages: BrowseLanguages, cache: TitleMetadataCache, kind: DemandKind,
        groups: List<Group>, zip: ZipOutputStream, index: Appendable,
    ) {
        val rows = linkedMapOf<String, DemandTitle>()
        val secrets = listOf(account.username, account.password, java.net.URI(account.portal.url).host)
        fun allowed(label: String): Boolean = label.any(Char::isLetterOrDigit) &&
            !unknown.containsMatchIn(label) && !LiveLabels.privateLabel(label) &&
            !unsafe.containsMatchIn(label) && secrets.none { label.contains(it, ignoreCase = true) }

        // A later occurrence can veto an ID. Do not touch any artwork until all pages are merged.
        for (group in groups) {
            if (!allowed(group.name)) continue
            for (row in cache.page(account, kind, group.id) ?: continue) {
                if (!usableDemandId(row.id)) continue
                val display = displayTitle(row.name)
                val trusted = (row.identityTrusted || row.legacyPage) && allowed(row.name) && allowed(display.title) &&
                    languages.title(row.name) && languages.title(display.title) &&
                    (row.alternateYear == null || display.year == null || display.year.toIntOrNull() == row.alternateYear)
                val candidate = row.copy(identityTrusted = trusted)
                rows[row.id] = rows[row.id]?.mergeIdentity(candidate) ?: candidate
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        for (row in rows.values) {
            if (!row.identityTrusted) continue
            val details = cache.read(account, kind, row.id) ?: continue
            if (details.genres.isEmpty() || details.genres.any {
                    !allowed(it) || !languages.title(it) || filterGenres(it).isEmpty()
                }) continue
            val display = displayTitle(row.name)
            val date = details.releaseDate?.trim()?.takeIf { it.isNotEmpty() }
            // Legacy pages are strictly local candidates, never a source for tracking.
            if (row.legacyPage && (display.year == null || display.year != date?.take(4))) continue
            if (date != null && (!allowed(date) || !releaseDate.matches(date))) continue
            val years = listOfNotNull(display.year?.toIntOrNull(), row.alternateYear, date?.take(4)?.toIntOrNull()).distinct()
            if (years.size > 1 || years.any { it !in 1888..2100 }) continue
            val art = cache.readPoster(account, kind, row.id)?.takeIf { it.isNotEmpty() } ?: continue
            val hash = digest.digest(row.id.toByteArray()).toHexString()
            val path = "${kind.name}/$hash.poster"
            zip.putNextEntry(ZipEntry(path))
            zip.write(art)
            zip.closeEntry()
            val record = JSONObject()
                .put("kind", kind.name).put("idHash", hash).put("poster", path)
                .put("title", display.title).put("year", years.singleOrNull() ?: JSONObject.NULL)
                .put("genres", JSONArray(details.genres.flatMap(::filterGenres).distinct()))
                .put("rating", details.rating?.takeIf { it in 0.0..10.0 } ?: JSONObject.NULL)
                .put("releaseDate", date ?: JSONObject.NULL)
            index.append(record.toString()).append('\n')
        }
    }

    private val unknown = Regex("""(?i)\b(?:unknown|unclassified|uncategorized|undefined|null|n/a)\b""")
    private val unsafe = Regex("""(?i)[\p{C}\\/@=%]|\b(?:https?|ftp|file|data|content):|[\p{L}\d-]+\.(?:[\p{L}]{2,}|\d+)\b""")
    private val releaseDate = Regex("""[0-9]{4}(?:-[0-9]{2}(?:-[0-9]{2})?)?""")

    @Test fun coverage() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("catalogue") == "coverage")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val account = checkNotNull(AccountStore(app).load(false))
        val api = XtreamClient()
        val preferences = BrowseLanguages.load(app)
        val cache = TitleMetadataCache(app)
        runBlocking {
            for (kind in DemandKind.entries) {
                val groups = api.demandGroups(account, kind).eligibleDemandGroups(preferences)
                    .filterNot { LiveLabels.privateLabel(it.name) }
                val unique = HashSet<String>()
                var pages = 0
                for (group in groups) {
                    val titles = cache.page(account, kind, group.id) ?: continue
                    pages++
                    for (title in titles) if (preferences.title(title.name) && !LiveLabels.privateLabel(title.name)) {
                        unique.add(title.id)
                    }
                }
                var details = 0
                var posters = 0
                var episodes = 0
                for (id in unique) {
                    if (cache.read(account, kind, id) != null) details++
                    if (cache.hasPoster(account, kind, id)) posters++
                    if (kind == DemandKind.Series && !cache.readEpisodes(account, id).isNullOrEmpty()) episodes++
                }
                val result = "$kind pages=$pages/${groups.size} unique=${unique.size} details=$details posters=$posters episodes=$episodes"
                InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply { putString("counts", result) })
            }
        }
    }

    @Test fun approvedPosters() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("catalogue") == "approved")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val account = checkNotNull(AccountStore(app).load(false))
        val key = MessageDigest.getInstance("SHA-256").digest(
            "${account.portal.url}\u0000${account.username}".toByteArray()).toHexString()
        val cache = TitleMetadataCache(app)
        val seed = checkNotNull(dev.gregory.lumenlive.metadata.SeedCatalogue.shared(app).value)
        var count = 0
        for (kind in DemandKind.entries) {
            val dir = File(app.noBackupFilesDir, "title-metadata-v1/$key/${kind.name}")
            val folder = seed.folder(dir)
            for (name in folder.keys.filter { it.endsWith(".poster.244") }) {
                val file = File(dir, name.removeSuffix(".244"))
                val grid = checkNotNull(cache.gridFile(file, 244))
                val full = checkNotNull(cache.readPosterFile(file))
                check(grid.compact && grid.bytes.contentEquals(folder.getValue(name).bytes()))
                check(full.contentEquals(folder.getValue(file.name).bytes()))
                check(cache.gridFile(file, 488)!!.bytes.contentEquals(full))
                for (data in listOf(grid.bytes, full)) {
                    val bitmap = checkNotNull(android.graphics.BitmapFactory.decodeByteArray(data, 0, data.size))
                    check(bitmap.width < bitmap.height && if (data === grid.bytes) bitmap.height == 305 else bitmap.height > 305)
                    bitmap.recycle()
                }
                count++
            }
        }
        check(count > 0 && count == args.getString("pairs")?.toInt()) { "Verified $count pairs" }
    }

    @Test fun verifyBundled() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("catalogue") == "verify")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val account = checkNotNull(AccountStore(app).load(false))
        val empty = java.nio.file.Files.createTempDirectory(app.cacheDir.toPath(), "check-seed").toFile()
        try {
            val cache = dev.gregory.lumenlive.metadata.TitleMetadataCache(app, empty)
            val pages = mutableMapOf<String, MutableList<Pair<Long, Int>>>()
            app.assets.openFd("catalogue.lumen").createInputStream().buffered().let { stream ->
                java.io.DataInputStream(stream).use { input ->
                    check(input.readInt() == 0x4c554d31)
                    repeat(input.readInt()) {
                        val name = input.readUTF()
                        input.readLong()
                        val offset = input.readLong()
                        val size = input.readInt()
                        if (name.endsWith(".page")) pages.getOrPut(name.split('/')[1]) { mutableListOf() }.add(offset to size)
                    }
                }
            }
            kotlinx.coroutines.runBlocking {
                for (kind in dev.gregory.lumenlive.xtream.DemandKind.values()) {
                    var hit = false
                    for ((offset, size) in pages.getValue(kind.name)) {
                        val ids = app.assets.openFd("catalogue.lumen").use { fd ->
                            fd.createInputStream().use { stream ->
                                check(stream.skip(offset) == offset)
                                val bytes = ByteArray(size)
                                java.io.DataInputStream(stream).readFully(bytes)
                                val input = java.io.DataInputStream(bytes.inputStream())
                                if (input.readInt() != -2) emptyList() else List(input.readInt()) {
                                    input.readUTF().also { repeat(3) { input.readUTF() } }
                                }
                            }
                        }
                        for (id in ids) {
                            if (cache.read(account, kind, id) == null) continue
                            val art = cache.readPoster(account, kind, id) ?: continue
                            if (kind.name == "Series" && cache.readEpisodes(account, id).isNullOrEmpty()) continue
                            check(android.graphics.BitmapFactory.decodeByteArray(art, 0, art.size) != null)
                            hit = true
                            break
                        }
                        if (hit) break
                    }
                    check(hit) { "Missing bundled $kind" }
                }
            }
            check(empty.walk().none { it.isFile })
        } finally { empty.deleteRecursively() }
    }

    @Test fun exportCatalogue() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("catalogue") == "export")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val account = checkNotNull(AccountStore(app).load(false))
        val key = MessageDigest.getInstance("SHA-256").digest(
            "${account.portal.url}\u0000${account.username}".toByteArray()).joinToString("") { "%02x".format(it) }
        val root = File(app.noBackupFilesDir, "title-metadata-v1/$key")
        val names = Regex("[a-f0-9]{64}[.](details|episodes|poster|page)")
        val out = File(checkNotNull(app.externalCacheDir), "lumen-private-catalogue.zip")
        check(out.createNewFile())
        var count = 0
        try {
            ZipOutputStream(out.outputStream().buffered()).use { zip ->
                zip.setLevel(1)
                for (kind in listOf("Movies", "Series")) {
                    for (file in File(root, kind).listFiles().orEmpty()) {
                        if (!file.name.matches(names) || !file.isFile || file.length() == 0L) continue
                        zip.putNextEntry(ZipEntry("$key/$kind/${file.name}").apply { time = file.lastModified() })
                        file.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                        count++
                    }
                }
            }
            check(count > 0)
            println("Exported $count records, ${out.length()} bytes")
        } catch (failure: Throwable) {
            out.delete()
            throw failure
        }
    }
}
