package dev.gregory.lumenlive.xtream

import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.Base64
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Dns
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/** One active account for the app's single player. API requests never use this client. */
internal class MediaRedirects(
    private val permitsCleartextHost: (String) -> Boolean = { false },
) : Interceptor {
    private val active = AtomicReference<Scope?>(null)

    val client = noAutomaticRedirects()
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(10, SECONDS)
        .readTimeout(15, SECONDS)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                if (active.get()?.account?.portal?.base?.host == hostname) return portalDns.lookup(hostname)
                val addresses = Dns.SYSTEM.lookup(hostname)
                if (addresses.isEmpty() || addresses.any { !isPublicCdnAddress(it) }) {
                    throw UnknownHostException("Unsafe media destination.")
                }
                return addresses
            }
        })
        .addInterceptor(this)
        .addNetworkInterceptor { chain ->
            // Check the actual connection too (including pooled routes and HTTP proxies).
            if (chain.request().tag(CdnHop::class.java) != null) {
                val route = chain.connection()?.route() ?: throw rejected()
                if (route.proxy.type() != Proxy.Type.DIRECT || !isPublicCdnAddress(route.socketAddress.address)) {
                    throw rejected()
                }
            }
            chain.proceed(chain.request())
        }
        .build()

    fun use(account: Account) {
        active.updateAndGet { previous ->
            if (previous != null && previous.account.portal.url == account.portal.url &&
                previous.account.username == account.username && previous.account.password == account.password) previous
            else Scope(account)
        }
    }

    fun clear() { active.set(null) }

    override fun intercept(chain: Interceptor.Chain): Response {
        val scope = active.get() ?: throw rejected()
        val origin = scope.account.portal.base
        var request = chain.request()
        if (request.method != "GET" && request.method != "HEAD") throw rejected()
        if (!origin.sameOrigin(request.url)) {
            if (!scope.isTrusted(request.url.host) || !isOpaqueCdnUrl(request.url, scope.account)) throw rejected()
            request = request.forCdn(request.url)
        } else if (request.url.username.isNotEmpty() || request.url.password.isNotEmpty() || request.url.fragment != null) {
            throw rejected()
        }
        var followed = 0
        while (true) {
            if (active.get() !== scope) throw rejected()
            val response = chain.proceed(request)
            if (!response.isFollowableRedirect) return response
            response.use {
                if (!request.url.isHttps && !origin.sameOrigin(request.url)) {
                    throw rejected(MediaPolicyReason.CLEARTEXT_MEDIA_CHAIN, it.code)
                }
                val target = it.redirectTarget() ?: throw rejected(MediaPolicyReason.INVALID_REDIRECT, it.code)
                if (followed++ >= MAX_REDIRECTS) throw rejected(MediaPolicyReason.REDIRECT_LIMIT, it.code)
                request = when {
                    request.url.isHttps && !target.isHttps -> {
                        val media = cleartextPlaybackRedirect(request.url, target, scope.account, permitsCleartextHost)
                            ?: throw rejected(MediaPolicyReason.CLEARTEXT_MEDIA_DESTINATION, it.code)
                        request.forCdn(media)
                    }
                    origin.sameOrigin(target) && origin.sameOrigin(request.url) ->
                        request.newBuilder().url(target).removeHeader("Host").build()
                    !origin.sameOrigin(target) && isOpaqueCdnUrl(target, scope.account) -> {
                        scope.trust(target.host)
                        request.forCdn(target)
                    }
                    else -> throw rejected(when {
                        !origin.sameOrigin(target) && target.encodedQuery != null -> MediaPolicyReason.CROSS_ORIGIN_QUERY
                        else -> MediaPolicyReason.REDIRECT_DESTINATION
                    }, it.code)
                }
            }
        }
    }

    private fun Request.forCdn(target: HttpUrl): Request {
        // Don't forward authorization, cookies, referers, origin or arbitrary app headers.
        val safe = Headers.Builder()
        headers("Range").singleOrNull()?.takeIf(byteRange::matches)?.let { safe.add("Range", it) }
        return Request.Builder().url(target).method(method, null).headers(safe.build())
            .tag(CdnHop::class.java, CdnHop).build()
    }

    private class Scope(val account: Account) {
        private val trusted = linkedSetOf<String>()
        @Synchronized fun isTrusted(host: String) = host in trusted
        @Synchronized fun trust(host: String) {
            if (host !in trusted && trusted.size >= 8) trusted.remove(trusted.first())
            trusted += host
        }
    }

    private object CdnHop
}

