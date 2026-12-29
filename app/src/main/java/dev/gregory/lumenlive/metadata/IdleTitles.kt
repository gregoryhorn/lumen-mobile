package dev.gregory.lumenlive.metadata

import dev.gregory.lumenlive.xtream.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal val XtreamFailure.retryIdle: Boolean
    get() = networkFailure || status == 408 || status in 500..599

/** One serial, interruptible pass. Keep cursors across remote input, not across accounts.
 * The page and completed details/poster files are the checkpoints across restarts. */
internal class IdleTitles(
    private val store: TitleMetadataCache,
    private val api: XtreamClient,
    private val account: Account,
    private val onArtwork: (DemandKind, String) -> Unit = { _, _ -> },
    private val poster: suspend (String) -> ByteArray? = ::fetchTitlePoster,
) {
    private sealed interface Work
    private class Page(val kind: DemandKind, val id: String, var offset: Int = 0) : Work
    private data class Title(val kind: DemandKind, val id: String) : Work
    private val groups = mutableMapOf<DemandKind, List<Group>>()
    private val pending = ArrayDeque<Work>()
    private val deferred = linkedSetOf<Work>()
    private val refresh = linkedSetOf<Title>()
    private var retryCause: XtreamFailure? = null
    private var indexed = false
    private var finishedAt: Long? = null

    suspend fun resume() {
        finishedAt?.let {
            if (System.currentTimeMillis() - it in 0L until PAGE_LIFETIME) return
            groups.clear()
            indexed = false
            finishedAt = null
        }
        if (!store.roomForIdleWork()) return
        for (kind in DemandKind.entries) {
            if (kind !in groups) {
                groups[kind] = api.demandGroups(account, kind).eligibleDemandGroups(api.languages)
                delay(500)
            }
        }
        if (!indexed) {
            for (index in 0 until groups.values.maxOf { it.size }) {
                for ((kind, list) in groups) list.getOrNull(index)?.let { pending.add(Page(kind, it.id)) }
            }
            indexed = true
        }
        while (pending.isNotEmpty() || refresh.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            // Prioritize missing titles over rechecking a large, already playable library.
            if (pending.isEmpty()) {
                pending.addAll(refresh)
                refresh.clear()
            }
            when (val work = pending.first()) {
                is Title -> if (!tryTitle(work)) return
                is Page -> {
                    val rows = store.page(account, work.kind, work.id) ?: run {
                        if (!store.roomForIdleWork()) return
                        delay(500)
                        try {
                            api.demandTitles(account, work.kind, work.id).also {
                                store.writePage(account, work.kind, work.id, it)
                            }
                        } catch (failure: XtreamFailure) {
                            handleFailure(work, failure)
                            emptyList()
                        }
                    }
                    // Warm both destinations before tackling long tail pages.
                    val end = if (work.offset == 0) minOf(rows.size, 2) else rows.size
                    while (work.offset < end) {
                        val row = rows[work.offset]
                        if (api.languages.title(row.name) && !tryTitle(Title(work.kind, row.id), fromPage = true)) return
                        work.offset++
                    }
                    if (work.offset < rows.size) pending.addLast(work)
                }
            }
            pending.removeFirst()
        }
        // Keep failures across interruptions, but never retry in the same sweep.
        retryCause?.let { failure ->
            pending.addAll(deferred)
            deferred.clear()
            retryCause = null
            throw failure
        }
        finishedAt = System.currentTimeMillis()
    }

    private suspend fun tryTitle(title: Title, fromPage: Boolean = false): Boolean {
        if (title in deferred || title in refresh) return true
        if (store.complete(account, title.kind, title.id)) {
            if (title.kind != DemandKind.Series || !store.seriesRefreshDue(account, title.id)) return true
            if (fromPage) {
                refresh.add(title)
                return true
            }
        }
        if (!store.roomForIdleWork()) return false
        delay(750)
        try {
            warm(title.kind, title.id)
        } catch (failure: XtreamFailure) {
            handleFailure(title, failure)
        }
        return true
    }

    private fun handleFailure(work: Work, failure: XtreamFailure) {
        if (failure.status in listOf(401, 403, 429)) throw failure
        if (failure.retryIdle) {
            deferred.add(work)
            retryCause = failure
        }
    }

    suspend fun warm(kind: DemandKind, id: String) {
        if (store.complete(account, kind, id) && (kind != DemandKind.Series || !store.seriesRefreshDue(account, id))) return
        val info = api.titleInfo(account, kind, id)
        info.episodes?.takeIf { it.isNotEmpty() }?.let { store.writeEpisodes(account, id, it) }
        store.write(account, kind, id, info.metadata)
        val url = info.metadata.posterUrl ?: return
        if (store.hasPoster(account, kind, id)) return
        val bytes = poster(url)
        if (bytes == null) {
            // A rejected or missing image is terminal. Exceptions and cancellation still
            // leave posterExpected set so the next pass can recover with a fresh URL.
            store.write(account, kind, id, info.metadata.copy(posterUrl = null))
            return
        }
        store.writePoster(account, kind, id, bytes)
        onArtwork(kind, id)
    }
}
