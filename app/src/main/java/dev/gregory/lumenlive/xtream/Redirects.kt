package dev.gregory.lumenlive.xtream

import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response

// The phone provider serves the same authenticated portal over IPv6 but rejects IPv4.
internal val portalDns = object : okhttp3.Dns {
    override fun lookup(hostname: String): List<java.net.InetAddress> {
        val addresses = okhttp3.Dns.SYSTEM.lookup(hostname)
        return if (dev.gregory.lumenlive.BuildConfig.BUILD_TYPE == "mobile")
            addresses.sortedBy { it !is java.net.Inet6Address } else addresses
    }
}

internal fun noAutomaticRedirects() = OkHttpClient.Builder()
    .dns(portalDns)
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)

internal fun HttpUrl.sameOrigin(other: HttpUrl): Boolean = scheme == other.scheme && host == other.host && port == other.port

internal val Response.isFollowableRedirect: Boolean get() = code in setOf(301, 302, 303, 307, 308)
internal const val MAX_REDIRECTS = 4

internal fun Response.redirectTarget(): HttpUrl? {
    val location = headers.values("Location").singleOrNull()?.takeIf(String::isNotEmpty) ?: return null
    val parsed = strictUri(location) ?: return null
    if (parsed.rawFragment != null || (parsed.rawAuthority != null && parsed.host == null) ||
        (parsed.scheme != null && parsed.rawAuthority == null) || location.startsWith("///")) return null
    return request.url.resolve(location)?.takeIf { it.username.isEmpty() && it.password.isEmpty() }
}

internal class ApiRedirectRejected(val status: Int) : IOException("The portal sent an unsafe redirect.")

internal class ApiRedirects : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        var request = chain.request()
        val origin = request.url
        var followed = 0
        while (true) {
            val response = chain.proceed(request)
            if (!response.isFollowableRedirect) return response
            response.use {
                val target = it.redirectTarget()?.takeIf(origin::sameOrigin)
                if (target == null || followed >= MAX_REDIRECTS) throw ApiRedirectRejected(it.code)
                request = request.newBuilder().url(target).removeHeader("Host").build()
                followed++
            }
        }
    }
}