/** The portal can give the player a scoped playback link, never a cleartext account endpoint. */
internal fun cleartextPlaybackRedirect(
    from: HttpUrl, location: HttpUrl, account: Account, permitsHost: (String) -> Boolean,
): HttpUrl? {
    val origin = account.portal.base
    val base = origin.pathSegments.dropLastWhile(String::isEmpty)
    val source = from.pathSegments.drop(base.size)
    if (!from.isHttps || !origin.sameOrigin(from) || from.pathSegments.take(base.size) != base ||
        source.size != 4 || source[0] !in playbackRoutes || source[1] != account.username ||
        source[2] != account.password || from.encodedQuery != null) return null
    // Android allows the provider's CDN zone; only its two-level delivery nodes serve media.
    if (location.scheme != "http" || location.port != 80 || location.host == origin.host ||
        !cdnHost.matches(location.host) || location.host.count { it == '.' } != 3 ||
        !permitsHost(location.host) || location.username.isNotEmpty() ||
        location.password.isNotEmpty() || location.encodedQuery != null || location.fragment != null) return null
    val parts = location.encodedPathSegments
    if (parts.size != 4 || parts[0] != "live" || parts[1] != "play" ||
        !playbackToken.matches(parts[2]) || !playbackId.matches(parts[3]) ||
        containsAccountCredentials(location, parts.drop(2), account)) return null
    val token = parts[2].trimEnd('=')
    val credentials = listOf(account.username, account.password)
    if (listOf(Base64.getUrlDecoder(), Base64.getDecoder()).any { decoder ->
            runCatching { decoder.decode(token).toString(Charsets.UTF_8) }.getOrNull()?.let { decoded ->
                credentials.any { decoded == it || it.length >= 4 && decoded.contains(it, ignoreCase = true) }
            } == true
        }) return null
    return location
}

private val playbackRoutes = setOf("live", "movie", "series")
private val playbackToken = Regex("[A-Za-z0-9_+\\-]{16,192}={0,2}")
private val playbackId = Regex("[0-9]{1,20}")

// V1 deliberately supports only queryless CDN links with an opaque path token. Xtream
// routes, named/escaped parameters and arbitrary redirects aren't a safe CDN contract.
private val cdnHost = Regex("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}")
private val cdnPart = Regex("[A-Za-z0-9_-]{1,128}")
private val cdnMedia = Regex("([A-Za-z0-9_-]{1,128})\\.(?i:m3u8|ts|m4s|mp4|aac|vtt|key)")
private val byteRange = Regex("bytes=[0-9]{1,19}-[0-9]{0,19}|bytes=-[0-9]{1,19}")
private val credentialRoutes = setOf("live", "movie", "series", "timeshift")

internal fun isOpaqueCdnUrl(url: HttpUrl, account: Account): Boolean {
    if (url.scheme != "https" || url.port != 443 || url.host == account.portal.base.host ||
        !cdnHost.matches(url.host) || url.username.isNotEmpty() || url.password.isNotEmpty() ||
        url.encodedQuery != null || url.fragment != null || url.encodedPath.length > 2048) return false
    val parts = url.encodedPathSegments
    if (parts.size > 16 || parts.any { it.lowercase() in credentialRoutes }) return false
    val tokens = parts.dropLast(1) + (cdnMedia.matchEntire(parts.last())?.groupValues?.get(1) ?: parts.last())
    if (tokens.any { !cdnPart.matches(it) } || tokens.none { it.length >= 16 && it.any(Char::isDigit) &&
            it.any(Char::isLetter) }) return false
    return !containsAccountCredentials(url, tokens, account)
}

private fun containsAccountCredentials(url: HttpUrl, tokens: List<String>, account: Account): Boolean {
    val raw = listOf(account.username, account.password)
    if (raw.any { it.length >= 4 && (url.encodedPath.contains(it, ignoreCase = true) ||
            url.host.contains(it, ignoreCase = true)) }) return true
    val encoded = listOf(Base64.getUrlEncoder(), Base64.getEncoder()).flatMap { encoder ->
        (raw.filter { it.length >= 3 } + "${account.username}:${account.password}").map {
            encoder.withoutPadding().encodeToString(it.toByteArray(Charsets.UTF_8))
        }
    }
    return (tokens + url.host.split('.')).any { part ->
        raw.any { part.equals(it, ignoreCase = true) } || encoded.any { part.contains(it, ignoreCase = true) }
    }
}

internal fun isPublicCdnAddress(address: InetAddress?): Boolean {
    if (address == null || address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress) return false
    val bytes = address.address
    val a = bytes[0].toInt() and 255
    val b = bytes[1].toInt() and 255
    val c = bytes[2].toInt() and 255
    if (bytes.size == 16) {
        // Only public IPv6 unicast; exclude IETF special use, documentation and 6to4.
        return a in 0x20..0x3f && !(a == 0x20 && (b == 2 || (b == 1 &&
            (c < 2 || c == 0x0d && (bytes[3].toInt() and 255) == 0xb8)))) && !(a == 0x3f && b == 0xff)
    }
    return a in 1..223 && !(a == 100 && b in 64..127) && !(a == 192 && b == 0 && c in setOf(0, 2)) &&
        !(a == 198 && (b in 18..19 || b == 51 && c == 100)) && !(a == 203 && b == 0 && c == 113)
}

internal enum class MediaPolicyReason {
    REQUEST_POLICY, INVALID_REDIRECT, REDIRECT_LIMIT, CLEARTEXT_MEDIA_DESTINATION,
    CLEARTEXT_MEDIA_CHAIN, CROSS_ORIGIN_QUERY, REDIRECT_DESTINATION,
}

internal class MediaPolicyRejected(val reason: MediaPolicyReason, val status: Int?) :
    IOException("The media request was blocked by the portal safety policy.")

private fun rejected(reason: MediaPolicyReason = MediaPolicyReason.REQUEST_POLICY, status: Int? = null) =
    MediaPolicyRejected(reason, status)
