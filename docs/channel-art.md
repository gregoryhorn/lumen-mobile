# Channel artwork

`ChannelBadge(station.name, loadMarks)` reserves 118 × 40 Lumen units. It shows a network mark or a neutral LIVE label. The narrower Guide uses the same marks and gives unmatched stations the full name column. Neither needs network access or a portal icon URL.

`ChannelArtwork.kt` normalizes superscript tags such as `ELEVEN ᴾᴸ` for lookup only, then matches the longest known brand at the start after provider tags. For example, `UK: BBC ONE EAST MIDLANDS RAW` uses BBC One, `UK: BBC NEWS RAW` uses BBC News, and `US| Amazon Prime Video 2` uses Prime Video. Live TV displays raised provider tags such as `ᵁᴴᴰ ³⁸⁴⁰ᴾ` as smaller baseline text; the Tune description keeps the original name. Regions and numbered feeds share their parent mark; names without a recognizable prefix may not match.

Live TV and Guide share a 4 MiB memory cache keyed by drawable ID. On a miss, the row reserves its normal space while a worker decodes the full WebP. Scrolling back to a cached mark needs no decode. Covering the list stops pending logo loads, the 30-second clock and visible-row schedule requests; playback keeps its own schedule. Schedule tracking also pauses when the Activity stops.

At the default text size the Live TV list fits 15 rows at 1920 × 1080. Larger Android text can increase row height. Select a prefix to fold or expand it, or a category to load its channels. Press Up from the first channel to reach the shared tabs and Guide, Search and Filters. Clear search appears beside the title while a query is active.

## Sources

These marks come from Wikimedia Commons or the broadcaster, not the portal. The linked pages identify the sources and applicable rights. Trademarks remain with their owners. Use here identifies services, not an endorsement or general trademark licence.

To add a mark, check its file page, fit the original proportionally within 264 × 114 px as transparent lossless WebP under `res/drawable-nodpi/channel_<key>.webp`, add its aliases and select the dark background in `ChannelBadge.kt` if needed. Keep the source link below.

