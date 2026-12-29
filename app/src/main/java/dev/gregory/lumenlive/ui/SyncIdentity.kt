package dev.gregory.lumenlive.ui

import dev.gregory.lumenlive.metadata.TitleMetadata
import dev.gregory.lumenlive.trakt.SyncTitle
import dev.gregory.lumenlive.xtream.DemandEpisode
import dev.gregory.lumenlive.xtream.LiveLabels

// Playback is independent of metadata; only the optional external write needs a positive match.
internal fun syncIdentity(name: String, details: TitleMetadata?, allowed: Boolean, episode: DemandEpisode? = null): SyncTitle? {
    // Bundled presentation is not provider identity evidence for an external write.
    if (!allowed || details == null || details.fromPublicCatalogue || details.genres.isEmpty() ||
        LiveLabels.privateLabel(name)) return null
    if (episode != null && (!episode.coordinatesTrusted || LiveLabels.privateLabel(episode.name))) return null
    if (details.genres.any { LiveLabels.privateLabel(it) || filterGenres(it).isEmpty() }) return null
    val display = displayTitle(name)
    val supplied = display.year?.toIntOrNull()
    val release = details.releaseDate?.take(4)?.toIntOrNull()
    if (supplied != null && release != null && supplied != release) return null
    return SyncTitle(display.title, supplied ?: release, true, episode?.season, episode?.number).takeIf { it.eligible }
}