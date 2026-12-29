package dev.gregory.lumenlive.xtream

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.Reader

/** Retains only the small fields used by the TV, not a String or JSON tree of the lineup. */
internal fun readLiveChannels(input: Reader, requested: Group, languages: BrowseLanguages = BrowseLanguages()): List<Channel> =
    JsonReader(input).use { json ->
        json.strictness = Strictness.STRICT
        val channels = LinkedHashMap<String, Channel>()
        val adultGroup = LiveLabels.adultCategory(requested.name)
        var count = 0
        var validScopedRow = false
        var uncertainRow = false
        json.beginArray()
        while (json.hasNext()) {
            if (++count > 100_000) throw XtreamFailure("The live lineup exceeds the supported channel count.")
            if (json.peek() != JsonToken.BEGIN_OBJECT) {
                uncertainRow = true
                json.skipBounded(1)
                continue
            }
            var id: String? = null
            var group: String? = ""
            var name: String? = null
            var extension = ""
            json.beginObject()
            while (json.hasNext()) when (json.nextName()) {
                "stream_id" -> id = json.idOrNull()
                "category_id" -> group = json.idOrNull(allowUnlabelled = true)
                "name" -> name = json.textOrNull(512)
                "container_extension" -> extension = json.textOrNull(24)?.let(::format).orEmpty()
                else -> json.skipBounded(2)
            }
            json.endObject()
            if (group != null && group.isNotEmpty() && group != requested.id) continue
            if (group == null || id == null || name == null) {
                uncertainRow = true
                continue
            }
            validScopedRow = true
            if (!LiveLabels.isChannelDivider(name) && languages.channel(name, adultGroup)) {
                channels.putIfAbsent(id, Channel(id, name, requested.id, extension))
            }
        }
        json.endArray()
        if (json.peek() != JsonToken.END_DOCUMENT || (count > 0 && !validScopedRow) ||
            (channels.isEmpty() && uncertainRow)) throw invalidResponse()
        channels.values.toList()
    }

private fun JsonReader.textOrNull(max: Int): String? =
    if (peek() == JsonToken.STRING) nextString().trim().takeIf { it.isNotEmpty() && it.length <= max }
    else { skipBounded(2); null }

private fun JsonReader.idOrNull(allowUnlabelled: Boolean = false): String? = when (peek()) {
    JsonToken.STRING -> nextString().takeIf {
        (allowUnlabelled && it.isEmpty()) || (it.isNotBlank() && it.length <= 256 && it.none(Char::isISOControl))
    }
    JsonToken.NUMBER -> nextString().toLongOrNull()?.toString()
    JsonToken.NULL -> { nextNull(); if (allowUnlabelled) "" else null }
    else -> { skipBounded(2); null }
}

// Unknown metadata is skipped without allocating its string values. Bound structure separately.
private fun JsonReader.skipBounded(depth: Int) {
    if (depth > 32) throw invalidResponse()
    when (peek()) {
        JsonToken.BEGIN_ARRAY -> {
            beginArray(); while (hasNext()) skipBounded(depth + 1); endArray()
        }
        JsonToken.BEGIN_OBJECT -> {
            beginObject(); while (hasNext()) { nextName(); skipBounded(depth + 1) }; endObject()
        }
        JsonToken.END_ARRAY, JsonToken.END_OBJECT, JsonToken.END_DOCUMENT -> throw IOException("Invalid JSON structure")
        else -> skipValue()
    }
}
