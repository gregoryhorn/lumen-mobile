package dev.gregory.lumenlive.trakt

import dev.gregory.lumenlive.metadata.TitleMetadata
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlin.math.roundToInt

internal enum class Shelf(val label: String) {
    Continue("Continue Watching"), Next("Next Episodes"), Watchlist("My Watchlist"),
    Calendar("Release Calendar"), Trending("Trending"), Recommended("Recommended for You"),
    Popular("Popular This Week"), Released("Recently Released"), History("Recently Watched"),
}

internal data class ShelfItem(
    val title: String, val year: Int, val note: String = "", val season: Int? = null, val episode: Int? = null,
    val details: TitleMetadata? = null,
)

private val shelfLock = Mutex()
private class CachedList(val session: Int, val at: Long, val items: List<ShelfItem>)
private val lists = mutableMapOf<Pair<Shelf, Boolean>, CachedList>()
private var retryAfter = 0L

internal suspend fun Trakt.shelf(shelf: Shelf, series: Boolean, refresh: Boolean = false): List<ShelfItem> = withContext(Dispatchers.IO) {
    val session = traktSession.value
    shelfLock.withLock {
        val key = shelf to series
        val now = android.os.SystemClock.elapsedRealtime()
        lists[key]?.takeIf { it.session == session && !refresh && now - it.at < 300_000 }?.let { return@withLock it.items }
        if (now < retryAfter || session != traktSession.value) throw Failure("Try later", 429)
        try {
            loadShelf(shelf, series, ZonedDateTime.now()) { path ->
                if (session != traktSession.value) throw Failure("Account changed")
                authenticated(if ("extended=" in path) path else path + (if ('?' in path) "&" else "?") + "extended=full,images")
            }.also { if (session == traktSession.value) lists[key] = CachedList(session, now, it) }
        } catch (failure: Failure) {
            if (failure.status == 429) retryAfter = android.os.SystemClock.elapsedRealtime() + failure.waitSeconds * 1000
            throw failure
        }
    }
}

private fun JSONObject.instant(key: String) = runCatching { Instant.parse(getString(key)) }.getOrNull()

private fun JSONObject.item(ep: JSONObject? = null, note: String = ""): ShelfItem? {
    val title = opt("title") as? String ?: return null
    val year = opt("year") as? Int ?: return null
    val season = ep?.let { it.opt("season") as? Int ?: return null }
    val number = ep?.let { it.opt("number") as? Int ?: return null }
    if (!SyncTitle(title, year, true, season, number).eligible || title.trim().lowercase() in setOf("null", "unknown")) return null
    val id = optJSONObject("ids")?.optInt("trakt") ?: 0
    val path = optJSONObject("images")?.optJSONArray("poster")?.optString(0)?.removePrefix("https://")
    val poster = path?.takeIf { id > 0 && it.matches(Regex("media[.]trakt[.]tv/(shows|movies)/$id/(medium|thumb|full)/poster[.](webp|jpg)")) }?.let { "https://$it" }
    val genres = optJSONArray("genres")
    val tags = List(genres?.length() ?: 0) { genres!!.optString(it) }.filter { it.isNotBlank() }
    val date = (opt("released") as? String ?: opt("first_aired") as? String)?.take(10)
        ?.takeIf { runCatching { LocalDate.parse(it) }.isSuccess }
    val rating = (opt("rating") as? Number)?.toDouble()?.takeIf { it > 0 && it <= 10 }
    val details = TitleMetadata(tags, date, rating = rating, posterUrl = poster).takeUnless { it == TitleMetadata() }
    return ShelfItem(title.trim(), year, note, season, number, details)
}

private fun JSONArray.objects() = (0 until length()).mapNotNull { optJSONObject(it) }

internal suspend fun loadShelf(
    shelf: Shelf, series: Boolean, now: ZonedDateTime, get: suspend (String) -> String,
): List<ShelfItem> {
    val type = if (series) "shows" else "movies"
    val played = if (series) "episodes" else "movies"
    val today = now.toLocalDate()
    val path = when (shelf) {
        Shelf.Continue -> "sync/playback/$played"
        Shelf.Next -> return if (series) nextEpisodes(now.toInstant(), get) else emptyList()
        Shelf.Watchlist -> "sync/watchlist/$type/added/desc"
        Shelf.Calendar -> if (series) "calendars/my/shows/${today.minusDays(1)}/9" else return emptyList()
        Shelf.Trending -> "$type/trending"
        Shelf.Recommended -> "recommendations/$type?limit=50"
        Shelf.Popular -> if (!series) "movies/watched/weekly" else return emptyList()
        Shelf.Released -> if (!series) "calendars/all/movies/${today.minusDays(29)}/30" else return emptyList()
        Shelf.History -> "sync/history/$played"
    }
    val paged = shelf != Shelf.Calendar && shelf != Shelf.Released && shelf != Shelf.Recommended
    val items = buildList {
        for (page in 1..3) {
            val rows = JSONArray(get(if (paged) "$path?page=$page&limit=100" else path))
            for (row in rows.objects()) {
                val media = if (shelf == Shelf.Recommended) row else row.optJSONObject(if (series) "show" else "movie") ?: continue
                val episode = if (series && shelf in listOf(Shelf.Continue, Shelf.History, Shelf.Calendar)) {
                    row.optJSONObject("episode") ?: continue
                } else null
                val note = when (shelf) {
                    Shelf.Continue -> {
                        val progress = (row.opt("progress") as? Number)?.toDouble() ?: continue
                        if (!(progress > 0 && progress < 100)) continue
                        "${progress.roundToInt().coerceIn(1, 99)}% played"
                    }
                    Shelf.Calendar -> {
                        val date = row.instant("first_aired")?.atZone(now.zone)?.toLocalDate() ?: continue
                        if (date !in today..today.plusDays(6)) continue
                        date.toString()
                    }
                    Shelf.Released -> {
                        val date = runCatching { LocalDate.parse(row.getString("released")) }.getOrNull() ?: continue
                        if (date !in today.minusDays(29)..today) continue
                        date.toString()
                    }
                    else -> ""
                }
                media.item(episode, note)?.let { add(it) }
            }
            if (!paged || rows.length() < 100) break
        }
    }
    return when (shelf) {
        Shelf.Calendar -> items.sortedBy { it.note }
        Shelf.Released -> items.sortedByDescending { it.note }
        else -> items
    }.distinctBy { it.copy(note = "") }
}

private suspend fun nextEpisodes(now: Instant, get: suspend (String) -> String): List<ShelfItem> {
    // Trakt's watched list is unpaged. Bound per-show requests, most recently watched first.
    val watched = JSONArray(get("sync/watched/shows?extended=noseasons")).objects()
    val shows = watched.sortedByDescending { it.instant("last_watched_at") }.mapNotNull { row ->
        val show = row.optJSONObject("show") ?: return@mapNotNull null
        val id = show.optJSONObject("ids")?.opt("trakt") as? Int ?: return@mapNotNull null
        if (id <= 0 || show.item() == null) return@mapNotNull null
        id to show
    }.distinctBy { it.first }.take(20)
    return shows.mapNotNull { (id, show) ->
        val progress = JSONObject(get("shows/$id/progress/watched?extended=full&specials=false&count_specials=false"))
        val next = progress.optJSONObject("next_episode") ?: return@mapNotNull null
        val air = next.instant("first_aired") ?: return@mapNotNull null
        if (air > now) return@mapNotNull null
        show.item(next)
    }
}
