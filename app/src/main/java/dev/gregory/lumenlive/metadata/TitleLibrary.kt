package dev.gregory.lumenlive.metadata

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import dev.gregory.lumenlive.xtream.Account
import dev.gregory.lumenlive.xtream.DemandEpisode
import dev.gregory.lumenlive.xtream.DemandKind
import dev.gregory.lumenlive.xtream.DemandTitle
import dev.gregory.lumenlive.xtream.XtreamClient
import dev.gregory.lumenlive.xtream.XtreamFailure
import dev.gregory.lumenlive.xtream.demandEpisodes
import dev.gregory.lumenlive.xtream.demandTitles
import dev.gregory.lumenlive.xtream.fetchTitlePoster
import dev.gregory.lumenlive.xtream.titleInfo
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

// Disk comes first on each resume: the Android job writes without publishing to this flow.
// The caller owns cancellation when the panel closes or switches title/account.
internal suspend fun <T : Any> StateFlow<Pair<DemandKind, String>?>.awaitRecoveredPoster(
    kind: DemandKind, id: String, read: suspend () -> T?,
): T = read() ?: mapNotNull { updated ->
    if (updated?.first == kind && updated.second == id) read() else null
}.first()

/** Title presentation and account-scoped caches, separate from credentials and playback. */
internal class TitleLibrary(private val store: TitleMetadataCache, private val scope: CoroutineScope) {
    constructor(context: Context, scope: CoroutineScope) : this(TitleMetadataCache(context), scope)
    private val writes = Mutex()
    private data class Activity(val requests: Int = 0, val input: Long = 0)
    private val activity = MutableStateFlow(Activity())
    private var idleJob: Job? = null
    @Volatile private var generation = 0L
    private val thumbnails = GridThumbnails(scope, store, ::yieldToRemote)
    val lastArtwork = MutableStateFlow<Pair<DemandKind, String>?>(null)

    @Volatile private var lastInput = 0L
    fun interruptIdle() {
        lastInput = android.os.SystemClock.uptimeMillis()
        activity.update { it.copy(input = it.input + 1) }
    }

    // Give held D-pad keys priority over the next whole-category parse, not the first page.
    suspend fun yieldToRemote() {
        while (true) {
            val remaining = lastInput + 350L - android.os.SystemClock.uptimeMillis()
            if (remaining <= 0L) return
            delay(remaining)
        }
    }

    suspend fun <T> foreground(block: suspend () -> T): T {
        activity.update { it.copy(requests = it.requests + 1) }
        return try { block() } finally {
            activity.update { it.copy(requests = it.requests - 1, input = it.input + 1) }
        }
    }

