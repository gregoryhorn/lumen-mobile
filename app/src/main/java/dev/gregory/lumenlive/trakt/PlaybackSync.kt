package dev.gregory.lumenlive.trakt

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/** Only pass verified general catalogue metadata. Never pass a provider ID or URL. */
internal data class SyncTitle(
    val title: String,
    val year: Int?,
    val ordinary: Boolean,
    val season: Int? = null,
    val episode: Int? = null,
) {
    val movie get() = season == null && episode == null
    val eligible get() = ordinary && year != null && year in 1888..2100 &&
        title.isNotBlank() && title.length <= 200 && title.none { it.isISOControl() || it in "/\\@?#" } &&
        (movie || (season != null && episode != null && season > 0 && episode > 0))

    override fun toString() = "SyncTitle(movie=$movie)"
}

internal class MatchedItem(val kind: String, val id: Long)

internal class PlaybackSync(
    private val enabled: () -> Boolean,
    private val request: suspend (String, JSONObject?) -> String?,
) {
    private suspend fun get(path: String) = if (enabled()) request(path, null) else null

    suspend fun match(source: SyncTitle): MatchedItem? {
        if (!source.eligible) return null
        val type = if (source.movie) "movie" else "show"
        val title = source.title.trim()
        val query = URLEncoder.encode(title, "UTF-8")
        val rows = JSONArray(get("search/$type?query=$query&fields=title&years=${source.year}&limit=100") ?: return null)
        // A full page could conceal another exact match.
        if (rows.length() >= 100) return null
        val candidate = (0 until rows.length()).mapNotNull { i ->
            val row = rows.getJSONObject(i)
            if (row.optString("type") != type) return@mapNotNull null
            row.optJSONObject(type)?.takeIf {
                it.opt("year") == source.year && title.equals(it.optString("title").trim(), ignoreCase = true)
            }
        }.singleOrNull() ?: return null
        val id = candidate.traktId() ?: return null
        if (source.movie) return MatchedItem("movie", id)
        val episode = JSONObject(get("shows/$id/seasons/${source.season}/episodes/${source.episode}") ?: return null)
        if (episode.opt("season") != source.season || episode.opt("number") != source.episode) return null
        return MatchedItem("episode", episode.traktId() ?: return null)
    }

    suspend fun progress(item: MatchedItem): Double? {
        // Only a short page proves absence. Failed or truncated reads must not authorize a pause.
        val limit = 100
        for (page in 1..10) {
            val path = "sync/playback/${item.kind}s?page=$page&limit=$limit"
            val rows = JSONArray(checkNotNull(get(path)))
            check(rows.length() <= limit)
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                if (checkNotNull(row.optJSONObject(item.kind)?.traktId()) == item.id) {
                    val progress = (row.get("progress") as Number).toDouble()
                    check(progress in 0.0..100.0)
                    return progress.takeIf { it > 0 && it < 100 }
                }
            }
            if (rows.length() < limit) return null
        }
        error("Playback lookup reached its page limit")
    }

    suspend fun pause(item: MatchedItem, progress: Double) {
        if (progress > 0 && progress < 100) send("pause", item, progress)
    }

    suspend fun finish(item: MatchedItem) = send("stop", item, 100.0)

    private suspend fun send(action: String, item: MatchedItem, progress: Double) {
        if (!enabled()) return
        val ids = JSONObject().put("trakt", item.id)
        request("scrobble/$action", JSONObject().put(item.kind, JSONObject().put("ids", ids)).put("progress", progress))
    }
}

private fun JSONObject.traktId(): Long? = when (val value = optJSONObject("ids")?.opt("trakt")) {
    is Int -> value.toLong()
    is Long -> value
    else -> null
}?.takeIf { it > 0 }
