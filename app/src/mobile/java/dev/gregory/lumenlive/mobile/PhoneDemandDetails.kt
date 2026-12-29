package dev.gregory.lumenlive.mobile

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.gregory.lumenlive.metadata.TitleLibrary
import dev.gregory.lumenlive.metadata.TitleMetadata
import dev.gregory.lumenlive.metadata.awaitRecoveredPoster
import dev.gregory.lumenlive.trakt.ShelfItem
import dev.gregory.lumenlive.ui.*
import dev.gregory.lumenlive.xtream.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

@Composable
internal fun DemandArtwork(library: TitleLibrary, api: XtreamClient, account: Account, kind: DemandKind,
    title: DemandTitle, modifier: Modifier, detailsReady: Boolean? = null, retry: Int = 0) {
    val height = with(LocalDensity.current) { 210.dp.roundToPx() }
    var image by remember(library, account, kind, title, height) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(library, account, kind, title, height, detailsReady, retry) {
        if (image != null) return@LaunchedEffect
        if (detailsReady == null) delay(100) // Skip cards passing through during a fling.
        try {
            image = when (detailsReady) {
                // Show saved artwork without waiting for synopsis or episodes.
                false -> library.recoveredCover(account, kind, title, height)
                // Like TV details, join the poster load started by the metadata request.
                // Fall back to the grid loader only for a row that supplied a cover reference.
                true -> library.poster(account, kind, title)
                    ?: title.posterUrl?.let { library.visiblePoster(api, account, kind, title, height) }
                null -> library.visiblePoster(api, account, kind, title, height)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* The title remains usable without artwork. */ }
        if (image == null && detailsReady != false) image = library.lastArtwork.awaitRecoveredPoster(kind, title.id) {
            library.recoveredCover(account, kind, title, height)
        }
    }
    Box(modifier.aspectRatio(2f / 3f).clip(RoundedCornerShape(12.dp)).background(Panel),
        contentAlignment = Alignment.Center) {
        val bitmap = image
        if (bitmap == null) Label(displayTitle(title.name).title.take(1), size = 32, color = Gold, bold = true)
        else Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
internal fun PhoneDemandDetails(library: TitleLibrary, api: XtreamClient, account: Account, kind: DemandKind,
    state: DemandDestinationState, open: PhoneOpenTitle, play: (DemandSelection) -> Unit, close: () -> Unit) {
    BackHandler(onBack = close)
    val title = open.title
    val note = open.note
    val series = kind == DemandKind.Series
    val info = open.info
    val failed = open.failed
    val retry = open.retry
    if (info == null && !failed) LaunchedEffect(open, retry) {
        try {
            open.info = library.foreground { library.details(api, account, kind, title) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { open.failed = true }
    }
    val episodes = state.episodes
    val ready = info != null || failed
    if (series && ready && episodes is DemandLoad.Waiting) LaunchedEffect(episodes) {
        library.foreground { state.loadEpisodes() }
    }
    var refreshing by remember { mutableStateOf(false) }
    var missed by remember { mutableStateOf(false) }
    LaunchedEffect(refreshing) {
        if (refreshing) {
            missed = !library.foreground {
                state.refreshEpisodes { library.episodes(api, account, it, refresh = true) }
            }
            refreshing = false
        }
    }
    fun start(episode: DemandEpisode?) {
        val sync = syncIdentity(title.name, info, state.syncSourceAllowed(title.id), episode)
        play(DemandSelection(episode?.let(::displayEpisodeTitle) ?: displayTitle(title.name).label, episode?.id ?: title.id,
            episode?.extension ?: title.extension, episode != null, sync))
    }
    val seasons = remember(episodes) { episodes.items.groupBy { it.season }.toSortedMap() }
    var picked by rememberSaveable(title.id) { mutableStateOf(note?.season) }
    val season = picked?.takeIf { it in seasons } ?: seasons.keys.firstOrNull()
    LaunchedEffect(season) {
        if (season != null) picked = season
    }
    val detailsList = rememberLazyListState()
    val seasonList = rememberLazyListState()
    val overviewScroll = rememberScrollState()
    var more by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        val wide = maxWidth >= 520.dp && maxWidth > maxHeight
        val split = series && wide
        val overviewWidth = (maxWidth * .42f).coerceAtMost(380.dp)
        val posterWidth = when {
            split -> minOf(overviewWidth * .30f, maxHeight * .27f).coerceIn(60.dp, 112.dp)
            wide -> (maxHeight * .40f).coerceIn(72.dp, 158.dp)
            else -> minOf(maxWidth * .28f, maxHeight * .27f).coerceIn(56.dp, 132.dp)
        }
        val overview: @Composable () -> Unit = {
            DemandDetailOverview(kind, title, info, note, ready, failed, more, { more = !more }, {
                open.retry++
                open.failed = false
            },
                playMovie = { start(null) }, posterWidth = posterWidth, compact = split) { modifier ->
                DemandArtwork(library, api, account, kind, title, modifier, detailsReady = ready, retry = retry)
            }
        }
        Column(Modifier.fillMaxSize().padding(top = 4.dp)) {
            if (!split) Chip("Back to $kind", onClick = close)
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (split) {
                    Column(Modifier.width(overviewWidth).fillMaxHeight()) {
                        Chip("Back to $kind", onClick = close)
                        Column(Modifier.weight(1f).verticalScroll(overviewScroll).padding(vertical = 8.dp)) {
                            overview()
                        }
                    }
                }
                // A short loading list would discard the restored episode position.
                if (series && episodes is DemandLoad.Waiting && detailsList.firstVisibleItemIndex > 0) {
                    Label("Loading episodes…", Modifier.padding(vertical = 12.dp), color = Muted)
                } else LazyColumn(Modifier.weight(1f).fillMaxHeight(), state = detailsList,
                    contentPadding = PaddingValues(top = 8.dp, bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    // Keep one header item in both layouts so saved episode indices match on rotation.
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (!split) overview()
                            if (series) {
                                DemandEpisodeControls(episodes, seasons.keys.toList(), season, seasonList,
                                    refreshing, missed, { picked = it }, { state.retryEpisodes() }, { refreshing = true })
                            }
                        }
                    }
                    if (series) items(season?.let { seasons[it] }.orEmpty(), key = { it.id }) { episode ->
                        DemandEpisodeCard(episode) { start(episode) }
                    }
                }
            }
        }
    }
}

@Composable
private fun DemandDetailOverview(kind: DemandKind, title: DemandTitle, info: TitleMetadata?, note: ShelfItem?,
    ready: Boolean, failed: Boolean, more: Boolean, toggleMore: () -> Unit, retry: () -> Unit,
    playMovie: () -> Unit, posterWidth: Dp, compact: Boolean, artwork: @Composable (Modifier) -> Unit) {
    val details = info ?: note?.details
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Panel, Panel.copy(alpha = .48f))), shape)
        .border(1.dp, Cyan.copy(alpha = .18f), shape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            artwork(Modifier.width(posterWidth))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Label(if (kind == DemandKind.Series) "SERIES" else "MOVIE", size = 12, color = Cyan, bold = true)
                Label(displayTitle(title.name).label, size = if (compact) 20 else 22, bold = true, lines = 4)
                val facts = listOfNotNull(info?.releaseDate, info?.rating?.let { "★ $it" }).joinToString("  ·  ")
                if (facts.isNotBlank()) Label(facts, color = Gold, lines = 2)
                if (kind != DemandKind.Series) Chip("▶  Play movie", true, onClick = playMovie)
            }
        }
        note?.note?.takeIf { it.isNotBlank() }?.let { Label(it, color = Cyan, lines = 3) }
        if (failed) Chip("Retry title details", onClick = retry)
        if (!ready) Label("Loading details…", color = Muted, lines = 2)
        if (!details?.genres.isNullOrEmpty()) Label(details.genres.joinToString(" · "), color = Cyan, lines = 3)
        details?.description?.takeIf { it.isNotBlank() }?.let { text ->
            Label(text, Modifier.clickable(onClick = toggleMore), color = Muted, lines = if (more) Int.MAX_VALUE else 4)
            if (text.length > 140) Chip(if (more) "Less" else "More", onClick = toggleMore)
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun DemandEpisodeControls(episodes: DemandLoad<DemandEpisode>, seasons: List<Int>, season: Int?,
    seasonList: LazyListState, refreshing: Boolean, missed: Boolean, pick: (Int) -> Unit,
    retry: () -> Unit, refresh: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    val loaded = episodes !is DemandLoad.Waiting && episodes !is DemandLoad.Failed
    Column(Modifier.fillMaxWidth().background(Panel, shape)
        .border(1.dp, Cyan.copy(alpha = .18f), shape).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Label("Episodes", Modifier.align(Alignment.CenterVertically), size = 19, bold = true, lines = 2)
            when (episodes) {
                is DemandLoad.Waiting -> Unit
                is DemandLoad.Failed -> Chip("Retry episodes", onClick = retry)
                else -> if (refreshing) {
                    Label("Refreshing…", Modifier.align(Alignment.CenterVertically), color = Muted)
                } else Chip("Refresh episodes", onClick = refresh)
            }
        }
        if (episodes is DemandLoad.Waiting) Label("Loading episodes…", color = Muted, lines = 2)
        else if (loaded && episodes.items.isEmpty()) Label("No episodes available", color = Muted, lines = 2)
        if (seasons.isNotEmpty()) {
            LazyRow(state = seasonList, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(seasons, key = { it }) { number ->
                    Chip(if (number > 0) "Season $number" else "Other", number == season) { pick(number) }
                }
            }
            if (seasonList.canScrollForward || seasonList.canScrollBackward) {
                Label("Swipe for more seasons", size = 12, color = Muted)
            }
        }
        if (missed && loaded) Label("No updated episodes available", color = Muted, lines = 2)
    }
}

@Composable
private fun DemandEpisodeCard(episode: DemandEpisode, play: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).clip(shape).background(Panel.copy(alpha = .75f))
        .border(1.dp, Cyan.copy(alpha = .12f), shape).clickable(role = Role.Button, onClick = play)
        .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Label(if (episode.number > 0) "E${episode.number}" else "▶",
            Modifier.background(Gold.copy(alpha = .13f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 4.dp),
            size = 13, color = Gold, bold = true)
        Label(displayEpisodeTitle(episode), Modifier.weight(1f), lines = 3)
        Label("▶  Play", Modifier.border(1.dp, Cyan.copy(alpha = .38f), RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 5.dp), size = 13, color = Cyan, bold = true)
    }
}