    // Main-thread owner. Network and poster work are children, never launched into the player scope.
    suspend fun cacheWhileIdle(api: XtreamClient, account: Account) = coroutineScope {
        val job = currentCoroutineContext().job
        idleJob?.cancelAndJoin()
        idleJob = job
        try {
            withContext(Dispatchers.IO) {
                val pass = IdleTitles(store, api, account, onArtwork = { kind, id -> lastArtwork.value = kind to id })
                activity.collectLatest {
                    if (it.requests != 0) return@collectLatest
                    delay(5000)
                    var backoff = 5000L
                    while (true) {
                        try {
                            pass.resume()
                            break
                        } catch (failure: XtreamFailure) {
                            if (!failure.retryIdle) throw failure
                            delay(backoff)
                            backoff = (backoff * 2).coerceAtMost(300000L)
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A denied request or storage failure stops this idle pass, not browsing.
        } finally {
            if (idleJob === job) idleJob = null
        }
    }

    suspend fun titles(api: XtreamClient, account: Account, kind: DemandKind, group: String): List<DemandTitle> {
        val session = generation
        store.page(account, kind, group)?.let { return it }
        val rows = api.demandTitles(account, kind, group)
        writes.withLock {
            if (session == generation) try { store.writePage(account, kind, group, rows) }
            catch (_: IOException) { /* The page is still usable without persistence. */ }
        }
        return rows
    }
    private data class PosterKey(val portal: String, val user: String, val kind: DemandKind, val id: String)
    private val posters = LinkedHashMap<PosterKey, Deferred<Unit>>(8, .75f, true)

    private fun posterKey(account: Account, kind: DemandKind, id: String) =
        PosterKey(account.portal.url, account.username, kind, id)

    // A visible card and an OK press can request the same title. Share only that lookup;
    // never hold the global storage lock while the grid waits for a network response.
    private val titleLocks = Array(64) { Mutex() }
    private fun titleLock(id: String) = titleLocks[id.hashCode() and titleLocks.lastIndex]

    suspend fun details(api: XtreamClient, account: Account, kind: DemandKind, title: DemandTitle): TitleMetadata {
        val id = title.id
        return titleLock(id).withLock {
            writes.withLock {
                store.read(account, kind, title)?.let { cached ->
                    if (cached.fromPublicCatalogue && title.posterUrl != null && !store.hasPublicPoster(kind, title)) {
                        startPoster(account, kind, id, title.posterUrl)
                    }
                    cached
                } ?: api.titleInfo(account, kind, id).let { result ->
                    result.episodes?.takeIf { it.isNotEmpty() }?.let { store.writeEpisodes(account, id, it) }
                    store.write(account, kind, id, result.metadata)
                    result.metadata.posterUrl?.let { startPoster(account, kind, id, it) }
                    result.metadata
                }
            }
        }
    }

    suspend fun episodes(api: XtreamClient, account: Account, id: String, refresh: Boolean = false): List<DemandEpisode> = writes.withLock {
        if (!refresh) store.readEpisodes(account, id)?.takeIf { it.isNotEmpty() }?.let { return@withLock it }
        // An episode payload can be valid without the optional presentation section.
        val release = store.read(account, DemandKind.Series, id)?.releaseDate?.take(10)
        val upcoming = release != null && runCatching {
            java.time.LocalDate.parse(release).isAfter(java.time.LocalDate.now())
        }.getOrDefault(false)
        api.demandEpisodes(account, id, upcoming = upcoming).also { rows ->
            if (rows.isNotEmpty()) store.writeEpisodes(account, id, rows)
        }
    }

    private suspend fun startPoster(account: Account, kind: DemandKind, id: String, url: String) {
        val key = posterKey(account, kind, id)
        if (key in posters) return
        if (posters.size >= 8) posters.remove(posters.keys.first())?.cancelAndJoin()
        posters[key] = scope.async(Dispatchers.IO) {
            try {
                if (store.readPoster(account, kind, id) == null) {
                    fetchTitlePoster(url)?.let {
                        store.writePoster(account, kind, id, it)
                        lastArtwork.value = kind to id
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Details remain usable if the provider's artwork fails to load.
            }
        }
    }

    suspend fun poster(account: Account, kind: DemandKind, title: DemandTitle): Bitmap? {
        val id = title.id
        val cached = store.readPoster(account, kind, id) ?: run {
            writes.withLock { posters[posterKey(account, kind, id)] }?.join()
            store.readPoster(account, kind, id)
        }
        return cached?.let { decodePoster(it, 640) }
            ?: store.readPublicPoster(kind, title)?.let { decodePoster(it, 640) }
    }

    // A cached page can expose fifteen images in one frame. Bound disk and decode work too.
    private val gridDecoder = Dispatchers.IO.limitedParallelism(2)
    private val visibleLoads = Semaphore(4)
    private val infoLoads = Semaphore(2)

    // Owned by the viewport, not the idle worker. Never hold the playback/details mutex over HTTP.
    suspend fun visiblePoster(api: XtreamClient, account: Account, kind: DemandKind, title: DemandTitle, cardHeight: Int): Bitmap? {
        val session = generation
        val id = title.id
        val artwork = visibleLoads.withPermit {
            if (session != generation) return null
            recoveredCover(account, kind, title, cardHeight)?.let { return it }
            val image = title.posterUrl?.let { fetchTitlePoster(it) } ?: infoLoads.withPermit {
                val fallback = titleLock(id).withLock {
                    if (session != generation || store.complete(account, kind, id)) return null
                    val result = api.titleInfo(account, kind, id)
                    writes.withLock {
                        if (session != generation) return null
                        try {
                            if (store.read(account, kind, id) == null) store.write(account, kind, id, result.metadata)
                            result.episodes?.takeIf { it.isNotEmpty() }?.let {
                                if (store.readEpisodes(account, id) == null) store.writeEpisodes(account, id, it)
                            }
                        } catch (_: IOException) { /* Still display available art. */ }
                    }
                    result.metadata.posterUrl?.takeUnless { it == title.posterUrl }
                }
                fallback?.let { fetchTitlePoster(it) }
            } ?: return null
            val slot = writes.withLock {
                if (session != generation) return null
                try {
                    store.writeGridPoster(account, kind, id, image, cardHeight).also {
                        lastArtwork.value = kind to id
                    }
                } catch (_: IOException) { null } // Keep the visible image in memory.
            }
            GridArtwork(image, slot)
        }
        return decodeGrid(cardHeight, artwork, session)
    }

    suspend fun recoveredCover(account: Account, kind: DemandKind, title: DemandTitle, cardHeight: Int): Bitmap? {
        val session = generation
        val id = title.id
        store.gridArtwork(account, kind, id, cardHeight)?.let { artwork ->
            decodeGrid(cardHeight, artwork, session) { store.readPoster(account, kind, id) }?.let { return it }
        }
        if (session != generation) return null
        val portable = store.publicGridArtwork(kind, title, cardHeight) ?: return null
        return decodeGrid(cardHeight, portable, session) { store.readPublicPoster(kind, title) }
    }

    private suspend fun decodeGrid(
        height: Int, art: GridArtwork, session: Long, original: suspend () -> ByteArray? = { null },
    ): Bitmap? {
        if (session != generation) return null
        if (art.compact) {
            withContext(gridDecoder) { BitmapFactory.decodeByteArray(art.bytes, 0, art.bytes.size) }?.let {
                GridStats.displayed(compact = true)
                return it
            }
        }
        val bytes = if (art.compact) original() ?: return null else art.bytes
        val bitmap = decodePoster(bytes, height * 2) ?: return null
        GridStats.displayed(compact = false)
        art.slot?.let { thumbnails.schedule(it, bitmap, height, bytes.size) { session == generation } }
        return bitmap
    }

    private suspend fun decodePoster(bytes: ByteArray, edge: Int): Bitmap? =
        withContext(gridDecoder) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth < 1 || bounds.outHeight < 1) return@withContext null
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > edge) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        }

    suspend fun saved(account: Account, kind: DemandKind, titles: List<DemandTitle>): Map<String, TitleMetadata> =
        store.saved(account, kind, titles)

    suspend fun clear() = writes.withLock {
        generation++
        thumbnails.reset()
        idleJob?.cancelAndJoin()
        lastArtwork.value = null
        for (poster in posters.values) poster.cancelAndJoin()
        posters.clear()
        store.clear()
    }
}