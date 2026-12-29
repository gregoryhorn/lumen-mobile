package dev.gregory.lumenlive.xtream

import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.*
import org.junit.Test

class XtreamClientTest {
    @Test
    fun normalizesPortalWithoutPermittingOtherCleartextOrEmbeddedSecrets() {
        val portal = Portal.parse(" Example.test:8443/Base/player_api.php/// ")
        assertEquals("https://example.test:8443/Base", portal.url)
        assertEquals("example.test:8443", portal.displayHost)
        assertEquals("http://10.0.2.2:8080/demo", Portal.parse("http://10.0.2.2:8080/demo", true).url)
        assertThrows(XtreamFailure::class.java) { Portal.parse("http://127.0.0.1:8080") }
        for (raw in listOf("http://localhost", "http://127.1", "http://127.0.0.1.",
            "http://10.0.2.2.example.test", "http://[::1]", "https://@example.test",
            "https://fixture:canary@example.test", "https://example.test?password=canary",
            "https://example.test#canary", "https://example.test\\@elsewhere.test")) {
            val failure = assertThrows(raw, XtreamFailure::class.java) { Portal.parse(raw, true) }
            assertFalse(failure.toString().contains("canary"))
        }
    }

    @Test
    fun freshAuthLoadsGroupsOnlyThenLoadsTheSelectedGroupAndGuide() = withFixture { portal, seen ->
        val client = XtreamClient()
        val account = Account(portal, " Fixture /雪+", "fake?secret#% ")
        val catalog = runBlocking { client.connect(account) }
        assertEquals(listOf(Group("3", "Fixture group")), catalog.groups)
        assertEquals(listOf(null, "get_live_categories"), seen.map { it.queryParameter("action") })
        val channels = runBlocking { client.channels(account, catalog.groups.single(), catalog.hiddenGroupIds) }
        assertEquals(listOf("7", "8"), channels.map(Channel::id))
        assertEquals("Fixture first", channels.first().name)
        assertEquals("3", channels.last().groupId)
        assertEquals(setOf("ts", "m3u8"), catalog.allowedFormats)
        assertEquals(listOf(Program("Morning News", 1700000000, 1700003600, "Morning News")),
            runBlocking { client.guide(account, channels.first()) })
        assertEquals(listOf(null, "get_live_categories", "get_live_streams", "get_short_epg"),
            seen.map { it.queryParameter("action") })
        assertTrue(seen.all { it.encodedPath == "/api/player_api.php" })
        assertTrue(seen.all { it.queryParameter("username") == account.username })
        assertTrue(seen.all { it.queryParameter("password") == account.password })
        assertEquals(listOf(null, null, "3", null), seen.map { it.queryParameter("category_id") })
        assertEquals("7", seen.last().queryParameter("stream_id"))
        assertFalse(account.toString().contains(account.password))
    }

    @Test
    fun separatesEntitlementDenialHttpFailureBadPayloadAndEmptyCatalog() = withFixture { portal, seen ->
        val client = XtreamClient()
        fun rejected(username: String) = assertThrows(XtreamFailure::class.java) {
            runBlocking { client.connect(Account(portal, username, "fake-password")) }
        }
        val denied = rejected("denied")
        val http = rejected("http-error")
        val invalid = rejected("bad-data")
        assertEquals(403, http.status)
        assertNull(denied.status)
        assertNotEquals(denied.userMessage, http.userMessage)
        assertNotEquals(denied.userMessage, invalid.userMessage)
        assertEquals(listOf(null, null, null), seen.map { it.queryParameter("action") })
        assertEquals(denied.userMessage, rejected("expired").userMessage)
        assertEquals(denied.userMessage, rejected("disabled").userMessage)
        val empty = Account(portal, "empty", "fake-password")
        val catalog = runBlocking { client.connect(empty) }
        assertTrue(runBlocking { client.channels(empty, catalog.groups.single(), catalog.hiddenGroupIds) }.isEmpty())
        assertFalse(http.toString().contains("server-body-canary"))
        assertFalse(invalid.toString().contains("server-body-canary"))
    }

