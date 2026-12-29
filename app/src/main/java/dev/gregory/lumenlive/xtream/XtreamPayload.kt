package dev.gregory.lumenlive.xtream

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.Instant
import java.util.Base64
import java.util.Locale
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

internal object XtreamPayload {
    fun auth(body: String): Set<String> {
        val user = root<JSONObject>(body).optJSONObject("user_info") ?: throw invalidResponse()
        when (user.opt("auth")) {
            true, 1, 1L, "1", "true" -> Unit
            false, 0, 0L, "0", "false" -> throw accountDenied()
            else -> throw invalidResponse()
        }
        val status = user.opt("status")
        if (status != null && status != JSONObject.NULL &&
            (status as? String)?.trim()?.equals("Active", ignoreCase = true) != true) throw accountDenied()
        val expiry = epoch(user.opt("exp_date"))
        if (expiry != null && expiry <= Instant.now().epochSecond) throw accountDenied()
        val formats = user.optJSONArray("allowed_output_formats") ?: return emptySet()
        return buildSet {
            for (i in 0 until formats.length()) (formats.opt(i) as? String)?.trim()?.takeIf(String::isNotEmpty)
                ?.let { add(format(it)) }
        }
    }

    fun groups(body: String): List<Group> = groups(body, live = false)
    fun liveGroups(body: String): List<Group> = groups(body, live = true)

    private fun groups(body: String, live: Boolean): List<Group> = rows(body) { row ->
        val id = id(row.opt("category_id")) ?: return@rows null
        val name = row.text("category_name") ?: return@rows null
        Group(id, name, if (live) row.liveStreamCount() else null)
    }.distinctBy(Group::id)

    // Only named stream/channel counts are evidence; parent IDs and generic totals are not.
    private val streamCountFields = listOf("stream_count", "streams_count", "num_streams",
        "channel_count", "channels_count", "num_channels")

    private fun JSONObject.liveStreamCount(): Long? = streamCountFields.mapNotNull { key ->
        when (val value = opt(key)) {
            is Int -> value.toLong()
            is Long -> value
            is String -> value.trim().takeIf { it.isNotEmpty() && it.all { digit -> digit in '0'..'9' } }
                ?.toLongOrNull()
            else -> null
        }?.takeIf { it >= 0 }
    }.distinct().singleOrNull()

    fun guide(body: String): List<Program> {
        val listings = root<JSONObject>(body).optJSONArray("epg_listings") ?: throw invalidResponse()
        val entries = linkedMapOf<Long, Program>()
        for (i in 0 until listings.length()) {
            val row = listings.optJSONObject(i) ?: continue
            val start = epoch(row.opt("start_timestamp")) ?: continue
            val end = epoch(row.opt("stop_timestamp")) ?: continue
            if (end <= start) continue
            val title = row.text("title") ?: continue
            if (start !in entries) entries[start] = Program(decodeTitle(title), start, end,
                row.text("description")?.let(::decodeTitle)?.take(720)?.takeUnless { it.equals("null", true) })
            if (entries.size == 32) break
        }
        // Only an actual empty array is evidence that the previous schedule is gone.
        if (entries.isEmpty() && listings.length() > 0) throw invalidResponse()
        return entries.values.sortedBy(Program::start)
    }

    private fun decodeTitle(title: String): String {
        if (title.any { !it.isLetterOrDigit() && it !in "+/=_-" }) return title
        return try {
            val decoder = if (title.any { it == '_' || it == '-' }) Base64.getUrlDecoder() else Base64.getDecoder()
            val decoded = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(decoder.decode(title))).toString().trim().replace('\n', ' ').replace('\r', ' ')
            decoded.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) } ?: title
        } catch (_: IllegalArgumentException) {
            title
        } catch (_: CharacterCodingException) {
            title
        }
    }

    private inline fun <T> rows(body: String, decode: (JSONObject) -> T?): List<T> {
        val rows = root<JSONArray>(body)
        return buildList {
            for (i in 0 until rows.length()) rows.optJSONObject(i)?.let(decode)?.let(::add)
            if (isEmpty() && rows.length() > 0) throw invalidResponse()
        }
    }

    private inline fun <reified T> root(body: String): T = try {
        if (!hasBoundedDepth(body)) throw invalidResponse()
        val tokener = JSONTokener(body)
        val value = tokener.nextValue() as? T ?: throw invalidResponse()
        if (tokener.nextClean() != '\u0000') throw invalidResponse()
        value
    } catch (_: JSONException) {
        throw invalidResponse()
    }

    // Android's org.json is recursive and accepts comments/single-quoted strings. Bound
    // depth before handing untrusted input to it; don't let those extensions hide nesting.
    private fun hasBoundedDepth(body: String): Boolean {
        var depth = 0
        var quoted = false
        var escaped = false
        for (ch in body) {
            if (ch == '\u0000') return false
            if (quoted) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> quoted = false
                }
            } else {
                when (ch) {
                    '"' -> quoted = true
                    '{', '[' -> if (++depth > 32) return false
                    '}', ']' -> if (--depth < 0) return false
                    '/', '#', '\'', '\\' -> return false
                }
            }
        }
        return !quoted && depth == 0
    }

    private fun JSONObject.text(key: String) = (opt(key) as? String)?.trim()?.takeIf(String::isNotEmpty)
    private fun epoch(value: Any?) = id(value)?.toLongOrNull()?.takeIf { it > 0 }
    private fun id(value: Any?): String? = when (value) {
        is String -> value.takeIf { it.isNotBlank() && it.length <= 256 && it.none(Char::isISOControl) }
        is Int, is Long -> value.toString()
        else -> null
    }

    private fun accountDenied() = XtreamFailure("The portal did not authorize this account. Check its login or subscription.", accountDenied = true)
}

internal fun invalidResponse() = XtreamFailure("The portal returned an invalid response.")

internal fun format(value: String): String = when (val normalized = value.trim().lowercase(Locale.ROOT)) {
    "mpegts", "mpeg-ts" -> "ts"
    "hls" -> "m3u8"
    else -> normalized
}