V Sport and V Sport+ share the [Viaplay provider mark](https://commons.wikimedia.org/wiki/File:Viaplay_logo.svg), rather than a numbered station logo. ELEVEN PL and ELEVEN SPORTS use [Eleven](https://commons.wikimedia.org/wiki/File:Logo_Eleven_Sports_2020.png). YES SPORT 5 uses [Sport 5](https://commons.wikimedia.org/wiki/File:Sport5_Logo.png), not the unrelated US YES Network.

`4K: SKY SPORT UHD 3840P (LIVE-EVENT)` uses [Sky Sport](https://commons.wikimedia.org/wiki/File:Sky_Sport_-_Logo_2026.svg), separate from Sky Sports and Sky Sport F1. Now Sports Premier League uses the [Now Sports](https://sports.now.com/home) [network logo](https://sports.now.com/revamp/images/globalTop/nowsports_logo3.png). [Ziggo Sport](https://commons.wikimedia.org/wiki/File:Ziggo_Sport_logo_2026.svg) by Ziggo B.V. ([CC BY 4.0](https://creativecommons.org/licenses/by/4.0)) was trimmed, resized and converted to WebP.

`UK: GB NEWS HD` keeps `GB NEWS` as the brand and uses the [GB News header mark](https://www.gbnews.com/). `DW News` uses the [Deutsche Welle header mark](https://www.dw.com/en/top-stories/s-9097) in black for the light badge. `Euronews` uses the broadcaster’s [stacked blue mark](https://www.euronews.com/images/logos/logo-euronews-stacked-72x72-neon-blue.svg).

[abc](https://commons.wikimedia.org/wiki/File:ABC-2021-LOGO.svg) · [amc](https://commons.wikimedia.org/wiki/File:AMC_logo_2019.svg) · [apple_tv](https://commons.wikimedia.org/wiki/File:Apple_TV_Plus_Logo.svg) · [bbc](https://commons.wikimedia.org/wiki/File:BBC_Logo_2021.svg)

[bbc_alba](https://commons.wikimedia.org/wiki/File:BBC_Alba_2021.svg) · [bbc_america](https://commons.wikimedia.org/wiki/File:BBC_America_logo_2021.svg) · [bbc_earth](https://commons.wikimedia.org/wiki/File:BBC_Earth_2023.svg) · [bbc_first](https://commons.wikimedia.org/wiki/File:BBC_First_2022.svg)

[bbc_four](https://commons.wikimedia.org/wiki/File:BBC_Four_logo_2021.svg) · [bbc_lifestyle](https://commons.wikimedia.org/wiki/File:BBC_Lifestyle2.svg) · [bbc_news](https://commons.wikimedia.org/wiki/File:BBC_News_2022_%28Alt%29.svg) · [bbc_one](https://commons.wikimedia.org/wiki/File:BBC_One_logo_2021.svg)

[bbc_parliament](https://commons.wikimedia.org/wiki/File:BBC_Parliament_2022.svg) · [bbc_scotland](https://commons.wikimedia.org/wiki/File:BBC_Scotland_2021_%28channel%29.svg) · [bbc_three](https://commons.wikimedia.org/wiki/File:BBC_Three_2022.svg) · [bbc_two](https://commons.wikimedia.org/wiki/File:BBC_Two_logo_2021.svg)

[bein (including BEIN 4K event channels)](https://commons.wikimedia.org/wiki/File:Bein-sports.svg) · [bloomberg](https://commons.wikimedia.org/wiki/File:New_Bloomberg_Logo.svg) · [cartoon_network](https://commons.wikimedia.org/wiki/File:Cartoon_Network_2010_logo.svg) · [cbbc](https://commons.wikimedia.org/wiki/File:CBBC_%282023%29.svg)

[cbeebies](https://commons.wikimedia.org/wiki/File:CBeebies_2023.svg) · [cbs](https://commons.wikimedia.org/wiki/File:CBS_2020_%28Blue%29.svg) · [channel4](https://commons.wikimedia.org/wiki/File:Channel_4_2022.svg) · [cnbc](https://commons.wikimedia.org/wiki/File:CNBC_2025.svg)

[cnn](https://commons.wikimedia.org/wiki/File:CNN_Logo_%282014%29.svg) · [comedy_central](https://commons.wikimedia.org/wiki/File:Comedy_Central_2018.svg) · [dazn](https://commons.wikimedia.org/wiki/File:DAZN_Logo_Master.svg) · [discovery](https://commons.wikimedia.org/wiki/File:Discovery_Channel_-_Logo_2019.svg)

[disney](https://commons.wikimedia.org/wiki/File:Walt_Disney_wordmark.svg) · [disney_channel](https://commons.wikimedia.org/wiki/File:2025_Disney_Channel_logo.svg) · [disney_jr](https://commons.wikimedia.org/wiki/File:2024_Disney_Jr._Logo.svg) · [disney_plus](https://commons.wikimedia.org/wiki/File:Disney%2B_2024.svg)

[disney_xd](https://commons.wikimedia.org/wiki/File:2015_Disney_XD_logo.svg) · [espn](https://commons.wikimedia.org/wiki/File:ESPN_wordmark.svg) · [espn2](https://commons.wikimedia.org/wiki/File:ESPN2_logo.svg) · [film4](https://commons.wikimedia.org/wiki/File:Film4_logo_2018.svg)

[five](https://commons.wikimedia.org/wiki/File:Channel_5_2025.svg) · [fox](https://commons.wikimedia.org/wiki/File:Fox_Broadcasting_Company_logo_%282019%29.svg) · [fox_news](https://commons.wikimedia.org/wiki/File:Fox_News_Channel_logo.svg) · [fs1](https://commons.wikimedia.org/wiki/File:2015_Fox_Sports_1_logo.svg)

[fx](https://commons.wikimedia.org/wiki/File:FX_International_logo.svg) · [hbo](https://commons.wikimedia.org/wiki/File:HBO_logo.svg) · [hbo_max](https://commons.wikimedia.org/wiki/File:HBO_Max_%282025%29.svg) · [hulu](https://commons.wikimedia.org/wiki/File:Hulu_logo_%282018%29.svg)

[itv](https://commons.wikimedia.org/wiki/File:ITV_logo_2013.svg) · [itv1](https://commons.wikimedia.org/wiki/File:ITV1_Logo_2022.svg) · [itv2](https://commons.wikimedia.org/wiki/File:ITV2_logo_2022.svg) · [itv3](https://commons.wikimedia.org/wiki/File:ITV3_logo_2022.svg)

[itv4](https://commons.wikimedia.org/wiki/File:ITV4.svg) · [ms_now](https://commons.wikimedia.org/wiki/File:MS_NOW_logo.svg) · [mtv](https://commons.wikimedia.org/wiki/File:MTV_2021_%28brand_version%29.svg) · [nat_geo](https://commons.wikimedia.org/wiki/File:Natgeologo.svg)

[nbc](https://commons.wikimedia.org/wiki/File:NBC_logo_2022_%28vertical%29.svg) · [netflix](https://commons.wikimedia.org/wiki/File:Netflix_2015_logo.svg) · [nick](https://commons.wikimedia.org/wiki/File:Nickelodeon_2023_logo_%28outline%29.svg) · [paramount_plus](https://commons.wikimedia.org/wiki/File:Paramount_Plus.svg)

[peacock](https://commons.wikimedia.org/wiki/File:NBCUniversal_Peacock_Logo_%282026%29.svg) · [prime](https://commons.wikimedia.org/wiki/File:Prime_Video_logo_%282024%29.svg) · [showtime](https://commons.wikimedia.org/wiki/File:Showtime.svg) · [sky_atlantic](https://commons.wikimedia.org/wiki/File:Sky_Atlantic_2026.svg)

[sky_cinema](https://commons.wikimedia.org/wiki/File:Sky_Cinema_2026.svg) · [sky_f1](https://commons.wikimedia.org/wiki/File:Sky_Sports_F1_-_Logo_2025.svg) · [sky_news](https://commons.wikimedia.org/wiki/File:Sky_News_2026.svg) · [sky_sports](https://commons.wikimedia.org/wiki/File:Sky_Sports_2026.svg)

[sky_sports_news](https://commons.wikimedia.org/wiki/File:Sky_Sports_News_-_Logo_2025.svg) · [tnt](https://commons.wikimedia.org/wiki/File:TNT_Logo_2016.svg) · [tnt_sports](https://commons.wikimedia.org/wiki/File:TNT_Sports_%282023%29.svg) · [usa](https://commons.wikimedia.org/wiki/File:USA_Network_2020.svg)