    @Test
    fun rejectsOversizedAndExcessivelyNestedResponsesBeforeDecoding() = withFixture { portal, seen ->
        val client = XtreamClient()
        fun rejected(username: String) = assertThrows(XtreamFailure::class.java) {
            runBlocking { client.connect(Account(portal, username, "fake-password")) }
        }
        assertEquals("The portal response is too large.", rejected("large-data").userMessage)
        assertEquals("The portal returned an invalid response.", rejected("deep-data").userMessage)
        assertEquals(listOf(null, null), seen.map { it.queryParameter("action") })
    }

    @Test
    fun importsLargeChannelCatalogWithoutKeepingUnusedMetadata() = withFixture { portal, _ ->
        val account = Account(portal, "big-lineup", "fake-password")
        val client = XtreamClient()
        val catalog = runBlocking { client.connect(account) }
        val channels = runBlocking { client.channels(account, catalog.groups.single(), catalog.hiddenGroupIds) }
        assertEquals(24_000, channels.size)
        assertEquals(Channel("1", "Channel 1", "3", ""), channels.first())
        assertEquals(Channel("24000", "Channel 24000", "3", ""), channels.last())
    }

    @Test
    fun liveFilteringMatchesPhonePrefixesAndKeepsUnlabelledNames() = withFixture { portal, _ ->
        val account = Account(portal, "mixed-lineup", "fake-password")
        val client = XtreamClient()
        val catalog = runBlocking { client.connect(account) }
        assertEquals(listOf("3"), catalog.groups.map(Group::id))
        val channels = runBlocking { client.channels(account, catalog.groups.single(), catalog.hiddenGroupIds) }
        assertEquals(listOf("GB-UHD| News", "Channel without a label", "CA: Weather"), channels.map(Channel::name))
    }

    @Test
    fun keepsExplicitAdultLabelsWithoutOpeningUnrelatedForeignCategoriesOrChannels() = withFixture { portal, seen ->
        val account = Account(portal, "label-fixture", "fake-password")
        val client = XtreamClient()
        val catalog = runBlocking { client.connect(account) }
        assertEquals(listOf("3", "5", "6"), catalog.groups.map(Group::id))
        val news = runBlocking { client.channels(account, catalog.groups[0], catalog.hiddenGroupIds) }
        assertEquals(listOf("1", "4"), news.map(Channel::id))
        client.languages = BrowseLanguages(other = true)
        val expanded = runBlocking { client.connect(account) }
        val adult = runBlocking { client.channels(account, expanded.groups.first { it.id == "4" }, expanded.hiddenGroupIds) }
        assertEquals(listOf("11"), adult.map(Channel::id))
        assertEquals(listOf("3", "4"), seen.filter { it.queryParameter("action") == "get_live_streams" }
            .map { it.queryParameter("category_id") })
    }

    @Test
    fun hidesExplicitLiveZeroCountsButNotInvalidOrUnspecifiedCounts() = withFixture { portal, seen ->
        val client = XtreamClient()
        val catalog = runBlocking { client.connect(Account(portal, "count-fixture", "fake-password")) }
        assertEquals(listOf("3", "6", "7", "8", "9", "10"), catalog.groups.map(Group::id))
        assertEquals(listOf(null, "get_live_categories"), seen.map { it.queryParameter("action") })
    }

    @Test
    fun foreignOnlyOrMalformedScopedResultsAreNotUsableEmptyLineups() = withFixture { portal, seen ->
        val client = XtreamClient()
        for (username in listOf("foreign-only", "malformed-lineup")) {
            val account = Account(portal, username, "fake-password")
            val catalog = runBlocking { client.connect(account) }
            assertThrows(XtreamFailure::class.java) {
                runBlocking { client.channels(account, catalog.groups.single(), catalog.hiddenGroupIds) }
            }
        }
        assertEquals(listOf("3", "3"), seen.filter { it.queryParameter("action") == "get_live_streams" }
            .map { it.queryParameter("category_id") })
    }

