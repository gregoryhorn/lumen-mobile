package dev.gregory.lumenlive

import dev.gregory.lumenlive.guide.ChannelIndex
import dev.gregory.lumenlive.guide.LiveGenre.*
import dev.gregory.lumenlive.guide.withGenres
import dev.gregory.lumenlive.xtream.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LiveGenresTest {
    private suspend fun rows(vararg names: String) = ChannelIndex.build(names.mapIndexed { i, name ->
        Channel(i.toString(), name, "uk", "ts")
    })

    @Test fun anySelectedTagWithinSearchKeepsOrderAndUniqueRows() = runBlocking {
        val all = rows("Sky SPORTS 1", "Sky News & Sport", "Sky Music", "CNN", "Sky News", "Sky Transport")
        val hits = all.search("sky").withGenres("UK", setOf(News, Sports))
        assertEquals(listOf("0", "1", "4"), hits.channels.map { it.id })
        assertEquals("4", hits.adjacent("1", 1)?.id)
        assertSame(all, all.withGenres("UK", emptySet()))
        assertTrue(all.withGenres("UK", setOf(Kids)).channels.isEmpty())
    }

    @Test fun networkNamesAndFallbackGroup() = runBlocking {
        val all = rows("CNN", "ESPN2", "Local One", "National Geographic", "Cartoon Network", "MTV")
        for ((position, genre) in listOf(News, Sports, Movies, Documentary, Kids, Music).withIndex()) {
            assertEquals(listOf(position.toString()), all.withGenres("UK | Cinema", setOf(genre)).channels.map { it.id })
        }
    }
}
