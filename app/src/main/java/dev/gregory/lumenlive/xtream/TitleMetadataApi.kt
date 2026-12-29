package dev.gregory.lumenlive.xtream

import android.graphics.BitmapFactory
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.MalformedJsonException
import dev.gregory.lumenlive.metadata.TitleMetadata
import java.io.EOFException
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.nio.charset.CharacterCodingException
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okio.BufferedSource

internal data class TitleInfo(val metadata: TitleMetadata, val episodes: List<DemandEpisode>? = null)

internal suspend fun XtreamClient.titleMetadata(account: Account, kind: DemandKind, id: String): TitleMetadata =
    titleInfo(account, kind, id).metadata

internal suspend fun XtreamClient.titleInfo(account: Account, kind: DemandKind, id: String): TitleInfo {
    if (!usableDemandId(id)) throw XtreamFailure("This title has no usable identifier.")
    return when (kind) {
        DemandKind.Movies -> fetchDemand(account, "get_vod_info", "vod_id" to id, limit = 1024L * 1024) {
            TitleInfo(readTitleMetadata(it, account, movie = true))
        }
        DemandKind.Series -> fetchDemand(account, "get_series_info", "series_id" to id, limit = 8L * 1024 * 1024) {
            // Parsing to END_DOCUMENT validates and buffers this same bounded response for the episode parser.
            val metadata = readTitleMetadata(it.peek(), account, movie = false)
            val episodes = try { OnDemandPayload.episodes(it) } catch (_: XtreamFailure) { null }
            TitleInfo(metadata, episodes)
        }
    }
}

private fun readTitleMetadata(source: BufferedSource, account: Account, movie: Boolean): TitleMetadata = try {
    JsonReader(InputStreamReader(source.inputStream(), Charsets.UTF_8.newDecoder())).use { json ->
        json.strictness = Strictness.STRICT
        var info: TitleMetadata? = null
        var movieData: TitleMetadata? = null
        val seen = hashSetOf<String>()
        json.beginObject()
        while (json.hasNext()) {
            val name = json.nextName()
            if (name == "info" || movie && name == "movie_data") {
                if (!seen.add(name)) throw invalidResponse()
                val fields = json.readMetadataSection(account)
                if (name == "info") info = fields else movieData = fields
            } else json.skipTitleValue(2)
        }
        json.endObject()
        if (json.peek() != JsonToken.END_DOCUMENT) throw invalidResponse()
        val primary = info ?: movieData ?: throw invalidResponse()
        val fallback = movieData ?: TitleMetadata()
        TitleMetadata(
            genres = primary.genres.ifEmpty { fallback.genres },
            releaseDate = primary.releaseDate ?: fallback.releaseDate,
            description = primary.description ?: fallback.description,
            rating = primary.rating ?: fallback.rating,
            posterUrl = primary.posterUrl ?: fallback.posterUrl,
        )
    }
} catch (_: MalformedJsonException) {
    throw invalidResponse()
} catch (_: CharacterCodingException) {
    throw invalidResponse()
} catch (_: EOFException) {
    throw invalidResponse()
} catch (_: IllegalStateException) {
    throw invalidResponse()
}

private val genreFields = listOf("genre", "genres")
private val dateFields = listOf("releasedate", "release_date", "releaseDate", "first_air_date", "air_date", "release_year", "year")
private val descriptionFields = listOf("plot", "description", "overview", "synopsis")
private val ratingFields = listOf("rating", "imdb_rating", "tmdb_rating", "vote_average", "rating_5based")
private val artFields = listOf("cover_big", "movie_image", "cover", "poster_url", "poster", "poster_path", "stream_icon")

