package dev.gregory.lumenlive.guide

import dev.gregory.lumenlive.xtream.Account
import dev.gregory.lumenlive.xtream.Channel
import dev.gregory.lumenlive.xtream.Group
import dev.gregory.lumenlive.xtream.Portal
import dev.gregory.lumenlive.xtream.Program
import dev.gregory.lumenlive.xtream.XtreamFailure
import dev.gregory.lumenlive.xtream.XtreamPayload
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LiveGuideCacheTest {
    @get:Rule val temp = TemporaryFolder()
    private val account = Account(Portal.parse("https://portal.test"), "fixture", "synthetic")
    private val group = Group("30", "News")
    private val station = Channel("41", "Example News", group.id, "ts")
    private val time = 1_750_000_000L
    private val programs = listOf(Program("Morning Bulletin", time - 30, time + 300, "Headlines"))

    @Test fun reopensRecentSchedulesWithOriginalFreshnessAndExpiresOldEntries() = runBlocking {
        var now = time
        LiveGuideCache(temp.root, { now }).record(account, group, station, time, programs)

        val reopened = LiveGuideCache(temp.root, { now })
        val entry = checkNotNull(reopened.read(account, group, station))
        assertEquals(LiveGuideCache.Entry(time, programs), entry)
        assertTrue(guideIsFresh(entry.programs, entry.fetchedAt, time + 179))
        assertFalse(guideIsFresh(entry.programs, entry.fetchedAt, time + 180))
        assertTrue(guideIsFresh(emptyList(), time, time + 59))
        assertFalse(guideIsFresh(emptyList(), time, time + 60))
        now = time + 181
        assertEquals(entry, reopened.read(account, group, station))

        reopened.record(account, group, station, now, emptyList())
        assertNull(LiveGuideCache(temp.root, { now }).read(account, group, station))
        reopened.record(account, group, station, time, programs)
        now = time + 12 * 60 * 60
        assertNull(reopened.read(account, group, station))
    }

    @Test fun onlyAnExplicitEmptyArrayCanEraseASavedSchedule() = runBlocking {
        val disk = LiveGuideCache(temp.root, { time })
        disk.record(account, group, station, time, programs)
        for (invalid in listOf(
            "{}", """{"epg_listings":null}""", """{"epg_listings":{}}""",
            """{"epg_listings":[null,{}, {"title":"Invalid interval","start_timestamp":3,"stop_timestamp":2}]}""",
        )) {
            val result = runCatching { disk.record(account, group, station, time, XtreamPayload.guide(invalid)) }
            assertEquals(invalid, programs, LiveGuideCache(temp.root, { time }).read(account, group, station)?.programs)
            assertTrue(invalid, result.exceptionOrNull() is XtreamFailure)
        }
        disk.record(account, group, station, time, XtreamPayload.guide("""{"epg_listings":[]}"""))
        assertNull(LiveGuideCache(temp.root, { time }).read(account, group, station))
    }

    @Test fun validListingsInAMixedResponseStillReplaceTheOldSchedule() = runBlocking {
        val disk = LiveGuideCache(temp.root, { time })
        disk.record(account, group, station, time, programs)
        val body = """{"epg_listings":[{}, {"title":"Local forecast","start_timestamp":$time,"stop_timestamp":${time + 300}}]}"""
        disk.record(account, group, station, time, XtreamPayload.guide(body))
        assertEquals(listOf(Program("Local forecast", time, time + 300)),
            LiveGuideCache(temp.root, { time }).read(account, group, station)?.programs)
    }

    @Test fun isolatesAccountsAndRejectsPrivateOrUnverifiedRowsOnBothPaths() = runBlocking {
        val disk = LiveGuideCache(temp.root, { time })
        disk.record(account, group, station, time, programs)
        val otherUser = Account(account.portal, "other", "synthetic")
        val otherPortal = Account(Portal.parse("https://other.test"), account.username, "synthetic")
        assertNull(disk.read(otherUser, group, station))
        assertNull(disk.read(otherPortal, group, station))
        assertNull(disk.read(account, group.copy(name = "For Adults"), station))
        assertNull(disk.read(account, group, station.copy(name = "Station 18+")))
        assertNull(disk.read(account, null, station))

        val privateStation = station.copy(id = "42")
        disk.record(account, group.copy(name = "For Adults"), privateStation, time, programs)
        disk.record(account, group, privateStation.copy(name = "Station 18+"), time, programs)
        disk.record(account, group.copy(id = "99"), privateStation, time, programs)
        disk.record(account, null, privateStation, time, programs)
        assertNull(disk.read(account, group, privateStation))
        assertEquals(programs, disk.read(account, group, station)?.programs)
    }

    @Test fun boundsEntriesAndTreatsCorruptionAndClearAsCacheMisses() = runBlocking {
        val disk = LiveGuideCache(temp.root, { time }, maxEntries = 2)
        for (id in listOf("1", "2", "3")) disk.record(account, group, station.copy(id = id), time, programs)
        val files = temp.root.walkTopDown().filter { it.extension == "epg" }.toList()
        assertEquals(2, files.size)
        val recent = station.copy(id = "3")
        assertNotNull(disk.read(account, group, recent))
        files.forEach { it.writeBytes(byteArrayOf(1, 2, 3)) }
        assertNull(disk.read(account, group, recent))
        disk.clear()
        assertFalse(temp.root.walkTopDown().any { it.isFile })
    }
}
