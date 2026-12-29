package dev.gregory.lumenlive.xtream

import java.io.IOException
import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class MediaRedirectTest {
    @Test
    fun supportedCleartextRedirectKeepsTheProviderLocation() {
        val account = Account(Portal.parse("https://provider.test"), "fixture-user", "synthetic-pass")
        val from = "https://provider.test/movie/fixture-user/synthetic-pass/1.ts".toHttpUrl()
        val allowed = "http://node.edge.cdn.test/live/play/${"R2b8fXYq67kz1DJ0".repeat(5)}/1234567"
        fun target(url: String) = cleartextPlaybackRedirect(from, url.toHttpUrl(), account) {
            it == "cdn.test" || it.endsWith(".cdn.test")
        }
        assertEquals(allowed, target(allowed).toString())
        val rotated = allowed.replace("node.edge.", "other.region.")
        assertEquals(rotated, target(rotated).toString())
        assertNull(target(allowed.replace("node.edge.", "")))
        assertNull(target(allowed.replace("node.edge.", "edge.")))
        assertNull(target("http://provider.test/new-path.ts"))
        assertNull(target("http://cdn.test/video/R2b8fXYq67kz1DJ0/index.ts"))
        assertNull(target("http://provider.test/movie/fixture-user/synthetic-pass/1.ts"))
        assertNull(target("http://cdn.test/movie/fixture-user/synthetic-pass/R2b8fXYq67kz1DJ0.ts"))
        assertNull(target("http://cdn.test/video/R2b8fXYq67kz1DJ0/index.ts?token=sample"))
        assertNull(target("http://cdn.test:8080/video/R2b8fXYq67kz1DJ0/index.ts"))
        assertNull(target("$allowed?token=sample"))
        assertNull(target("$allowed#fragment"))
        assertNull(target(allowed.replace("cdn.test", "unapproved.test")))
        assertNull(cleartextPlaybackRedirect("https://provider.test/player_api.php".toHttpUrl(),
            allowed.toHttpUrl(), account) { true })
        assertNull(target(allowed.replace("node.edge.cdn.test", "localhost")))
        assertNull(target(allowed.replace("cdn.test", "cdn.test:8080")))
        assertNull(target(allowed.replace("R2b8fXYq67kz1DJ0", "synthetic-pass")))
    }

    @Test
    fun vettedCdnUrlsAreOpaqueHttpsAndDoNotCarryPortalCredentials() {
        val account = Account(Portal.parse("https://provider.test"), "fixture-user", "synthetic-pass")
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("${account.username}:${account.password}".toByteArray())
        assertTrue(isOpaqueCdnUrl("https://cdn.test/video/R2b8fXYq67kz1DJ0/index.m3u8".toHttpUrl(), account))
        for (target in listOf(
            "http://cdn.test/video/R2b8fXYq67kz1DJ0/index.m3u8",
            "https://127.0.0.1/video/R2b8fXYq67kz1DJ0/index.m3u8",
            "https://cdn.test:8443/video/R2b8fXYq67kz1DJ0/index.m3u8",
            "https://cdn.test/live/fixture-user/synthetic-pass/R2b8fXYq67kz1DJ0.ts",
            "https://cdn.test/video/R2b8fXYq67kz1DJ0-synthetic-pass/index.m3u8",
            "https://synthetic-pass.cdn.test/video/R2b8fXYq67kz1DJ0/index.m3u8",
            "https://cdn.test/video/R2b8fXYq67kz1DJ0/index.m3u8?password=anything",
            "https://cdn.test/video/R2b8fXYq67kz1DJ0/index.m3u8?signature=token",
            "https://cdn.test/video/R2b8fXYq67kz1DJ0/synthetic%2Dpass.ts",
            "https://cdn.test/video/$encoded/index.m3u8",
            "https://cdn.test/video/short-index.m3u8",
        )) assertFalse(target, isOpaqueCdnUrl(target.toHttpUrl(), account))
        assertFalse(isOpaqueCdnUrl("https://cdn.test/video/fake/pass/R2b8fXYq67kz1DJ0.ts".toHttpUrl(),
            Account(account.portal, account.username, "fake/pass")))
        assertFalse(isPublicCdnAddress(InetAddress.getByName("127.0.0.1")))
        assertFalse(isPublicCdnAddress(InetAddress.getByName("100.64.0.1")))
        assertFalse(isPublicCdnAddress(InetAddress.getByName("fd00::1")))
        assertTrue(isPublicCdnAddress(InetAddress.getByName("8.8.8.8")))
    }

    @Test
    fun mediaClientFollowsLocalSameOriginButDoesNotFollowForeignCleartext() {
        val foreignHits = AtomicInteger()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    return when (val path = request.requestUrl?.encodedPath.orEmpty()) {
                        "/playlist.m3u8" -> MockResponse().setBody(Buffer().write(byteArrayOf(1, 2, 3)))
                        "/foreign.ts" -> { foreignHits.incrementAndGet(); MockResponse() }
                        else -> MockResponse().setResponseCode(302).setHeader("Location",
                            if (path.endsWith("/1.m3u8")) "/playlist.m3u8" else "http://localhost:${server.port}/foreign.ts")
                    }
                }
            }
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val account = Account(Portal.parse("http://127.0.0.1:${server.port}", true), "fixture", "canary")
            val client = XtreamClient()
            val channel = Channel("1", "Fixture", "", "m3u8")
            fun request(channel: Channel) = Request.Builder().url(client.stream(account, channel, emptySet())).build()
            client.mediaHttp.newCall(request(channel)).execute().use {
                assertEquals("/playlist.m3u8", it.request.url.encodedPath)
                assertArrayEquals(byteArrayOf(1, 2, 3), it.body!!.bytes())
            }
            val failure = assertThrows(IOException::class.java) {
                client.mediaHttp.newCall(request(channel.copy(id = "2"))).execute().close()
            }
            assertFalse(failure.toString().contains("canary"))
            assertEquals(0, foreignHits.get())
        }
    }
}