private fun JsonReader.readMetadataSection(account: Account): TitleMetadata? {
    if (peek() != JsonToken.BEGIN_OBJECT) {
        skipTitleValue(2)
        return null
    }
    val genres = hashMapOf<String, List<String>>()
    val text = hashMapOf<String, String>()
    val ratings = hashMapOf<String, Double>()
    beginObject()
    while (hasNext()) {
        val name = nextName()
        when (name) {
            in genreFields -> readGenres().takeIf { it.isNotEmpty() }?.let { genres.putIfAbsent(name, it) }
            in dateFields -> titleText(64, number = true)?.let { text.putIfAbsent(name, it) }
            in descriptionFields -> titleText(8192, multiline = true)?.let { text.putIfAbsent(name, it) }
            in ratingFields -> titleText(24, number = true)?.toDoubleOrNull()?.let { rating ->
                val normalized = if (name == "rating_5based") rating * 2 else rating
                if (normalized in 0.0..10.0) ratings.putIfAbsent(name, normalized)
            }
            in artFields -> readArtwork(account)?.let { text.putIfAbsent(name, it) }
            else -> skipTitleValue(3)
        }
    }
    endObject()
    return TitleMetadata(
        genres = genreFields.firstNotNullOfOrNull(genres::get).orEmpty(),
        releaseDate = dateFields.firstNotNullOfOrNull(text::get),
        description = descriptionFields.firstNotNullOfOrNull(text::get),
        rating = ratingFields.firstNotNullOfOrNull(ratings::get),
        posterUrl = artFields.firstNotNullOfOrNull(text::get),
    )
}

private val genreSeparator = Regex("[,/;|]")
private fun JsonReader.readGenres(): List<String> {
    val result = linkedMapOf<String, String>()
    fun add(value: String?) {
        if (value == null) return
        for (piece in genreSeparator.splitToSequence(value)) {
            val genre = piece.trim()
            if (result.size == 24) break
            if (genre.length in 1..80) result.putIfAbsent(genre.lowercase(), genre)
        }
    }
    if (peek() == JsonToken.BEGIN_ARRAY) {
        beginArray()
        while (hasNext()) {
            if (result.size == 24) skipTitleValue(4)
            else if (peek() == JsonToken.BEGIN_OBJECT) {
                beginObject()
                while (hasNext()) {
                    if (nextName() == "name") add(titleText(80, depth = 5)) else skipTitleValue(5)
                }
                endObject()
            } else add(titleText(256, depth = 4))
        }
        endArray()
    } else add(titleText(1024))
    return result.values.toList()
}

private fun JsonReader.titleText(
    cap: Int, number: Boolean = false, multiline: Boolean = false, depth: Int = 3,
): String? {
    if (peek() != JsonToken.STRING && !(number && peek() == JsonToken.NUMBER)) {
        skipTitleValue(depth)
        return null
    }
    return nextString().takeIf { it.length <= cap }?.let(::repairProviderText)?.trim()?.takeIf { value ->
        value.isNotEmpty() && value.none { it.isISOControl() && !(multiline && it in "\r\n\t") }
    }
}

// Providers occasionally serialize UTF-8 as Latin-1 or Windows-1252. Repair only complete
// UTF-8 sequences, leaving the rest of a mixed-language string and any genuine Unicode alone.
private val windows1252Tail = "€\u0081‚ƒ„…†‡ˆ‰Š‹Œ\u008DŽ\u008F\u0090‘’“”•–—˜™š›œ\u009DžŸ"
private fun Char.providerByte(): Int = if (code <= 255) code else windows1252Tail.indexOf(this).let {
    if (it >= 0) 0x80 + it else -1
}

private fun repairProviderText(raw: String): String {
    fun pass(text: String): String = buildString(text.length) {
        var index = 0
        while (index < text.length) {
            val first = text[index].code
            val width = when (first) { in 0xC2..0xDF -> 2; in 0xE0..0xEF -> 3; in 0xF0..0xF4 -> 4; else -> 0 }
            if (width > 0 && index + width <= text.length) {
                var codePoint = first and (0x7f shr width)
                var valid = true
                for (offset in 1 until width) {
                    val tail = text[index + offset].providerByte()
                    if (tail !in 0x80..0xBF) { valid = false; break }
                    codePoint = (codePoint shl 6) or (tail and 0x3F)
                }
                if (valid && codePoint >= when (width) { 2 -> 0xA0; 3 -> 0x800; else -> 0x10000 } &&
                    codePoint <= 0x10FFFF && codePoint !in 0xD800..0xDFFF) {
                    appendCodePoint(codePoint)
                    index += width
                    continue
                }
            }
            append(text[index++])
        }
    }
    return if (raw.any { it.code in 0xC2..0xF4 }) pass(pass(raw)) else raw
}

