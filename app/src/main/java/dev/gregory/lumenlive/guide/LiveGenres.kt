package dev.gregory.lumenlive.guide

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class LiveGenre(vararg aliases: String) {
    News("news", "cnn", "msnbc", "cnbc", "euronews", "al jazeera", "bloomberg"),
    Sports("sports?", "espn", "football", "soccer", "cricket", "golf", "tennis", "nba", "nfl", "nhl", "mlb", "racing", "dazn"),
    Documentary("documentar(?:y|ies)", "discovery", "history", "nat(?:ional)? geo(?:graphic)?", "animal planet", "wildlife"),
    Kids("kids?", "children", "cartoons?", "nickelodeon", "nick jr", "cbeebies", "cbbc", "disney junior"),
    Movies("movies?", "cinema", "films?", "film4", "tcm"),
    Music("music", "mtv", "vh1", "vevo");

    private val pattern = Regex("""(?<![\p{L}\d])(?:${aliases.joinToString("|")})\d*(?![\p{L}\d])""", RegexOption.IGNORE_CASE)
    fun matches(label: String) = pattern.containsMatchIn(label)
}

/** Only unclassified channels inherit the group label. Never load another group to fill a result. */
internal suspend fun ChannelIndex.withGenres(group: String, selected: Set<LiveGenre>): ChannelIndex {
    if (selected.isEmpty()) return this
    val inherit = selected.any { it.matches(group) }
    val context = currentCoroutineContext()
    return ChannelIndex.build(channels.filter { channel ->
        context.ensureActive()
        selected.any { it.matches(channel.name) } ||
            (inherit && LiveGenre.entries.none { it.matches(channel.name) })
    })
}
