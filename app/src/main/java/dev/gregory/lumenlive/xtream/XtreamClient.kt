package dev.gregory.lumenlive.xtream

import java.io.IOException
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import com.google.gson.stream.MalformedJsonException

class XtreamClient {
    @Volatile internal var languages = BrowseLanguages()
    private val apiHttp = noAutomaticRedirects()
        .connectTimeout(8, SECONDS)
        .readTimeout(12, SECONDS)
        .callTimeout(20, SECONDS)
        .addInterceptor(ApiRedirects())
        .build()
    // Cold lineups can take most of the call budget before the first byte arrives.
    private val liveHttp = apiHttp.newBuilder().readTimeout(60, SECONDS).build()
    private val media = MediaRedirects { host ->
        android.security.NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted(host)
    }
    val mediaHttp: OkHttpClient get() = media.client

    private val guidePermits = Semaphore(4)
    private val pendingGuides = AtomicInteger()

    suspend fun connect(account: Account): Catalog {
        return catalog(account, authenticate(account))
    }

    internal suspend fun authenticate(account: Account): Set<String> =
        fetch(account, limit = 128 * 1024L, decode = XtreamPayload::auth)

    suspend fun catalog(account: Account, allowedFormats: Set<String> = emptySet()): Catalog {
        val groups = fetch(account, "get_live_categories", limit = 2 * 1024 * 1024L, decode = XtreamPayload::liveGroups)
        val (available, hidden) = groups.partition { it.streamCount != 0L && languages.category(it.name) }
        return Catalog(available, allowedFormats.toSet(), hidden.mapTo(hashSetOf(), Group::id))
    }

    suspend fun channels(account: Account, group: Group, hiddenGroupIds: Set<String>): List<Channel> {
        require(group.id.isNotBlank() && group.id !in hiddenGroupIds && group.streamCount != 0L && languages.category(group.name))
        return fetchBody(account, "get_live_streams", extra = "category_id" to group.id, limit = 64 * 1024 * 1024L, seconds = 60) {
            val reader = it.inputStream().reader(Charsets.UTF_8)
            readLiveChannels(reader, group, languages)
        }
    }

    internal suspend fun <T> fetchDemand(
        account: Account, action: String, parameter: Pair<String, String>? = null,
        limit: Long, decode: (BufferedSource) -> T,
    ): T = fetchBody(account, action, limit = limit, seconds = 45, extra = parameter, decode = decode)

    suspend fun guide(account: Account, channel: Channel): List<Program> {
        if (pendingGuides.incrementAndGet() > 16) {
            pendingGuides.decrementAndGet()
            throw XtreamFailure("Programme information is temporarily unavailable.")
        }
        return try {
            guidePermits.withPermit {
                fetch(account, "get_short_epg", channel.id, limit = 512 * 1024L, decode = XtreamPayload::guide)
            }
        } finally {
            pendingGuides.decrementAndGet()
        }
    }

    fun stream(account: Account, channel: Channel, allowedFormats: Set<String>): HttpUrl {
        if (channel.id.isBlank() || channel.id.length > 256 || channel.id.any(Char::isISOControl)) {
            throw XtreamFailure("This channel has no usable stream identifier.")
        }
        val declared = format(channel.extension)
        val supported = if (allowedFormats.isEmpty()) setOf(declared) else allowedFormats.map(::format).toSet()
        val extension = listOf(declared, "ts", "m3u8").firstOrNull { it in supported && it in setOf("ts", "m3u8") }
            ?: throw XtreamFailure("The portal did not declare a supported live format for this channel.")
        val url = account.portal.base.newBuilder()
            .addPathSegment("live")
            .addPathSegment(account.username)
            .addPathSegment(account.password)
            .addPathSegment("${channel.id}.$extension")
            .build()
        media.use(account)
        return url
    }

