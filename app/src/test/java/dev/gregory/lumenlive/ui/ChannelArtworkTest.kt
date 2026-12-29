package dev.gregory.lumenlive.ui

import dev.gregory.lumenlive.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChannelArtworkTest {
    @Test fun sportsFeedTags() {
        for (name in listOf("V SPORT", "V SPORT+"))
            assertEquals(R.drawable.channel_viaplay, channelArtwork("4K: $name ᵁᴴᴰ ³⁸⁴⁰ᴾ"))
        for (name in listOf("ELEVEN ᴾᴸ", "ELEVEN SPORTS ᴾᴸ", "ELEVEN SPORTS 1"))
            assertEquals(R.drawable.channel_eleven, channelArtwork("4K: $name ᵁᴴᴰ ³⁸⁴⁰ᴾ"))
        assertEquals(R.drawable.channel_sport5, channelArtwork("4K: YES SPORT 5 ᵁᴴᴰ ³⁸⁴⁰ᴾ"))
        assertNull(channelArtwork("ELEVEN NEWS"))
    }

    @Test fun newsMarksSurviveFeedTags() {
        for (name in listOf("GB News", "UK: GB NEWS HD", "4K|GB-NEWS+1", "UK| GB| GB NEWS RAW", "GB NEWS_HD", "GBNEWS"))
            assertEquals(name, R.drawable.channel_gb_news, channelArtwork(name))
        for (name in listOf("DW News", "UK: DW NEWS HD", "DEUTSCHE WELLE"))
            assertEquals(name, R.drawable.channel_dw_news, channelArtwork(name))
        for (name in listOf("Euronews", "UK: EURONEWS ENGLISH HD", "EURO NEWS"))
            assertEquals(name, R.drawable.channel_euronews, channelArtwork(name))
    }

    @Test fun feedTagAndBrandBoundariesStayDistinct() {
        assertEquals(R.drawable.channel_bbc_news, channelArtwork("GB: BBC NEWS RAW"))
        assertEquals(R.drawable.channel_usa, channelArtwork("UK: USA NETWORK HD"))
        assertNull(channelArtwork("GB: NEWS"))
        assertNull(channelArtwork("GB NEWSROOM"))
        assertNull(channelArtwork("UNKNOWN NEWS"))
    }
}
