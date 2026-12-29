package dev.gregory.lumenlive.trakt

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

internal const val BATCH = 30
internal const val PAGE_SIZE = 6

internal enum class Feed(val label: String, val paged: Boolean = true) {
    Calendar("Calendar", false), Trending("Trending"), Watchlist("Watchlist"), Picks("Recommendations", false),
    History("Watch history"), Progress("In progress"), Short("Quick picks", false), Rated("Top rated", false);

    fun path(series: Boolean, batch: Int): String {
        val type = if (series) "shows" else "movies"
        val played = if (series) "episodes" else "movies"
        val base = when (this) {
            Calendar -> error("Calendar uses a date range")
            Trending -> "$type/trending"
            Watchlist, Short, Rated -> "sync/watchlist/$type/added/desc"
            Picks -> "recommendations/$type"
            History -> "sync/history/$played"
            Progress -> "sync/playback/$played"
        }
        val params = if (paged) "page=$batch&limit=$BATCH" else if (this == Picks) "limit=50" else "page=1&limit=100"
        return "$base?$params&extended=full"
    }

    fun parse(rows: JSONArray, series: Boolean, today: LocalDate): List<DiscoveryItem> {
        val items = (0 until rows.length()).mapNotNull { i ->
            val row = rows.optJSONObject(i) ?: return@mapNotNull null
            val media = row.optJSONObject(if (series) "show" else "movie") ?: if (this == Picks) row else return@mapNotNull null
            val title = media.text("title") ?: return@mapNotNull null
            val runtime = media.optInt("runtime")
            val rating = media.optDouble("rating", 0.0)
            val release = media.text(if (series) "first_aired" else "released")?.take(10)
            if (this == Rated || this == Short) {
                val date = release?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                if (date == null || date > today) return@mapNotNull null
            }
            val episode = row.optJSONObject("episode")
            val detail = buildList {
                if (episode != null) add("S${episode.optInt("season")} E${episode.optInt("number")}")
                else media.optInt("year").takeIf { it > 0 }?.let { add(it.toString()) }
                when (this@Feed) {
                    Progress -> row.optDouble("progress").takeIf { it in 0.0..100.0 }?.let { add("${it.roundToInt()}% played") }
                    History -> row.text("watched_at")?.let { add(it.take(10) + " UTC") }
                    Trending -> row.optInt("watchers").takeIf { it > 0 }?.let { add("$it watching") }
                    else -> if (runtime > 0) add("$runtime min")
                }
                if (rating > 0 && episode == null) add(String.format(Locale.ENGLISH, "%.1f/10", rating))
            }.joinToString("   ·   ")
            DiscoveryItem(title, detail, runtime, rating, episode?.text("overview") ?: media.text("overview"))
        }
        return when (this) {
            Short -> items.filter { it.runtime in 1..(if (series) 30 else 100) }.sortedBy { it.runtime }
            Rated -> items.filter { it.rating > 0 }.sortedByDescending { it.rating }
            else -> items
        }
    }
}

private fun JSONObject.text(key: String) = if (isNull(key)) null else optString(key).trim().ifEmpty { null }

internal class DiscoveryItem(
    val title: String, val detail: String, val runtime: Int = 0, val rating: Double = 0.0, val overview: String? = null,
)
