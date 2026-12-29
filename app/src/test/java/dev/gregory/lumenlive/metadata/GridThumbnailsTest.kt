package dev.gregory.lumenlive.metadata

import dev.gregory.lumenlive.xtream.Account
import dev.gregory.lumenlive.xtream.DemandKind.Movies
import dev.gregory.lumenlive.xtream.Portal
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GridThumbnailsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun compactGridReopensWithoutReplacingTheOriginal() = runBlocking {
        val portal = Portal.parse("https://fictional.invalid")
        val account = Account(portal, "one", "fixture")
        val other = Account(portal, "two", "fixture")
        val cache = TitleMetadataCache(folder.root)
        val original = ByteArray(512) { 1 }
        val copy = byteArrayOf(3, 4)
        val slot = checkNotNull(cache.writeGridPoster(account, Movies, "1", original, 244))
        cache.saveThumbnail(slot, slot.header + copy)
        val reopened = TitleMetadataCache(folder.root)
        val hit = checkNotNull(reopened.gridArtwork(account, Movies, "1", 244))
        assertTrue(hit.compact)
        assertArrayEquals(copy, hit.bytes)
        assertArrayEquals(original, reopened.readPoster(account, Movies, "1"))
        assertArrayEquals(original, reopened.gridArtwork(account, Movies, "1", 488)?.bytes)
        reopened.writePoster(other, Movies, "1", original)
        assertFalse(checkNotNull(reopened.gridArtwork(other, Movies, "1", 244)).compact)
        cache.saveThumbnail(slot, ByteArray(slot.header.size) + copy)
        assertArrayEquals(original, reopened.gridArtwork(account, Movies, "1", 244)?.bytes)
        reopened.clear()
        assertFalse(slot.file.exists())
    }
}
