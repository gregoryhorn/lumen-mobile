package dev.gregory.lumenlive.xtream

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.MalformedJsonException
import java.io.EOFException
import okio.BufferedSource

internal object OnDemandPayload {
    private const val MAX_TITLES = 30_000
    private const val MAX_EPISODE_ITEMS = 10_000
    private val extensionPattern = Regex("[a-z0-9]{1,12}")

    fun groups(source: BufferedSource): List<Group> = XtreamPayload.liveGroups(source.readUtf8())
        .filter { demandCategoryNumber(it.id) != null && it.name.length <= 512 && it.name.none(Char::isISOControl) }

    fun titles(source: BufferedSource, kind: DemandKind, groupId: String, account: Account? = null): List<DemandTitle> = readJson(source) { json ->
        val requested = demandCategoryNumber(groupId) ?: throw invalidResponse()
        val rows = linkedMapOf<String, DemandTitle>()
        val idField = if (kind == DemandKind.Movies) "stream_id" else "series_id"
        var count = 0
        var validRow = false
        json.beginArray()
        while (json.hasNext()) {
            if (++count > MAX_TITLES) throw XtreamFailure("This category has too many titles to display.")
            if (json.peek() != JsonToken.BEGIN_OBJECT) {
                json.skipBounded(2)
                continue
            }
            var id: String? = null
            var name: String? = null
            var poster: String? = null
            var posterRank = 0
            var extension = ""
            // Older providers omit category_id even on correctly scoped responses.
            var matches = true
            json.beginObject()
            while (json.hasNext()) when (val field = json.nextName()) {
                "stream_icon", "cover", "cover_big", "movie_image", "poster_url", "poster" -> {
                    val raw = json.text(3)
                    val rank = when (field) {
                        "poster_url", "poster" -> 4
                        "cover_big", "cover" -> 3
                        "movie_image" -> 2
                        else -> 1
                    }
                    if (rank > posterRank && raw != null) cataloguePoster(raw, account)?.let {
                        poster = it
                        posterRank = rank
                    }
                }
                idField -> id = json.id(3)
                "name" -> name = json.text(3)
                "category_id" -> matches = json.categoryMatches(requested) && matches
                "container_extension" -> extension = json.extension(3)
                else -> json.skipBounded(3)
            }
            json.endObject()
            if (id != null && name != null) {
                validRow = true
                if (matches) {
                    val row = DemandTitle(id, name, if (kind == DemandKind.Movies) extension else "", poster)
                    rows[id] = rows[id]?.mergeIdentity(row) ?: row
                }
            }
        }
        json.endArray()
        if (count > 0 && !validRow) throw invalidResponse()
        rows.values.toList()
    }

    fun episodes(source: BufferedSource, upcoming: Boolean = false): List<DemandEpisode> = readJson(source) { json ->
        var episodes: List<DemandEpisode>? = null
        var seriesInfo: Boolean? = null
        var error = false
        json.beginObject()
        while (json.hasNext()) when (json.nextName()) {
            "episodes" -> {
                if (episodes != null) throw invalidResponse()
                episodes = EpisodeRows(json).read()
            }
            "info" -> if (upcoming && seriesInfo == null) {
                seriesInfo = json.hasSeriesInfo()
            } else {
                seriesInfo = false
                json.skipBounded(2)
            }
            "error", "errors" -> { error = true; json.skipBounded(2) }
            else -> json.skipBounded(2)
        }
        json.endObject()
        if (error && episodes.isNullOrEmpty()) throw invalidResponse()
        episodes ?: if (seriesInfo == true) emptyList() else throw invalidResponse()
    }

