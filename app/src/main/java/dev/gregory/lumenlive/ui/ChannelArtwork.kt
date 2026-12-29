package dev.gregory.lumenlive.ui

import dev.gregory.lumenlive.R
import java.text.Normalizer

// GB is usually a feed tag, but keep GB NEWS together as a broadcaster name.
private val feedTags = Regex(
    """^(?:(?:UK|GB(?![ _-]+NEWS(?![A-Z0-9]))|USA?|CA|IE|AU|NZ|ENG?|CAN|AUS|NZL|IRE|CS|RX|MC|WT|HR|MA|RAW|[48]K|[FU]?HD)(?:[ _|:-]+(?!NETWORK\b)))+"""
)
private val separators = Regex("[^A-Z0-9+]+")
private val primeFeed = Regex("PRIME(?:[0-9]+| (?:[0-9]+|[FU]?HD|RAW|4K|LIVE|SPORTS?)(?: .*)?)?")

// Longest leading brand wins. A region, time shift or quality after it stays in the visible label.
internal fun channelArtwork(name: String): Int? {
    val clean = Normalizer.normalize(name, Normalizer.Form.NFKC).uppercase().trimStart(' ', '|', ':').replaceFirst(feedTags, "")
        .replace(separators, " ").trim().replace(" +", "+")
    if (primeFeed.matches(clean)) return R.drawable.channel_prime
    var prefix = clean.substringBefore("+1").trimEnd().split(' ', limit = 5).take(4).joinToString(" ")
    while (prefix.isNotEmpty()) {
        brands[prefix]?.let { return it }
        prefix = prefix.substringBeforeLast(' ', "")
    }
    return null
}