    internal fun onDemandStream(account: Account, id: String, extension: String, episode: Boolean): HttpUrl {
        if (id.isBlank() || id.length > 256 || id.any(Char::isISOControl) || id in setOf(".", "..")) {
            throw XtreamFailure("This title has no usable stream identifier.")
        }
        val container = extension.trim().removePrefix(".").lowercase().ifEmpty { "mp4" }
        if (container !in setOf("mp4", "mkv", "m3u8", "ts", "webm", "mov", "avi", "flv", "mpeg", "mpg", "m4v")) {
            throw XtreamFailure("This title uses an unsupported video format.")
        }
        val url = account.portal.base.newBuilder().addPathSegment(if (episode) "series" else "movie")
            .addPathSegment(account.username).addPathSegment(account.password)
            .addPathSegment("$id.$container").build()
        media.use(account)
        return url
    }

    /** Revoke remembered CDN origins and drop the media account when playback is handed off/signs out. */
    fun clearMediaSession() { media.clear() }

    private suspend fun <T> fetch(
        account: Account,
        action: String? = null,
        streamId: String? = null,
        limit: Long,
        decode: (String) -> T,
    ): T = fetchBody(account, action, streamId, limit) { decode(it.readUtf8()) }

    private suspend fun <T> fetchBody(
        account: Account,
        action: String? = null,
        streamId: String? = null,
        limit: Long,
        seconds: Long = 20,
        extra: Pair<String, String>? = null,
        decode: (BufferedSource) -> T,
    ): T = suspendCancellableCoroutine { continuation ->
        val url = account.portal.base.newBuilder().addPathSegment("player_api.php")
            .addQueryParameter("username", account.username)
            .addQueryParameter("password", account.password)
            .apply {
                if (action != null) addQueryParameter("action", action)
                if (streamId != null) addQueryParameter("stream_id", streamId)
                if (extra != null) addQueryParameter(extra.first, extra.second)
            }.build()
        val request = Request.Builder().url(url).cacheControl(CacheControl.FORCE_NETWORK)
            .header("Accept", "application/json").get().build()
        val live = action == "get_live_streams" || action == "get_live_categories"
        val call = (if (live) liveHttp else apiHttp).newCall(request)
        fun failureFor(error: IOException) = if (live && error is java.io.InterruptedIOException) {
            XtreamFailure("The live TV request timed out. Check your connection and retry.", networkFailure = true)
        } else networkFailure(error)
        call.timeout().timeout(seconds, SECONDS)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(failureFor(e))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use {
                        if (!continuation.isActive) return
                        if (!it.isSuccessful) throw XtreamFailure("The portal returned HTTP ${it.code}.", it.code)
                        val body = it.body ?: throw invalidResponse()
                        if (body.contentLength() > limit) throw tooLarge(action)
                        val limited = object : ForwardingSource(body.source()) {
                            private var remaining = limit

                            override fun read(sink: Buffer, byteCount: Long): Long {
                                if (byteCount == 0L) return 0L
                                if (remaining == 0L) {
                                    if (super.read(Buffer(), 1) != -1L) throw tooLarge(action)
                                    return -1L
                                }
                                return super.read(sink, minOf(byteCount, remaining)).also { n ->
                                    if (n > 0L) remaining -= n
                                }
                            }
                        }.buffer()
                        decode(limited)
                    }
                } catch (failure: XtreamFailure) {
                    continuation.resumeWithException(failure)
                    return
                } catch (_: MalformedJsonException) {
                    continuation.resumeWithException(invalidResponse())
                    return
                } catch (failure: IOException) {
                    continuation.resumeWithException(failureFor(failure))
                    return
                } catch (_: Exception) {
                    continuation.resumeWithException(invalidResponse())
                    return
                }
                continuation.resume(result)
            }
        })
    }

    private fun tooLarge(action: String?) = XtreamFailure(
        if (action == "get_live_streams") "The live lineup exceeds the supported response size."
        else "The portal response is too large.",
    )

    private fun networkFailure(failure: IOException) = if (failure is ApiRedirectRejected) {
        XtreamFailure("The portal sent an unsafe redirect.", failure.status)
    } else {
        XtreamFailure("Couldn't reach the portal. Check the address and network connection.", networkFailure = true)
    }
}
