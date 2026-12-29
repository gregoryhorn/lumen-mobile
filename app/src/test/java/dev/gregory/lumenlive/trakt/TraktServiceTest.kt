package dev.gregory.lumenlive.trakt

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.util.concurrent.TimeUnit

class TraktServiceTest {
    @get:Rule val service = MockWebServer()
    private val storage = object : TraktStorage {
        var tokens: Tokens? = null
        override var syncEnabled = false
        override fun exists() = tokens != null
        override fun read() = tokens
        override fun write(tokens: Tokens) { this.tokens = tokens }
        override fun clear() { tokens = null }
    }
    private val now = 1_800_000_000L
    private var elapsed = 0L
    private val waits = mutableListOf<Long>()
    private val transport = TraktHttp("fixture-client") { chain ->
        val request = chain.request()
        val url = request.url
        assertEquals("https", url.scheme)
        assertEquals(if (url.encodedPath.startsWith("/oauth/")) "auth.trakt.tv" else "api.trakt.tv", url.host)
        val local = service.url("/")
        chain.proceed(request.newBuilder().url(url.newBuilder().scheme(local.scheme)
            .host(local.host).port(local.port).build()).build())
    }

    private fun client(wait: suspend (Long) -> Unit = { waits += it; elapsed += it }) = Trakt(
        storage, transport, TraktTiming({ Instant.ofEpochSecond(now) }, { elapsed }, wait), Dispatchers.Unconfined,
    )

    private fun reply(status: Int, json: String = "") {
        service.enqueue(MockResponse().setResponseCode(status).setBody(json))
    }

    private fun codes(lifetime: Long = 20) = reply(200,
        """{"device_code":"fixture-device","user_code":"ABCD","verification_url":"https://auth.trakt.tv/activate","expires_in":$lifetime,"interval":2}""")

    private fun tokens(suffix: Int) = reply(200,
        """{"access_token":"fixture-access-$suffix","refresh_token":"fixture-refresh-$suffix","expires_in":3600,"created_at":$now,"token_type":"bearer","scope":"public"}""")

    private fun take(method: String, path: String, bearer: Int? = null): RecordedRequest {
        val request = requireNotNull(service.takeRequest(1, TimeUnit.SECONDS)) { "Missing $method $path" }
        assertEquals(method, request.method)
        assertEquals(path, request.path)
        assertEquals(bearer?.let { "Bearer fixture-access-$it" }, request.getHeader("Authorization"))
        assertEquals(bearer?.let { "2" }, request.getHeader("trakt-api-version"))
        assertEquals(bearer?.let { "fixture-client" }, request.getHeader("trakt-api-key"))
        if (method == "POST") assertEquals("application/json", request.getHeader("Content-Type"))
        return request
    }

    private fun RecordedRequest.json() = JSONObject(body.readUtf8())

    @Test fun approvalAfterPendingAndSlowDownSavesPairingWithSyncOff() = runBlocking {
        storage.syncEnabled = true
        codes()
        reply(400)
        reply(429)
        tokens(1)
        val trakt = client()
        val result = trakt.connect { url, code ->
            assertEquals("https://auth.trakt.tv/activate", url)
            assertEquals("ABCD", code)
            assertFalse(trakt.isLinked())
            assertEquals(1, service.requestCount)
        }
        assertTrue(result.linked)
        assertNull(result.error)
        assertTrue(client().isLinked())
        assertEquals("fixture-refresh-1", storage.read()?.refresh)
        assertFalse(trakt.syncEnabled)
        assertEquals(listOf(2000L, 2000L, 7000L), waits)
        assertEquals(setOf("client_id"), take("POST", "/oauth/device/code").json().keys().asSequence().toSet())
        repeat(3) {
            val wire = take("POST", "/oauth/device/token").json()
            assertEquals(setOf("client_id", "code"), wire.keys().asSequence().toSet())
            assertEquals("fixture-client", wire.getString("client_id"))
            assertEquals("fixture-device", wire.getString("code"))
        }
        assertEquals(4, service.requestCount)
    }

    @Test fun denialAndExpiryDoNotSavePairing() = runBlocking {
        codes()
        reply(418)
        val denied = client().connect { _, _ -> }
        assertEquals("Trakt access denied. Connect again to retry.", denied.error)
        assertFalse(denied.linked)
        codes(lifetime = 1)
        val expired = client().connect { _, _ -> }
        assertEquals("Code expired. Connect again.", expired.error)
        assertFalse(expired.linked)
        assertFalse(storage.exists())
        assertEquals(3, service.requestCount)
    }

