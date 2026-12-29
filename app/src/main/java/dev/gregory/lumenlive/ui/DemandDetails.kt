package dev.gregory.lumenlive.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gregory.lumenlive.R
import dev.gregory.lumenlive.metadata.TitleMetadata
import dev.gregory.lumenlive.xtream.DemandKind
import dev.gregory.lumenlive.xtream.DemandTitle
import dev.hermes.tvui.*
import java.util.Locale

internal data class TitleFilters(
    val genres: Set<String> = emptySet(),
    val years: Set<Int> = emptySet(),
    val newest: Boolean = false,
    val highlyRated: Boolean = false,
) {
    val active: Boolean get() = genres.isNotEmpty() || years.isNotEmpty() || newest || highlyRated

    fun apply(titles: List<DemandTitle>, details: Map<String, TitleMetadata>): List<DemandTitle> {
        val matches = titles.filter { title ->
            val info = details[title.id]
            (genres.isEmpty() || info?.genres?.any { filterGenres(it).any(genres::contains) } == true) &&
                (years.isEmpty() || info?.releaseDate?.let(::releaseYearOf) in years) &&
                (!highlyRated || (info?.rating ?: 0.0) >= 7.0)
        }
        return if (!newest) matches else matches.sortedByDescending { title ->
            details[title.id]?.releaseDate?.let(::releaseSortKey).orEmpty()
        }
    }
}

private val releaseYear = Regex("[0-9]{4}")

private fun releaseYearOf(date: String): Int? = releaseSortKey(date).take(4).toIntOrNull()?.takeIf { it > 0 }

private fun releaseSortKey(date: String): String {
    val parts = date.trim().split('-', '/').filter { it.isNotEmpty() }
    return if (parts.firstOrNull()?.matches(releaseYear) == true && parts.size <= 3 &&
        parts.drop(1).all { it.length <= 2 && it.all(Char::isDigit) }) {
        parts.mapIndexed { i, value -> if (i == 0) value else value.padStart(2, '0') }.joinToString("-")
    } else ""
}

@Composable internal fun TitleDetailSheet(
    scene: String, session: TvWindowSession, visible: Boolean, title: DemandTitle,
    info: TitleMetadata?, poster: Bitmap?, status: String?, playLabel: String,
    retry: (() -> Unit)?, play: () -> Unit, close: () -> Unit,
) {
    val state = rememberSaveableTvSceneState(scene, TvFocusAddress(scene, "main", "detail-play"))
    val motion = rememberTvSurfaceMotion(visible)
    if (!visible && !motion.keepComposed) return
    LaunchedEffect(visible, scene) { if (visible) { withFrameNanos { }; session.focusBridge.enterScene(scene) } }
    val detailPane = Modifier.fillMaxSize().focusProperties { canFocus = visible }.then(
        if (visible) Modifier.semantics { paneTitle = "Title details" } else Modifier,
    )
    TvScene(session, state, detailPane) {
        Box(Modifier.fillMaxSize().tvMotionBackdrop(motion, dimColor = ink.copy(alpha = .88f)),
            contentAlignment = Alignment.Center) {
            val shape = RoundedCornerShape(36.u)
            Box(Modifier.width(1500.u).height(760.u).tvSurfaceTravel(
                motion, originX = 0.dp, originY = 44.u, originScaleX = .93f, originScaleY = .93f, fadeSurface = true,
            ).clip(shape).background(panel).border(2.u, cream.copy(alpha = .24f), shape)) {
                DetailArtwork(poster)
                Column(Modifier.fillMaxHeight().fillMaxWidth(.64f).padding(start = 72.u, end = 24.u, top = 50.u, bottom = 50.u)
                    .tvSurfaceDetails(motion), verticalArrangement = Arrangement.Center) {
                    val series = scene == "${demandScene(DemandKind.Series)}-detail"
                    DetailHeading(series, remember(title.name) { displayTitle(title.name) }.label, info)
                    Spacer(Modifier.height(24.u))
                    BasicText(info?.description ?: status ?: "No description supplied by the provider.",
                        Modifier.weight(1f, fill = false).testTag("title-description").semantics {
                            liveRegion = LiveRegionMode.Polite
                        }, maxLines = 8, overflow = TextOverflow.Ellipsis,
                        style = TextStyle(color = if (info?.description != null) white else dim,
                            fontSize = 27.tsp, lineHeight = 39.tsp))
                    Spacer(Modifier.height(42.u))
                    // Remove focus targets immediately when Back returns ownership to the browser.
                    if (visible) {
                        Row(horizontalArrangement = Arrangement.spacedBy(22.u), verticalAlignment = Alignment.CenterVertically) {
                            Spot("detail-play", Modifier.size(250.u, 68.u), cream, 34, playLabel, action = play) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.u)) {
                                    Icon(if (series) Mark.Apps else Mark.Play, 26, ink)
                                    Label(playLabel, 26, ink, true)
                                }
                            }
                            if (retry != null) Action("detail-retry", "Retry details", action = retry)
                            Action("detail-close", "Close", modifier = Modifier.width(156.u), action = close)
                        }
                    } else Spacer(Modifier.height(68.u))
                }
            }
        }
    }
}