    @Test
    fun encodesLiveSegmentsAndUsesOnlyDeclaredFormats() {
        val client = XtreamClient()
        val account = Account(Portal.parse("https://provider.test/edge"), "Ab /+%", "P?#雪")
        val channel = Channel("7/8", "Fixture", "3", "m3u8")
        val stream = client.stream(account, channel, setOf("m3u8", "ts"))
        assertEquals(listOf("edge", "live", account.username, account.password, "7/8.m3u8"), stream.pathSegments)
        assertEquals("7/8.m3u8", client.stream(account, channel, setOf("m3u8")).pathSegments.last())
        assertEquals("7/8.m3u8", client.stream(account, channel, emptySet()).pathSegments.last())
        assertThrows(XtreamFailure::class.java) { client.stream(account, channel, setOf("mp4")) }
        assertThrows(XtreamFailure::class.java) { client.stream(account, channel.copy(extension = ""), emptySet()) }
    }

    @Test
    fun apiFollowsSameOriginButDoesNotContactForeignOrigin() = withFixture { portal, seen ->
        val client = XtreamClient()
        runBlocking { client.connect(Account(portal, "same-redirect", "fake-password")) }
        assertTrue(seen.any { it.encodedPath == "/auth" })
        val failure = assertThrows(XtreamFailure::class.java) {
            runBlocking { client.connect(Account(portal, "foreign-redirect", "fake-password")) }
        }
        assertEquals(302, failure.status)
        assertFalse(seen.any { it.encodedPath == "/foreign" })
    }