    @Test fun cancelledPromptDoesNotPollOrSave() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        codes()
        val pairing = launch { client { waiting.complete(Unit); awaitCancellation() }.connect { _, _ -> } }
        kotlinx.coroutines.withTimeout(5_000) { waiting.await() }
        pairing.cancelAndJoin()
        assertFalse(storage.exists())
        assertEquals(1, service.requestCount)
    }

    @Test fun refreshBeforeExpiryAndAfterUnauthorizedUsesRotatedGrant() = runBlocking {
        storage.write(Tokens("fixture-access-1", "fixture-refresh-1", now + 60))
        tokens(2)
        reply(200, "[]")
        reply(401)
        tokens(3)
        reply(200, "[]")
        val path = "sync/watchlist/movies"
        assertEquals("[]", client().authenticated(path))
        assertEquals("[]", client().authenticated(path))
        fun renewal(suffix: Int) {
            val body = take("POST", "/oauth/token").json()
            assertEquals(setOf("client_id", "refresh_token", "grant_type", "redirect_uri"), body.keys().asSequence().toSet())
            assertEquals("fixture-client", body.getString("client_id"))
            assertEquals("fixture-refresh-$suffix", body.getString("refresh_token"))
            assertEquals("refresh_token", body.getString("grant_type"))
            assertEquals("dev.gregory.lumenlive://oauth/trakt", body.getString("redirect_uri"))
        }
        renewal(1)
        take("GET", "/$path", 2)
        take("GET", "/$path", 2)
        renewal(2)
        take("GET", "/$path", 3)
        assertEquals("fixture-refresh-3", storage.read()?.refresh)
        assertEquals(5, service.requestCount)
    }

    @Test fun failedRefreshCannotReplayTheGrant() = runBlocking {
        storage.write(Tokens("fixture-access-1", "fixture-refresh-1", now))
        storage.syncEnabled = true
        reply(400)
        val first = client().read(Feed.Watchlist)
        assertEquals("Trakt could not renew access. Connect again.", first.error)
        assertFalse(first.linked)
        assertFalse(storage.syncEnabled)
        assertFalse(client().read(Feed.Watchlist).linked)
        assertEquals(1, service.requestCount)
    }

    @Test fun queuedWriteWithSyncOffDoesNotRenew() = runBlocking {
        storage.write(Tokens("fixture-access-1", "fixture-refresh-1", now))
        reply(400)
        val failure = runCatching { client().authenticated("scrobble/pause", JSONObject()) }.exceptionOrNull() as Failure
        assertEquals("Playback sync is off.", failure.reason)
        assertEquals(0, service.requestCount)
        assertEquals("fixture-refresh-1", storage.read()?.refresh)
    }

    @Test fun optInSendsOnlyMatchedProgressAndDoesNotRetryAnAmbiguousWrite() = runBlocking {
        storage.write(Tokens("fixture-access-1", "fixture-refresh-1", now + 3600))
        val trakt = client()
        val playback = PlaybackSync({ trakt.syncEnabled }, trakt::authenticated)
        val title = SyncTitle("Fixture Film", 2020, ordinary = true)
        assertNull(playback.match(title))
        assertEquals(0, service.requestCount)
        trakt.syncEnabled = true
        reply(200, """[{"type":"movie","movie":{"title":"Fixture Film","year":2020,"ids":{"trakt":42}}}]""")
        reply(200, """[{"movie":{"ids":{"trakt":42}},"progress":31.5}]""")
        reply(201, "{}")
        service.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        val item = requireNotNull(playback.match(title))
        assertEquals(31.5, playback.progress(item)!!, 0.0)
        playback.pause(item, 45.0)
        assertTrue(runCatching { playback.finish(item) }.exceptionOrNull() is java.io.IOException)
        trakt.syncEnabled = false
        playback.finish(item)
        take("GET", "/search/movie?query=Fixture+Film&fields=title&years=2020&limit=100", 1)
        take("GET", "/sync/playback/movies?page=1&limit=100", 1)
        for ((action, progress) in listOf("pause" to 45.0, "stop" to 100.0)) {
            val body = take("POST", "/scrobble/$action", 1).json()
            assertEquals(setOf("movie", "progress"), body.keys().asSequence().toSet())
            assertEquals(42, body.getJSONObject("movie").getJSONObject("ids").getInt("trakt"))
            assertEquals(progress, body.getDouble("progress"), 0.0)
        }
        assertEquals(4, service.requestCount)
        assertTrue(trakt.isLinked())
    }
}