@Composable private fun DetailHeading(series: Boolean, name: String, info: TitleMetadata?) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(22.u)) {
        Label(if (series) "SERIES" else "MOVIE", 21, mint, true, 3f)
        info?.rating?.takeIf { it > 0.0 }?.let {
            Label(String.format(Locale.ROOT, "★ %.1f / 10", it), 23, Color(0xffffb65c), true)
        }
        info?.releaseDate?.let { Label(it, 23, dim) }
    }
    Spacer(Modifier.height(18.u))
    BasicText(name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = TextStyle(
        color = cream, fontSize = 62.tsp, lineHeight = 70.tsp, fontWeight = FontWeight.Bold,
    ))
    info?.genres?.flatMap(::filterGenres)?.distinct()?.takeIf { it.isNotEmpty() }?.let {
        Spacer(Modifier.height(16.u))
        Label(it.joinToString("   ·   "), 24, mint, true)
    }
}

@Composable private fun BoxScope.DetailArtwork(poster: Bitmap?) {
    val wash = remember { Brush.horizontalGradient(
        0f to ink, .48f to ink.copy(alpha = .96f), .65f to ink.copy(alpha = .84f), 1f to clear,
    ) }
    Image(painterResource(R.drawable.lumen_tide), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    Box(Modifier.matchParentSize().background(wash))
    if (poster != null) {
        // Preserve the complete cover, including type at its edges, for any provider aspect ratio.
        val art = remember(poster) { poster.asImageBitmap() }
        Image(art, null, Modifier.align(Alignment.CenterEnd).padding(end = 50.u, top = 50.u, bottom = 50.u)
            .widthIn(max = 460.u).aspectRatio(art.width.toFloat() / art.height).clip(RoundedCornerShape(20.u)),
            contentScale = ContentScale.Fit)
    } else {
        // Echo the masthead's rising arc above the tide without inventing a cover.
        Canvas(Modifier.align(Alignment.CenterEnd).padding(end = 104.u).size(320.u)) {
            drawArc(Brush.horizontalGradient(listOf(cream, Color(0xffffb65c))), 204f, 132f, false,
                topLeft = Offset(0f, size.height * .16f), style = Stroke(size.width * .06f, cap = StrokeCap.Round))
        }
    }
}

@Composable internal fun TitleFilterSheet(
    scene: String, session: TvWindowSession, visible: Boolean, draft: TitleFilters,
    saved: Map<String, TitleMetadata>?, change: (TitleFilters) -> Unit, apply: () -> Unit, close: () -> Unit,
) {
    val state = rememberSaveableTvSceneState(scene, TvFocusAddress(scene, "main", "title-filter-genre"))
    val options by produceState<Pair<List<String?>, List<Int?>>?>(null, visible, saved) {
        if (!visible) return@produceState
        value = null
        if (saved != null) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val genres = saved.values.asSequence().flatMap { it.genres }.flatMap { filterGenres(it).asSequence() }.distinct().sorted().toList()
            val years = saved.values.asSequence().mapNotNull { it.releaseDate?.let(::releaseYearOf) }.distinct().sortedDescending().toList()
            (listOf<String?>(null) + genres) to (listOf<Int?>(null) + years)
        }
    }
    val genres = options?.first.orEmpty()
    val years = options?.second.orEmpty()
    LaunchedEffect(visible, scene) { if (visible) { withFrameNanos { }; session.focusBridge.enterScene(scene) } }
    val filterPane = Modifier.fillMaxSize().focusProperties { canFocus = visible }.then(
        if (visible) Modifier.semantics { paneTitle = "Filter titles" } else Modifier,
    )
    TvScene(session, state, filterPane) {
        var byYear by remember(visible) { mutableStateOf(false) }
        var page by remember(visible) { mutableIntStateOf(0) }
        val firstChoice = remember { FocusRequester() }
        var jump by remember { mutableStateOf(false) }
        val values = if (byYear) years else genres
        val selected: Set<Any> = if (byYear) draft.years else draft.genres
        fun checked(item: Any?) = if (item == null) selected.isEmpty() else item in selected
        val columns = if (byYear) 7 else 5
        val span = columns * 5
        val last = (values.size - 1).coerceAtLeast(0) / span
        val current = page.coerceIn(0, last)
        fun choose(year: Boolean) {
            byYear = year
            page = if (year) years.indexOf(draft.years.firstOrNull()).coerceAtLeast(0) / 35
                else genres.indexOf(draft.genres.firstOrNull()).coerceAtLeast(0) / 25
            jump = true
        }
        AnimatedSheet(visible, "Filter titles", expanded = true) {
            Label(when {
                saved == null || options == null -> "Reading saved details…"
                saved.isEmpty() -> "No saved details yet. Open a title or let the library load."
                else -> "OK toggles tags. Match any selected genre and any selected year."
            }, 21, dim)
            Row(horizontalArrangement = Arrangement.spacedBy(16.u)) {
                Action("title-filter-genre", "Genre: ${draft.genres.summary()}", !byYear,
                    genres.isNotEmpty(), Modifier.width(318.u)) { choose(false) }
                Action("title-filter-year", "Year: ${draft.years.summary()}", byYear,
                    years.isNotEmpty(), Modifier.width(232.u)) { choose(true) }
                Action("title-filter-rating", if (draft.highlyRated) "Rating 7+: On" else "Rating 7+: Off", draft.highlyRated) {
                    change(draft.copy(highlyRated = !draft.highlyRated))
                }
                Action("title-filter-newest", if (draft.newest) "Newest first: On" else "Newest first: Off", draft.newest) {
                    change(draft.copy(newest = !draft.newest))
                }
            }
            if (last > 0) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.u)) {
                Action("previous-options", "‹ Previous", enabled = current > 0) { page = current - 1 }
                Label("${current + 1} of ${last + 1}", 21, mint)
                Action("next-options", "Next ›", enabled = current < last) { page = current + 1 }
            }
            val choices = values.drop(current * span).take(span)
            if (choices.isNotEmpty()) {
                LaunchedEffect(jump, byYear, current) {
                    if (jump) { firstChoice.requestFocus(); jump = false }
                }
                val start = choices.indexOfFirst(::checked).coerceAtLeast(0)
                choices.chunked(columns).forEachIndexed { line, items ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.u)) {
                        repeat(columns) { col ->
                            if (col >= items.size) Spacer(Modifier.weight(1f)) else {
                                val item = items[col]
                                val label = item?.toString() ?: "Any"
                                val id = if (byYear) "year-$label" else "genre-$label"
                                val mod = if (line * columns + col == start) Modifier.focusRequester(firstChoice) else Modifier
                                val on = checked(item)
                                Spot(id, mod.weight(1f).height(54.u), if (on) Color(0xff12403c) else panel, 14,
                                    if (on) "$label, selected" else label, action = {
                                    change(if (byYear) draft.copy(years = draft.years.toggle(item as Int?))
                                        else draft.copy(genres = draft.genres.toggle(item as String?)))
                                }) { Label(if (on) "✓  $label" else label, 22, if (on) mint else white, on) }
                            }
                        }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(14.u)) {
                Action("title-filter-apply", "Apply", false, enabled = visible && saved != null, action = apply)
                Action("title-filter-reset", "Reset", enabled = visible) { page = 0; change(TitleFilters()) }
                Action("title-filter-close", "Close", enabled = visible, action = close)
            }
        }
    }
}
internal fun <T> Set<T>.toggle(tag: T?): Set<T> = when {
    tag == null -> emptySet()
    tag in this -> this - tag
    else -> this + tag
}

private fun Set<*>.summary(): String = when (size) {
    0 -> "Any"
    1 -> first().toString()
    else -> "$size selected"
}