    private fun JsonReader.hasSeriesInfo(): Boolean {
        if (peek() != JsonToken.BEGIN_OBJECT) {
            skipBounded(2)
            return false
        }
        var valid = false
        var error = false
        beginObject()
        while (hasNext()) when (nextName()) {
            "name", "title", "genre", "releaseDate", "release_date", "releasedate", "first_air_date" ->
                if (text(3) != null) valid = true
            "series_id" -> if (id(3) != null) valid = true
            "error", "errors" -> { error = true; skipBounded(3) }
            else -> skipBounded(3)
        }
        endObject()
        return valid && !error
    }

    private class EpisodeRows(private val json: JsonReader) {
        private val rows = linkedMapOf<String, DemandEpisode>()
        private var count = 0
        private var sawRow = false

        fun read(): List<DemandEpisode> {
            when (json.peek()) {
                JsonToken.BEGIN_OBJECT -> {
                    json.beginObject()
                    while (json.hasNext()) {
                        tick()
                        val season = json.nextName().toSeason()
                        when {
                            season != null && json.peek() == JsonToken.BEGIN_ARRAY -> array(season, depth = 3)
                            season != null && json.peek() == JsonToken.BEGIN_OBJECT -> keyedBucket(season)
                            else -> skipEntry(3)
                        }
                    }
                    json.endObject()
                }
                JsonToken.BEGIN_ARRAY -> array(season = null, depth = 2, allowBuckets = true)
                else -> throw invalidResponse()
            }
            if (sawRow && rows.isEmpty()) throw invalidResponse()
            return rows.values.sortedWith(compareBy({ it.season }, { it.number == 0 }, { it.number }))
        }

        private fun keyedBucket(season: Int) {
            // PHP serializes sparse arrays as objects. These keys are indexes, not playable IDs or episode numbers.
            json.beginObject()
            while (json.hasNext()) {
                tick()
                val key = json.nextName()
                if (key.length in 1..19 && key.all { it in '0'..'9' }) row(season, depth = 4)
                else skipEntry(4)
            }
            json.endObject()
        }

        private fun array(season: Int?, depth: Int, allowBuckets: Boolean = false) {
            json.beginArray()
            while (json.hasNext()) {
                tick()
                if (allowBuckets && json.peek() == JsonToken.BEGIN_ARRAY) {
                    // Some portals serialize season buckets as an array. Its indexes are not season IDs.
                    array(season = null, depth = depth + 1)
                } else row(season, depth + 1)
            }
            json.endArray()
        }

        private fun row(season: Int?, depth: Int) {
            sawRow = true
            if (json.peek() == JsonToken.BEGIN_OBJECT) {
                val episode = json.episode(season, depth + 1) ?: return
                val first = rows.putIfAbsent(episode.id, episode) ?: return
                // Keep the first playable row, but never choose between conflicting coordinates.
                val sameCoordinates = first.season == episode.season && first.number == episode.number
                if (first.coordinatesTrusted && (!episode.coordinatesTrusted || !sameCoordinates)) {
                    rows[first.id] = first.copy(coordinatesTrusted = false)
                }
            } else json.skipBounded(depth)
        }

        private fun skipEntry(depth: Int) {
            sawRow = true
            json.skipBounded(depth)
        }

        private fun tick() {
            if (++count > MAX_EPISODE_ITEMS) throw XtreamFailure("This series has too many episodes to display.")
        }
    }