    private fun withFixture(test: (Portal, List<okhttp3.HttpUrl>) -> Unit) {
        val seen = CopyOnWriteArrayList<okhttp3.HttpUrl>()
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl ?: return MockResponse().setResponseCode(400)
                seen += url
                val action = url.queryParameter("action")
                val username = url.queryParameter("username")
                return when {
                    url.encodedPath == "/auth" -> reply(AUTH)
                    action == "get_live_categories" && username == "label-fixture" -> reply("""[
                        {"category_id":3,"category_name":"UK| News"},
                        {"category_id":4,"category_name":"FR| Adult"},
                        {"category_id":5,"category_name":"XXX: Fixture"},
                        {"category_id":6,"category_name":"18+ Fixture"},
                        {"category_id":7,"category_name":"|DE| Documentary"},
                        {"category_id":8,"category_name":"FR: Adultish"}]""")
                    action == "get_live_categories" && username == "count-fixture" -> reply("""[
                        {"category_id":3,"category_name":"UK| Unknown"},
                        {"category_id":4,"category_name":"UK| Empty","stream_count":0},
                        {"category_id":5,"category_name":"US: Empty too","streams_count":"0"},
                        {"category_id":6,"category_name":"UK| Negative","stream_count":-1},
                        {"category_id":7,"category_name":"UK| Positive","stream_count":3},
                        {"category_id":8,"category_name":"UK| Bad count","stream_count":false},
                        {"category_id":9,"category_name":"UK| Parent only","parent_id":0},
                        {"category_id":10,"category_name":"UK| Conflicting counts","stream_count":0,"num_streams":2}]""")
                    action == "get_live_categories" && username == "mixed-lineup" -> reply("""[{"category_id":3,"category_name":"UK| News"},{"category_id":4,"category_name":"FR| Nouvelles"}]""")
                    action == "get_live_categories" -> reply("""[{"category_id":3,"category_name":"Fixture group"}]""")
                    action == "get_live_streams" && username == "label-fixture" && url.queryParameter("category_id") == "4" -> reply("""[
                        {"stream_id":11,"category_id":4,"name":"DE: Synthetic fixture"},
                        {"stream_id":12,"category_id":7,"name":"XXX: Wrong group"}]""")
                    action == "get_live_streams" && url.queryParameter("category_id") != "3" -> reply("{}", 400)
                    action == "get_live_streams" && username == "label-fixture" -> reply("""[
                        {"stream_id":1,"category_id":3,"name":"UK| Synthetic news"},
                        {"stream_id":2,"category_id":3,"name":"DE: [18+] Synthetic fixture"},
                        {"stream_id":3,"category_id":3,"name":"DE: Synthetic news"},
                        {"stream_id":4,"category_id":3,"name":"XXX| Synthetic fixture"},
                        {"stream_id":5,"category_id":3,"name":"DE: Young Adult Stories"},
                        {"stream_id":6,"category_id":7,"name":"Adult: Wrong group"}]""")
                    action == "get_live_streams" && username == "foreign-only" ->
                        reply("""[{"stream_id":1,"category_id":4,"name":"Not the requested group"}]""")
                    action == "get_live_streams" && username == "malformed-lineup" ->
                        reply("""[{"stream_id":1,"category_id":{},"name":"DE: Unproven category"}]""")
                    action == "get_live_streams" && username == "big-lineup" -> MockResponse().setChunkedBody(largeLineup(), 32768)
                    action == "get_live_streams" && username == "mixed-lineup" -> reply("""[
                        {"stream_id":1,"category_id":3,"name":"GB-UHD| News"},
                        {"stream_id":2,"category_id":3,"name":"DE: News"},
                        {"stream_id":3,"category_id":4,"name":"No label, but a hidden group"},
                        {"stream_id":4,"name":"Channel without a label"},
                        {"stream_id":5,"category_id":3,"name":"CA: Weather"}]""")
                    action == "get_live_streams" -> reply(if (username == "empty") "[]" else STREAMS)
                    action == "get_short_epg" -> reply(EPG)
                    username == "http-error" -> reply("server-body-canary", 403)
                    username == "bad-data" -> reply("""{"notice":"server-body-canary"""")
                    username == "large-data" -> reply("x".repeat(130 * 1024))
                    username == "deep-data" -> reply(
                        """{"extras":""" + "[".repeat(1000) + "0" + "]".repeat(1000) +
                            """, "user_info":{"auth":1,"status":"Active"}}""",
                    )
                    username == "denied" -> reply("""{"user_info":{"auth":0,"status":"Active"}}""")
                    username == "disabled" -> reply("""{"user_info":{"auth":1,"status":"Disabled"}}""")
                    username == "expired" -> reply("""{"user_info":{"auth":1,"status":"Active","exp_date":"1700000000"}}""")
                    username == "same-redirect" -> redirect("/auth")
                    username == "foreign-redirect" -> redirect("http://localhost:${server.port}/foreign")
                    else -> reply(AUTH)
                }
                }
            }
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            test(Portal.parse("http://127.0.0.1:${server.port}/api", true), seen)
        }
    }

    private fun largeLineup() = okio.Buffer().apply {
        val metadata = "x".repeat(820)
        writeUtf8("[")
        for (row in 1..24_000) {
            if (row > 1) writeUtf8(",")
            writeUtf8("""{"stream_id":$row,"name":"Channel $row","category_id":3,"extras":{"ignored":"$metadata"}}""")
        }
        writeUtf8("]")
        check(size > 16L * 1024 * 1024)
    }

    private fun reply(body: String, status: Int = 200) =
        MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(body)

    private fun redirect(location: String) = MockResponse().setResponseCode(302).setHeader("Location", location)

    companion object {
        private const val AUTH = """{"user_info":{"auth":"1","status":"Active","exp_date":null,"allowed_output_formats":["ts","m3u8"]},"server_info":{"url":"other.test"}}"""
        private const val STREAMS = """[{"stream_id":7,"name":"Fixture first","category_id":"3"},{"stream_id":"7","name":"Duplicate"},{"stream_id":"8","name":"Fixture second","category_id":3,"container_extension":"m3u8"}]"""
        private const val EPG = """{"epg_listings":[{"title":"TW9ybmluZyBOZXdz","description":"TW9ybmluZyBOZXdz","start_timestamp":"1700000000","stop_timestamp":1700003600},{"title":"Bad interval","start_timestamp":1700003600,"stop_timestamp":1700000000},{"title":"No end","start_timestamp":"1700000000"}]}"""
    }
}
