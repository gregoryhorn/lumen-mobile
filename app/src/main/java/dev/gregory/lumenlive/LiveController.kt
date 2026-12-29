package dev.gregory.lumenlive

import android.content.Context
import android.os.Trace
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import dev.gregory.lumenlive.account.AccountStore
import dev.gregory.lumenlive.account.LiveRecents
import dev.gregory.lumenlive.account.automaticGroup
import dev.gregory.lumenlive.guide.ChannelIndex
import dev.gregory.lumenlive.guide.LiveCategories
import dev.gregory.lumenlive.guide.LiveGuideCache
import dev.gregory.lumenlive.guide.LiveGroupCache
import dev.gregory.lumenlive.guide.LiveGenre
import dev.gregory.lumenlive.guide.withGenres
import dev.gregory.lumenlive.guide.channelFromKey
import dev.gregory.lumenlive.guide.guideIsFresh
import dev.gregory.lumenlive.guide.indexCachedLiveGroup
import dev.gregory.lumenlive.metadata.TitleLibrary
import dev.gregory.lumenlive.playback.LivePlayback
import dev.gregory.lumenlive.xtream.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

internal class LiveController(
    context: Context,
    private val scope: CoroutineScope,
    persistGuide: Boolean = false,
    private val restoreLineup: Boolean = false,
) {
    private val store = AccountStore(context)
    private val diskGroups = LiveGroupCache(context)
    private val diskGuide = if (persistGuide) LiveGuideCache(context.noBackupFilesDir) else null
    val titleLibrary = TitleLibrary(context, scope)
    private val storeLock = Mutex()
    private val appContext = context.applicationContext
    var languages by mutableStateOf(BrowseLanguages.load(context))
        private set
    private val api = XtreamClient().also { it.languages = languages }

    fun updateLanguages(value: BrowseLanguages) {
        if (value == languages || busy) return
        val tightened = (languages.arabic && !value.arabic) || (languages.other && !value.other)
        value.store(appContext)
        api.languages = value
        languages = value
        if (restoreLineup) {
            refreshLanguages(value, tightened)
            return
        }
        clearGroups()
        clearGuide()
        categories = LiveCategories()
        catalog = null
        refresh()
    }
    val playback = LivePlayback(context, api.mediaHttp)
    var catalog by mutableStateOf<Catalog?>(null, referentialEqualityPolicy())
        private set
    var categories by mutableStateOf(LiveCategories())
        private set
    var guideChannels by mutableStateOf(ChannelIndex.Empty)
        private set
    var account by mutableStateOf<Account?>(null)
        private set
    var busy by mutableStateOf(true)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    private var selectedGroup by mutableStateOf<Group?>(null)
    val group get() = selectedGroup?.id
    val groupName get() = selectedGroup?.name
    var genres by mutableStateOf(emptySet<LiveGenre>())
        private set
    var query by mutableStateOf("")
        private set
    var schedules by mutableStateOf<Map<String, List<Program>>>(emptyMap())
        private set
    var channel by mutableStateOf<Channel?>(null)
        private set
    var returnKey by mutableStateOf<String?>(null)
        private set
    private var recents = LiveRecents()
    var lastChannelInGroup by mutableStateOf<String?>(null)
        private set
    val adultPlayback get() = channel?.let { station ->
        selectedGroup?.let { it.id != station.groupId || LiveLabels.privateLabel(it.name) } != false ||
            LiveLabels.privateLabel(station.name)
    } == true
    var editing by mutableStateOf(false)
        private set
    private var enquiry: Job? = null
    private var traceCookie = 0
    private var epoch = 0L
    private val guideSlots = Semaphore(2)
    private val loadedAt = mutableMapOf<String, Long>()
    private val guideWork = mutableMapOf<String, Job>()
    private var filterWork: Job? = null
    private var requestedQuery = ""
    private var groupRows = ChannelIndex.Empty
    private var retryGroup: Group? = null
    private val groupCache = LinkedHashMap<String, ChannelIndex>(8, 0.75f, true)
    private var lineup = ChannelIndex.Empty

    init { refresh(restore = true) }

    private fun refreshLanguages(value: BrowseLanguages, tightened: Boolean) {
        val active = account ?: return
        val current = selectedGroup?.takeUnless { LiveLabels.privateLabel(it.name) }
        val rows = groupRows.channels
        // The old catalogue and other cached groups were filtered under different rules.
        catalog = null
        categories = LiveCategories()
        retryGroup = null
        groupCache.clear()
        if (tightened || current == null) {
            filterWork?.cancel()
            guideChannels = ChannelIndex.Empty
        }
        perform {
            val eligible = current?.let { withContext(Dispatchers.Default) { indexCachedLiveGroup(it, rows, value) } }
            if (current != null && eligible != null) {
                categories = LiveCategories(listOf(current))
                retainGuide(eligible)
                publishGroup(current, eligible, keepSearch = true)
            } else {
                clearSelectedGroup()
                clearGuide()
                showSavedLineup(active, recents)
            }
            connectRestored(active, recents, legacy = false)
        }
    }

    fun refresh(restore: Boolean = false) {
        perform {
            if (restore) {
                val (saved, pending, legacy) = startupTrace("Lumen.LoadSavedAccount") {
                    stored { store.restore(BuildConfig.DEBUG) }
                } ?: return@perform
                account = saved
                if (restoreLineup && !legacy) startupTrace("Lumen.RestoreSavedLineup") { showSavedLineup(saved, pending) }
                connectRestored(saved, pending, legacy)
            } else {
                val active = account ?: return@perform
                val old = catalog
                if (restoreLineup && old == null) {
                    connectRestored(active, recents, legacy = false)
                    return@perform
                }
                // Reconsider inferred empties, even if the provider cannot refresh its category list.
                categories = LiveCategories(old?.groups.orEmpty())
                groupCache.clear()
                disk { diskGroups.clear() }
                val fresh = if (old == null) api.connect(active) else api.catalog(active, old.allowedFormats)
                openCatalog(active, fresh, group ?: retryGroup?.id, refreshGuide = true)
            }
        }
    }

    fun edit(open: Boolean) { if (!busy) { editing = open; message = null } }

    private suspend fun showSavedLineup(active: Account, pending: LiveRecents) {
        val id = pending.group ?: return
        val target = disk { diskGroups.startupGroup(active, id) }?.takeIf { languages.category(it.name) } ?: return
        val cached = disk { diskGroups.read(active, id) } ?: return
        val rows = withContext(Dispatchers.Default) {
            indexCachedLiveGroup(target, cached.filterNot { LiveLabels.privateLabel(it.name) }, languages)
        } ?: return
        categories = LiveCategories(listOf(target))
        recents = pending
        publishGroup(target, rows, keepSearch = true)
    }

    private suspend fun connectRestored(active: Account, pending: LiveRecents, legacy: Boolean) {
        val fresh = try {
            val formats = startupTrace("Lumen.ProviderAuth") { api.authenticate(active) }
            startupTrace("Lumen.ProviderCategories") { api.catalog(active, formats) }
        } catch (failure: XtreamFailure) {
            if (restoreLineup && (failure.accountDenied || failure.status == 401 || failure.status == 403)) {
                leavePlayback()
                clearGroups()
                clearGuide()
                categories = LiveCategories()
                disk { diskGroups.clear(); diskGuide?.clear() }
            }
            throw failure
        }
        if (restoreLineup && pending.group != null && automaticGroup(fresh.groups, pending.group)?.id != pending.group) {
            disk { diskGroups.invalidate(active, pending.group) }
        }
        openCatalog(active, fresh, pending.group, pending = pending, legacy = legacy, freshLineup = restoreLineup)
    }

    fun connect(url: String, username: String, password: String) {
        if (busy) return
        if (username.isBlank() || password.isEmpty()) { message = "Enter the portal, username and password."; return }
        val portal = try { Portal.parse(url, BuildConfig.DEBUG) } catch (_: Exception) {
            message = "Enter a valid HTTPS portal URL."; return
        }
        val candidate = try { Account(portal, username, password) } catch (error: XtreamFailure) {
            message = error.userMessage; return
        }
        perform {
            val fresh = api.connect(candidate)
            val first = automaticGroup(fresh.groups, null)
            // A failed edit must not displace the previous account or its rows.
            val replacing = account != null
            val changingAccount = replacing && (account?.portal?.url != candidate.portal.url || account?.username != candidate.username)
            val initial = if (replacing && first != null) fetchGroup(candidate, fresh, first) else null
            stored { store.save(candidate) }
            if (replacing) disk {
                diskGroups.clear()
                if (changingAccount) titleLibrary.clear()
            }
            leavePlayback()
            clearGuide()
            clearGroups()
            genres = emptySet()
            recents = LiveRecents(); lastChannelInGroup = null; returnKey = null
            account = candidate; catalog = fresh; editing = false
            categories = LiveCategories(fresh.groups)
            if (changingAccount) disk { diskGuide?.clear() }
            if (first != null) {
                if (initial == null) loadGroup(candidate, fresh, first)
                else {
                    cacheLineup(candidate, first, initial)
                    publishGroup(first, initial)
                }
            }
        }
    }

    fun signOut() {
        enquiry?.cancel()
        leavePlayback()
        clearGuide()
        clearGroups()
        categories = LiveCategories()
        genres = emptySet()
        account = null; catalog = null; recents = LiveRecents(); lastChannelInGroup = null; returnKey = null; editing = false
        perform {
            try { stored { store.clear() } }
            finally {
                disk { diskGuide?.clear() }
                disk { diskGroups.clear(); titleLibrary.clear() }
            }
        }
    }

    fun selectGroup(id: String) {
        val active = account ?: return
        val snapshot = catalog ?: return
        val target = categories.groups.firstOrNull { it.id == id } ?: return
        groupCache[id]?.let { rows ->
            enquiry?.cancel()
            enquiry = null
            message = null
            busy = false
            publishGroup(target, rows, keepSearch = group == null || group == target.id)
            return
        }
        perform { loadGroup(active, snapshot, target, keepSearch = group == null || group == target.id) }
    }

    fun retryChannels() {
        if (busy) return
        val active = account
        val snapshot = catalog
        val target = retryGroup ?: selectedGroup
        when (liveRetry(active != null, snapshot != null, categories.groups.any { it.id == target?.id })) {
            LiveRetry.Restore -> refresh(restore = true)
            LiveRetry.Catalog -> refresh()
            LiveRetry.Category -> perform {
                loadGroup(checkNotNull(active), checkNotNull(snapshot), checkNotNull(target), force = true, keepSearch = true)
            }
        }
    }

    suspend fun genrePreview(selection: Set<LiveGenre>): Int {
        val all = groupRows
        val label = groupName.orEmpty()
        val search = requestedQuery
        return withContext(Dispatchers.Default) { all.search(search).withGenres(label, selection).channels.size }
    }

    fun applyGenres(selection: Set<LiveGenre>) {
        if (genres == selection) return
        genres = selection
        updateSearch()
    }

    fun search(text: String = "") {
        val trimmed = text.trim()
        returnKey = null
        if (requestedQuery == trimmed) return
        requestedQuery = trimmed
        updateSearch()
    }

    fun focusOnReturn(key: String?) { returnKey = key }

    fun loadVisible(visible: List<Channel>) {
        val active = account ?: return
        val generation = epoch
        val visibleGroup = selectedGroup
        val now = System.currentTimeMillis() / 1000
        val candidates = visible.distinctBy { it.id }
        val wanted = candidates.mapTo(HashSet()) { it.id }
        // Keep overlapping rows queued or in flight; only cancel rows that left the viewport.
        guideWork.entries.removeAll { (id, job) ->
            if (id in wanted) false else { job.cancel(); true }
        }
        for (station in candidates) {
            val id = station.id
            if (guideWork[id]?.isCompleted == false) continue
            val last = loadedAt[id]
            if (last != null && guideIsFresh(schedules[id].orEmpty(), last, now)) continue
            guideWork[id] = scope.launch {
                if (last == null && diskGuide != null) {
                    val saved = disk { diskGuide.read(active, visibleGroup, station) }
                    if (generation != epoch || !isActive) return@launch
                    if (saved != null && visibleGroup == selectedGroup) {
                        publishSchedule(id, saved.programs, saved.fetchedAt, wanted)
                        if (guideIsFresh(saved.programs, saved.fetchedAt, System.currentTimeMillis() / 1000)) return@launch
                    }
                }
                val data = try {
                    guideSlots.withPermit { api.guide(active, station) }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    // Retry on a later visibility update; don't publish a false empty schedule.
                    delay(30_000)
                    return@launch
                }
                if (generation != epoch || !isActive) return@launch
                val fetchedAt = System.currentTimeMillis() / 1000
                publishSchedule(id, data, fetchedAt, wanted)
                if (diskGuide != null && visibleGroup == selectedGroup) {
                    disk { diskGuide.record(active, visibleGroup, station, fetchedAt, data) }
                }
            }
        }
    }

    private fun publishSchedule(id: String, programs: List<Program>, fetchedAt: Long, wanted: Set<String>) {
        val next = schedules.toMutableMap()
        next.remove(id)
        if (next.size >= 192) {
            val oldest = next.keys.firstOrNull { it !in wanted } ?: next.keys.first()
            next.remove(oldest); loadedAt.remove(oldest)
        }
        next[id] = programs
        loadedAt[id] = fetchedAt
        schedules = next
    }

    fun watch(station: Channel, origin: String, from: ChannelIndex) {
        if (channel != null) return
        returnKey = origin; lineup = from
        tune(station)
    }

    fun adjacent(delta: Int): Channel? = lineup.adjacent(channel?.id, delta)
    fun step(delta: Int) { adjacent(delta)?.let(::tune) }
    fun retry() { if (playback.phase == dev.gregory.lumenlive.playback.Phase.Failed) channel?.let(::tune) }

    fun leavePlayback() { playback.stop(); api.clearMediaSession(); channel = null; lineup = ChannelIndex.Empty }

    // Unlike Back, leaving the app must not return to a private lineup or an in-flight request.
    fun onBackground() {
        val privateGroup = selectedGroup?.let { LiveLabels.privateLabel(it.name) } == true
        val privateRequest = retryGroup?.let { LiveLabels.privateLabel(it.name) } == true
        val returning = channelFromKey(returnKey)?.let(groupRows::channel)
        if (adultPlayback || returning?.let { LiveLabels.privateLabel(it.name) } == true) returnKey = null
        leavePlayback()
        loadVisible(emptyList())
        if (!privateGroup && !privateRequest) return
        enquiry?.cancel()
        busy = false
        retryGroup = null
        message = null
        if (privateGroup) {
            clearSelectedGroup()
            clearGuide()
            val previous = categories.groups.firstOrNull { it.id == recents.group } ?: return
            groupCache[previous.id]?.let { publishGroup(previous, it) }
        }
    }

    private fun tune(station: Channel) {
        val active = account ?: return
        val origin = selectedGroup
        channel = station
        loadVisible(listOf(station))
        try {
            playback.stop()
            api.clearMediaSession()
            playback.tune(api.stream(active, station, catalog?.allowedFormats.orEmpty())) {
                if (origin == selectedGroup) remember(recents.tuned(origin, station))
            }
        } catch (_: Exception) { playback.failed() }
    }

    private fun remember(next: LiveRecents) {
        val active = account ?: return
        lastChannelInGroup = next.channel.takeIf { next.channelGroup == group }
        if (next == recents) return
        recents = next
        persist { store.remember(active, next) }
    }

    private suspend fun openCatalog(
        active: Account, fresh: Catalog, preferred: String?, refreshGuide: Boolean = false,
        pending: LiveRecents = recents, legacy: Boolean = false, freshLineup: Boolean = false,
    ) {
        catalog = fresh
        categories = LiveCategories(fresh.groups)
        val checked = pending.checked(fresh.groups)
        val target = automaticGroup(fresh.groups, preferred)
        // Never expose the restored ID to focus until the matching lineup has been checked.
        recents = if (legacy) LiveRecents() else checked
        if (!legacy && checked != pending) persist { store.remember(active, checked) }
        if (group != null && group != target?.id) {
            // The previous group is no longer offered; don't leave its rows visible.
            clearGroups()
            clearGuide()
        }
        if (target != null) loadGroup(active, fresh, target, force = refreshGuide || freshLineup,
            keepSearch = target.id == group || group == null, refreshGuide = refreshGuide, legacy = checked.takeIf { legacy })
        else retryGroup = null
    }

    private suspend fun fetchGroup(active: Account, snapshot: Catalog, target: Group): ChannelIndex {
        val rows = try {
            api.channels(active, target, snapshot.hiddenGroupIds)
        } catch (e: CancellationException) { throw e }
        catch (e: XtreamFailure) { throw XtreamFailure("Could not load ${target.name}. ${e.userMessage}", e.status) }
        catch (_: Exception) { throw XtreamFailure("Could not load ${target.name}. Try again.") }
        return withContext(Dispatchers.Default) { ChannelIndex.build(rows) }
    }

    private suspend fun loadGroup(
        active: Account, snapshot: Catalog, target: Group, force: Boolean = false,
        keepSearch: Boolean = false, refreshGuide: Boolean = false, legacy: LiveRecents? = null,
    ) {
        retryGroup = target
        val cached = if (force || legacy != null || LiveLabels.privateLabel(target.name)) null else {
            // Legacy empty files may have been filtered by older eligibility rules. Recheck them on demand.
            groupCache[target.id] ?: disk { diskGroups.read(active, target.id) }?.let { saved ->
                withContext(Dispatchers.Default) { indexCachedLiveGroup(target, saved, languages) }
            }
        }
        val rows = cached ?: startupTrace("Lumen.ProviderLineup") { fetchGroup(active, snapshot, target) }.also { fresh ->
            cacheLineup(active, target, fresh)
            if (restoreLineup && fresh.channels.isEmpty()) disk { diskGroups.invalidate(active, target.id) }
        }
        if (refreshGuide || (restoreLineup && group == target.id && rows.channels.isEmpty())) clearGuide()
        publishGroup(target, rows, keepSearch, legacy)
    }

    private suspend fun cacheLineup(active: Account, target: Group, rows: ChannelIndex) {
        if (rows.channels.isEmpty() || LiveLabels.privateLabel(target.name)) return
        val saved = if (restoreLineup) withContext(Dispatchers.Default) {
            rows.channels.filterNot { LiveLabels.privateLabel(it.name) }
        } else rows.channels
        if (saved.isNotEmpty()) disk { diskGroups.write(active, target.id, saved, target.name.takeIf { restoreLineup }) }
    }

    private inline fun <T> startupTrace(name: String, block: () -> T): T {
        if (!restoreLineup || !Trace.isEnabled()) return block()
        val cookie = ++traceCookie
        Trace.beginAsyncSection(name, cookie)
        return try { block() } finally { Trace.endAsyncSection(name, cookie) }
    }

    private fun publishGroup(target: Group, rows: ChannelIndex, keepSearch: Boolean = false, legacy: LiveRecents? = null) {
        retryGroup = null
        if (rows.channels.isEmpty()) {
            categories = categories.afterScopedLoad(target.id, rows)
            groupCache.remove(target.id)
            // Keep the previous usable group when a different one was empty. Never probe other groups.
            if (selectedGroup?.id == target.id) clearSelectedGroup(keepSearch = true)
            if (selectedGroup == null) {
                // The scoped empty removed this category. Retry must refresh the catalog first.
                retryGroup = target
                message = "No channels available in ${target.name}. Retry or choose another category."
            }
            return
        }
        groupCache[target.id] = rows
        if (groupCache.size > 8) groupCache.remove(groupCache.keys.first())
        // Never leave the previous group's channels actionable under a new group during filtering.
        if (group != target.id && genres.isNotEmpty()) guideChannels = ChannelIndex.Empty
        selectedGroup = target
        groupRows = rows
        if (!keepSearch) { requestedQuery = ""; returnKey = null }
        updateSearch()
        remember((legacy ?: recents).browsed(target, rows))
    }

    private fun updateSearch() {
        filterWork?.cancel()
        val all = groupRows
        val search = requestedQuery
        val tags = genres
        val label = groupName.orEmpty()
        fun publish(rows: ChannelIndex) {
            query = search; guideChannels = rows
        }
        if ((search.isEmpty() && tags.isEmpty()) || all === ChannelIndex.Empty) {
            publish(all)
        } else {
            filterWork = scope.launch {
                publish(withContext(Dispatchers.Default) { all.search(search).withGenres(label, tags) })
            }
        }
    }

    private fun clearGroups() {
        groupCache.clear()
        retryGroup = null
        clearSelectedGroup()
    }

    private fun clearSelectedGroup(keepSearch: Boolean = false) {
        lastChannelInGroup = null
        selectedGroup = null; groupRows = ChannelIndex.Empty
        if (!keepSearch) requestedQuery = ""
        returnKey = null
        updateSearch()
    }

    private suspend fun <T> stored(block: () -> T): T = storeLock.withLock { withContext(Dispatchers.IO) { block() } }

    private suspend fun <T> disk(block: suspend () -> T): T? = try { block() }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }

    private fun persist(block: () -> Unit) {
        scope.launch {
            try { stored(block) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Browsing and playback remain available if remembering state fails. */ }
        }
    }

    private fun clearGuide() {
        epoch++
        guideWork.values.forEach { it.cancel() }
        guideWork.clear()
        schedules = emptyMap()
        loadedAt.clear()
    }

    private fun retainGuide(rows: ChannelIndex) {
        guideWork.entries.removeAll { (id, job) ->
            if (rows.channel(id) != null) false else { job.cancel(); true }
        }
        loadedAt.keys.retainAll { rows.channel(it) != null }
        schedules = schedules.filterKeys { rows.channel(it) != null }
    }

    private fun perform(block: suspend () -> Unit) {
        enquiry?.cancel()
        message = null; busy = true
        enquiry = scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: XtreamFailure) { message = e.userMessage }
            catch (_: Exception) { message = "Could not complete the request. Try again." }
            finally { if (isActive) busy = false }
        }
    }
}