    private fun JsonReader.episode(seasonKey: Int?, valueDepth: Int): DemandEpisode? {
        var id: String? = null
        var title: String? = null
        var name: String? = null
        var season: Int? = null
        var seasonSeen = false
        var numberSeen = false
        var ambiguous = false
        // No label is available for an omitted episode number. Zero is the UI's unnumbered sentinel.
        var number: Int? = 0
        var extension = ""
        beginObject()
        while (hasNext()) when (nextName()) {
            "id" -> id = id(valueDepth)
            "title" -> title = text(valueDepth)
            "name" -> name = text(valueDepth)
            "season" -> {
                season = numberText(valueDepth)?.toSeason()
                if (seasonSeen || season == null || (seasonKey != null && season != seasonKey)) ambiguous = true
                seasonSeen = true
            }
            "episode_num" -> {
                if (numberSeen) ambiguous = true
                numberSeen = true
                number = if (peek() == JsonToken.NULL) {
                    nextNull()
                    0
                } else numberText(valueDepth)?.toSeason()?.takeIf { it > 0 }
            }
            "container_extension" -> extension = extension(valueDepth)
            else -> skipBounded(valueDepth)
        }
        endObject()
        val episodeId = id ?: return null
        val episodeNumber = number ?: return null
        val episodeSeason = season ?: seasonKey ?: return null
        val episodeName = title ?: name ?: if (episodeNumber > 0) "Episode $episodeNumber" else return null
        return DemandEpisode(
            episodeId, episodeName, episodeSeason, episodeNumber, extension,
            coordinatesTrusted = !ambiguous && episodeSeason > 0 && episodeNumber > 0,
        )
    }

    private fun String.toSeason(): Int? = trim().takeIf { it.isNotEmpty() && it.all { ch -> ch in '0'..'9' } }?.toIntOrNull()

    private fun JsonReader.id(depth: Int): String? = when (peek()) {
        JsonToken.STRING -> nextString().takeIf(::usableDemandId)
        JsonToken.NUMBER -> nextString().takeIf { it.toLongOrNull() != null }
        else -> { skipBounded(depth); null }
    }

    private fun JsonReader.categoryMatches(requested: Long): Boolean {
        if (peek() == JsonToken.NULL) {
            nextNull()
            return true
        }
        return numberText(3)?.let(::demandCategoryNumber) == requested
    }

    private fun JsonReader.numberText(depth: Int): String? = when (peek()) {
        JsonToken.STRING, JsonToken.NUMBER -> nextString()
        else -> { skipBounded(depth); null }
    }

    private fun JsonReader.text(depth: Int): String? =
        if (peek() == JsonToken.STRING) nextString().trim().takeIf {
            it.isNotEmpty() && it.length <= 512 && it.none(Char::isISOControl)
        } else { skipBounded(depth); null }

    private fun JsonReader.extension(depth: Int): String =
        text(depth)?.removePrefix(".")?.let(::format)?.takeIf(extensionPattern::matches).orEmpty()

    private inline fun <T> readJson(source: BufferedSource, decode: (JsonReader) -> T): T = try {
        JsonReader(source.inputStream().reader(Charsets.UTF_8)).use { json ->
            json.strictness = Strictness.STRICT
            val decoded = decode(json)
            if (json.peek() != JsonToken.END_DOCUMENT) throw invalidResponse()
            decoded
        }
    } catch (_: MalformedJsonException) {
        throw invalidResponse()
    } catch (_: EOFException) {
        throw invalidResponse()
    } catch (_: IllegalStateException) {
        throw invalidResponse()
    }

    private fun JsonReader.skipBounded(depth: Int) {
        if (depth > 32) throw invalidResponse()
        when (peek()) {
            JsonToken.BEGIN_ARRAY -> {
                beginArray(); while (hasNext()) skipBounded(depth + 1); endArray()
            }
            JsonToken.BEGIN_OBJECT -> {
                beginObject(); while (hasNext()) { nextName(); skipBounded(depth + 1) }; endObject()
            }
            JsonToken.END_ARRAY, JsonToken.END_OBJECT, JsonToken.END_DOCUMENT -> throw invalidResponse()
            else -> skipValue()
        }
    }
}
// Apply the same credential checks as title details before retaining a provider image.
private fun cataloguePoster(raw: String, account: Account?): String? {
    val url = parseTitlePosterUrl(raw) ?: return null
    if (account != null) {
        val parts = listOf(url.host) + url.host.split('.') + url.pathSegments
        if (listOf(account.username, account.password).any { secret ->
                parts.any { it.equals(secret, true) || secret.length >= 4 && it.contains(secret, true) }
            }) return null
    }
    return url.toString()
}