private fun JsonReader.skipTitleValue(depth: Int) {
    if (depth > 32) throw invalidResponse()
    when (peek()) {
        JsonToken.BEGIN_OBJECT -> {
            beginObject(); while (hasNext()) { nextName(); skipTitleValue(depth + 1) }; endObject()
        }
        JsonToken.BEGIN_ARRAY -> {
            beginArray(); while (hasNext()) skipTitleValue(depth + 1); endArray()
        }
        JsonToken.END_ARRAY, JsonToken.END_OBJECT, JsonToken.END_DOCUMENT -> throw invalidResponse()
        else -> skipValue()
    }
}

private fun JsonReader.readArtwork(account: Account): String? {
    fun readUrl(): String? {
        if (peek() != JsonToken.STRING) { skipTitleValue(4); return null }
        val url = parseTitlePosterUrl(nextString().trim()) ?: return null
        val values = listOf(url.host) + url.host.split('.') + url.pathSegments
        if (listOf(account.username, account.password).any { secret ->
                values.any { it.equals(secret, ignoreCase = true) || secret.length >= 4 && it.contains(secret, ignoreCase = true) }
            }) return null
        return url.toString()
    }
    if (peek() != JsonToken.BEGIN_ARRAY) return readUrl()
    beginArray()
    var result: String? = null
    while (hasNext()) {
        if (result == null) result = readUrl() else skipTitleValue(4)
    }
    endArray()
    return result
}

private val posterHostLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
private val ipv4Literal = Regex("[0-9]+(?:\\.[0-9]+){3}")
private val escapedAgain = Regex("%[0-9a-fA-F]{2}")
private val localHostSuffixes = listOf("localhost", "localdomain", "local", "internal", "lan", "home", "home.arpa", "onion")
private val credentialPathStarts = setOf("live", "movie", "series", "timeshift", "player_api.php", "get.php", "xmltv.php")

internal fun parseTitlePosterUrl(raw: String): HttpUrl? {
    if (raw.length > 2048) return null
    val uri = strictUri(raw) ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.host == null || uri.rawAuthority.endsWith(':') ||
        uri.rawQuery != null || uri.rawFragment != null) return null
    val url = raw.toHttpUrlOrNull() ?: return null
    if (url.port != 443 || url.encodedPath == "/" || url.pathSegments.any { part ->
            part.any { it.isISOControl() || it in "/\\?=#;" } || escapedAgain.containsMatchIn(part)
        } || url.pathSegments.firstOrNull { it.isNotEmpty() }?.lowercase() in credentialPathStarts) return null
    val host = url.host
    if (':' in host || ipv4Literal.matches(host)) {
        // This branch takes numeric addresses only; no DNS needed to reject unsafe literals.
        val literal = try { InetAddress.getByName(host) } catch (_: UnknownHostException) { return null }
        if (!isPublicPosterAddress(literal)) return null
    } else {
        val labels = host.split('.')
        if (host.length > 253 || labels.size < 2 || labels.any { !posterHostLabel.matches(it) } ||
            labels.last().first() !in 'a'..'z' || localHostSuffixes.any { host == it || host.endsWith(".$it") }) return null
    }
    return url
}

private fun isPublicPosterAddress(address: InetAddress?): Boolean {
    if (address == null || !isPublicCdnAddress(address)) return false
    val bytes = address.address
    // Also exclude the retired IPv4 relay range (192.88.99.0/24).
    return !(bytes.size == 4 && bytes[0] == 192.toByte() && bytes[1] == 88.toByte() && bytes[2] == 99.toByte())
}