private val brands = buildMap {
    fun brand(id: Int, vararg names: String) = names.forEach { put(it, id) }
    brand(R.drawable.channel_viaplay, "VIAPLAY", "V SPORT", "V SPORT+", "VSPORT", "VSPORT+")
    brand(R.drawable.channel_eleven, "ELEVEN PL", "ELEVEN SPORTS", "ELEVEN SPORT")
    brand(R.drawable.channel_sport5, "YES SPORT 5", "YES SPORT5", "SPORT5 IL")
    brand(R.drawable.channel_abc, "ABC")
    brand(R.drawable.channel_amc, "AMC")
    brand(R.drawable.channel_apple_tv, "APPLE TV", "APPLE TV+", "APPLE TV PLUS")
    brand(R.drawable.channel_bbc, "BBC")
    brand(R.drawable.channel_bbc_alba, "BBC ALBA")
    brand(R.drawable.channel_bbc_america, "BBC AMERICA")
    brand(R.drawable.channel_bbc_earth, "BBC EARTH")
    brand(R.drawable.channel_bbc_first, "BBC FIRST")
    brand(R.drawable.channel_bbc_four, "BBC FOUR", "BBC 4", "BBC4", "BBCFOUR")
    brand(R.drawable.channel_bbc_lifestyle, "BBC LIFESTYLE")
    brand(R.drawable.channel_bbc_news, "BBC NEWS", "BBC WORLD NEWS", "BBCNEWS")
    brand(R.drawable.channel_bbc_one, "BBC ONE", "BBC 1", "BBC1", "BBCONE")
    brand(R.drawable.channel_bbc_parliament, "BBC PARLIAMENT")
    brand(R.drawable.channel_bbc_scotland, "BBC SCOTLAND")
    brand(R.drawable.channel_bbc_three, "BBC THREE", "BBC 3", "BBC3", "BBCTHREE")
    brand(R.drawable.channel_bbc_two, "BBC TWO", "BBC 2", "BBC2", "BBCTWO")
    brand(R.drawable.channel_bein, "BEIN SPORTS", "BEIN SPORT", "BEIN 4K")
    brand(R.drawable.channel_bloomberg, "BLOOMBERG")
    brand(R.drawable.channel_cartoon_network, "CARTOON NETWORK")
    brand(R.drawable.channel_cbbc, "CBBC", "BBC CBBC")
    brand(R.drawable.channel_cbeebies, "CBEEBIES", "BBC CBEEBIES")
    brand(R.drawable.channel_cbs, "CBS")
    brand(R.drawable.channel_channel4, "CHANNEL 4", "CHANNEL4", "CH4")
    brand(R.drawable.channel_cnbc, "CNBC")
    brand(R.drawable.channel_cnn, "CNN")
    brand(R.drawable.channel_comedy_central, "COMEDY CENTRAL")
    brand(R.drawable.channel_dazn, "DAZN")
    brand(R.drawable.channel_discovery, "DISCOVERY")
    brand(R.drawable.channel_disney, "DISNEY")
    brand(R.drawable.channel_disney_channel, "DISNEY CHANNEL", "DISNEYCHANNEL")
    brand(R.drawable.channel_disney_jr, "DISNEY JR", "DISNEY JUNIOR")
    brand(R.drawable.channel_disney_plus, "DISNEY+", "DISNEY PLUS")
    brand(R.drawable.channel_disney_xd, "DISNEY XD", "DISNEYXD")
    brand(R.drawable.channel_dw_news, "DW NEWS", "DEUTSCHE WELLE")
    brand(R.drawable.channel_espn, "ESPN")
    brand(R.drawable.channel_espn2, "ESPN2", "ESPN 2")
    brand(R.drawable.channel_euronews, "EURONEWS", "EURO NEWS")
    brand(R.drawable.channel_film4, "FILM4", "FILM 4")
    brand(R.drawable.channel_five, "CHANNEL 5", "CHANNEL5", "CH5", "5")
    brand(R.drawable.channel_fox, "FOX")
    brand(R.drawable.channel_fox_news, "FOX NEWS")
    brand(R.drawable.channel_fs1, "FS1", "FOX SPORTS 1")
    brand(R.drawable.channel_fx, "FX")
    brand(R.drawable.channel_gb_news, "GB NEWS", "GBNEWS")
    brand(R.drawable.channel_hbo, "HBO")
    brand(R.drawable.channel_hbo_max, "HBO MAX")
    brand(R.drawable.channel_hulu, "HULU")
    brand(R.drawable.channel_itv, "ITV")
    brand(R.drawable.channel_itv1, "ITV1", "ITV 1", "ITV ONE")
    brand(R.drawable.channel_itv2, "ITV2", "ITV 2", "ITV TWO")
    brand(R.drawable.channel_itv3, "ITV3", "ITV 3", "ITV THREE")
    brand(R.drawable.channel_itv4, "ITV4", "ITV 4", "ITV FOUR")
    brand(R.drawable.channel_ms_now, "MS NOW", "MSNOW")
    brand(R.drawable.channel_mtv, "MTV")
    brand(R.drawable.channel_nat_geo, "NAT GEO", "NATGEO", "NATIONAL GEOGRAPHIC")
    brand(R.drawable.channel_nbc, "NBC")
    brand(R.drawable.channel_netflix, "NETFLIX")
    brand(R.drawable.channel_nick, "NICK", "NICKELODEON")
    brand(R.drawable.channel_now_sports, "NOW SPORTS")
    brand(R.drawable.channel_paramount_plus, "PARAMOUNT+", "PARAMOUNT PLUS")
    brand(R.drawable.channel_peacock, "PEACOCK")
    brand(R.drawable.channel_prime, "AMAZON PRIME", "PRIME VIDEO", "PRIMEVIDEO", "AMAZON PRIME VIDEO")
    brand(R.drawable.channel_showtime, "SHOWTIME")
    brand(R.drawable.channel_sky_atlantic, "SKY ATLANTIC")
    brand(R.drawable.channel_sky_cinema, "SKY CINEMA")
    brand(R.drawable.channel_sky_f1, "SKY SPORTS F1", "SKY SPORT F1", "SKY SPORTS FORMULA 1")
    brand(R.drawable.channel_sky_news, "SKY NEWS")
    brand(R.drawable.channel_sky_sport, "SKY SPORT")
    brand(R.drawable.channel_sky_sports, "SKY SPORTS")
    brand(R.drawable.channel_sky_sports_news, "SKY SPORTS NEWS")
    brand(R.drawable.channel_tnt, "TNT")
    brand(R.drawable.channel_tnt_sports, "TNT SPORTS", "TNT SPORT")
    brand(R.drawable.channel_usa, "USA NETWORK")
    brand(R.drawable.channel_ziggo_sport, "ZIGGO SPORT")
}
