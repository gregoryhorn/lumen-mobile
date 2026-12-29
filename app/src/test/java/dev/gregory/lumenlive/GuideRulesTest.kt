package dev.gregory.lumenlive

import dev.gregory.lumenlive.guide.*
import dev.gregory.lumenlive.xtream.Channel
import dev.gregory.lumenlive.xtream.Group
import dev.gregory.lumenlive.xtream.Program
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GuideRulesTest {
    @Test fun `the end instant belongs to the following programme`() {
        val early = Program("Early", 20, 40)
        val later = Program("Later", 40, 80)
        for (instant in listOf(20L, 21L, 39L)) assertTrue(early.isOn(instant))
        assertFalse(early.isOn(19))
        assertFalse(early.isOn(40))
        assertEquals("show:101:40", entryKey("101", listOf(early, later), 40))
    }

    @Test fun `a gap prefers the next programme without inventing a focus target`() {
        val data = listOf(Program("A", 20, 40), Program("B", 50, 80))
        assertEquals("show:101:50", entryKey("101", data, 42))
        assertEquals("channel:101", entryKey("101", data, 81))
        assertEquals("channel:101", entryKey("101", emptyList(), 22))
        assertEquals("101", channelFromKey("show:101:40"))
        assertNull(channelFromKey("Groups"))
    }

    @Test fun `focus keys preserve colons in channel ids`() {
        val id = "east:news:42"
        assertEquals(id, channelFromKey(channelKey(id)))
        assertEquals(id, channelFromKey(programmeKey(id, 420)))
        assertNull(channelFromKey("show:missing-time"))
    }

    @Test fun `All uses provider order and zapping stops at the ends`() = runBlocking {
        val first = Channel("80", "World News", "1", "ts")
        val second = Channel("3:west", "Late News", "2", "ts")
        val channels = listOf(first, second)
        val all = ChannelIndex.build(channels)
        assertSame(channels, all.channels)
        assertSame(all, all.search(""))
        assertEquals(1, all.positionOf(second.id))
        assertSame(second, all.adjacent(first.id, 1))
        assertSame(first, all.adjacent(second.id, -1))
        assertNull(all.adjacent(first.id, -1))
        assertNull(all.adjacent(second.id, 1))
        assertNull(all.adjacent("missing", 1))
    }

    @Test fun `search matches names only inside the loaded group and keeps row order`() = runBlocking {
        val first = Channel("80", "World News", "1", "ts")
        val second = Channel("53", "Sports", "1", "ts")
        val third = Channel("3:west", "Late News", "1", "ts")
        val otherGroup = Channel("90", "News Headlines", "2", "ts")
        val group = ChannelIndex.build(listOf(first, second, third))
        val search = group.search("nEwS")
        assertEquals(listOf(first, third), search.channels)
        assertNull(search.positionOf(otherGroup.id))
        assertEquals(1, search.positionOf(third.id))
        assertSame(third, search.channel(third.id))
        assertSame(third, search.adjacent(first.id, 1))
        assertTrue(group.search("missing").channels.isEmpty())
    }

    @Test fun `startup restores an available category or chooses the first available English category`() {
        val first = Group("sports", "UK Sports")
        val saved = Group("news", "UK News")
        assertSame(saved, initialGroup(listOf(first, saved), saved.id))
        assertSame(first, initialGroup(listOf(first, saved), null))
        assertSame(first, initialGroup(listOf(first, saved), "removed"))
        assertNull(initialGroup(emptyList(), saved.id))
    }

    @Test fun `window keeps only intersecting programmes`() {
        val from = 2000L
        val before = Program("Ended", 1900, from)
        val overlap = Program("Overlaps", 1920, from + 30)
        val thirdHour = Program("Later", from + 9000, from + 12000)
        val after = Program("After", from + 10800, from + 12000)
        assertEquals(listOf(overlap, thirdHour), listOf(before, overlap, thirdHour, after).within(from))
    }
}