internal fun requirePublicPosterAddresses(addresses: List<InetAddress>): List<InetAddress> {
    if (addresses.isEmpty() || addresses.any { !isPublicPosterAddress(it) }) {
        throw UnsafePosterDestination()
    }
    return addresses
}

private const val MAX_POSTER_BYTES = 2L * 1024 * 1024
private val posterTypes = setOf("image/jpeg", "image/png", "image/webp")
private val posterHttp by lazy {
    noAutomaticRedirects()
        .proxy(Proxy.NO_PROXY)
        .cookieJar(CookieJar.NO_COOKIES)
        .authenticator(Authenticator.NONE)
        .proxyAuthenticator(Authenticator.NONE)
        // No HTTP/2 origin coalescing: every connection is for the requested poster host.
        .protocols(listOf(Protocol.HTTP_1_1))
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = requirePublicPosterAddresses(Dns.SYSTEM.lookup(hostname))
        })
        .connectTimeout(5, SECONDS)
        .readTimeout(5, SECONDS)
        .callTimeout(10, SECONDS)
        .addNetworkInterceptor { chain ->
            val route = chain.connection()?.route()
            if (route?.proxy != Proxy.NO_PROXY || !isPublicPosterAddress(route.socketAddress.address)) {
                throw UnsafePosterDestination()
            }
            chain.proceed(chain.request())
        }.build()
}

internal suspend fun fetchTitlePoster(url: String): ByteArray? {
    val target = parseTitlePosterUrl(url) ?: return null
    val request = Request.Builder().url(target)
        .header("Accept", posterTypes.joinToString(", "))
        .header("Accept-Encoding", "identity").get().build()
    return posterHttp.newCall(request).awaitPoster(::validPosterImage)
}

private class UnsafePosterDestination : UnknownHostException("Unsafe poster destination.")

// A permanent rejection is not a missing download. Only temporary failures enter idle backoff.
internal suspend fun Call.awaitPoster(validate: (ByteArray, String) -> Boolean): ByteArray? =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (e is UnsafePosterDestination || e is javax.net.ssl.SSLException) continuation.resume(null)
                else continuation.resumeWithException(XtreamFailure("Poster download interrupted.", networkFailure = true))
            }

            override fun onResponse(call: Call, response: Response) {
                val bytes = try {
                    response.use {
                        if (it.code == 408 || it.code == 429 || it.code in 500..599) {
                            throw XtreamFailure("Poster temporarily unavailable.", status = it.code)
                        }
                        val encoding = it.header("Content-Encoding")
                        val body = it.body
                        if (!continuation.isActive || it.code != 200 || body == null ||
                            (encoding != null && !encoding.equals("identity", ignoreCase = true))) null
                        else readTitlePoster(body.source(), body.contentType()?.let { type -> "${type.type}/${type.subtype}" },
                            body.contentLength(), validate)
                    }
                } catch (failure: XtreamFailure) {
                    continuation.resumeWithException(failure)
                    return
                } catch (error: IOException) {
                    onFailure(call, error)
                    return
                } catch (_: RuntimeException) { null }
                continuation.resume(bytes)
            }
        })
    }

internal fun readTitlePoster(
    source: BufferedSource, type: String?, length: Long, validateImage: (ByteArray, String) -> Boolean,
): ByteArray? {
    if (type == null || type !in posterTypes || length == 0L || length > MAX_POSTER_BYTES ||
        source.request(MAX_POSTER_BYTES + 1)) return null
    val bytes = source.readByteArray()
    if (bytes.isEmpty() || length >= 0 && bytes.size.toLong() != length) return null
    return bytes.takeIf { validateImage(it, type) }
}

private fun validPosterImage(bytes: ByteArray, type: String): Boolean {
    // Query bounds without allocating a bitmap from an untrusted image.
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    return options.outMimeType == type && permissiblePosterDimensions(options.outWidth, options.outHeight)
}

internal fun permissiblePosterDimensions(width: Int, height: Int): Boolean =
    width in 1..3072 && height in 1..3072 && width.toLong() * height <= 4L * 1024 * 1024
