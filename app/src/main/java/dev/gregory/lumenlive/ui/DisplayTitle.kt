package dev.gregory.lumenlive.ui

// Presentation only. Provider IDs, search text, language and adult markers stay intact at source.
internal data class DisplayTitle(val title: String, val year: String?) {
    val label get() = if (year == null) title else "$title ($year)"
}

private val prefixes = ("EN DE FR GR ES AL IR NF PT SC IN NL SE SOC IT TR PL RU RO TOP PH IL DK PK AMZ BG D+ EX QC LA AS NO IS BN A+ VP MT BR UNV PRMT MV AF DSC+ JP MAX FIFA+ NICK FI SKY P+ PCOK MRVL CN HU CR DWA SHWT OSN+ UK US AR HD FHD UHD 4K 8K 3D " +
    "SO KU BE TL TU MM KN PI DO GU KD CAM BS BI TM JO MR S B HDR DV").split(' ').toSet()
private val prefix = Regex("""^([A-Z0-9+]+(?:-[A-Z0-9+]+){0,3})(?:\s+[-–—]\s*|[-–—]\s+|\s*[|:]\s+)""")
private val release = Regex("""\s+[(\[]((?:19|20)\d\d)[)\]](?:\s*\([A-Z]{2}\))?$""")
private val spaces = Regex("""[\s\p{Zs}]+""")
private val episodePrefix = Regex("""^.+\s[-–—]\s*S(\d+)E(\d+)\s*[-–—]\s*(.+)$""", RegexOption.IGNORE_CASE)

internal fun displayEpisodeTitle(episode: dev.gregory.lumenlive.xtream.DemandEpisode): String {
    val raw = episode.name.replace(spaces, " ").trim()
    val parts = episodePrefix.matchEntire(raw)?.groupValues
    val clean = if (episode.coordinatesTrusted && parts != null && parts[1].toIntOrNull() == episode.season &&
        parts[2].toIntOrNull() == episode.number) parts[3] else raw
    return displayTitle(clean).label
}

internal fun displayTitle(raw: String): DisplayTitle {
    val clean = raw.replace(spaces, " ").trim()
    val tag = prefix.find(clean)
    val title = if (tag != null && tag.groupValues[1].length >= 2 &&
        tag.groupValues[1].split('-').all { it in prefixes }) {
        clean.substring(tag.value.length).ifBlank { clean }
    } else clean
    val date = release.find(title) ?: return DisplayTitle(title, null)
    return DisplayTitle(title.substring(0, date.range.first), date.groupValues[1])
}
private val redundantUhd = Regex("""(?i)\b4K\s+3840P\b""")
private val vision = Regex("""(?i)\bDolby V[iɪ]s[iɪ]on\b""")
private val multipleSubs = Regex("""(?i)\s+(?:SERIES|MOVIES)\s+\(MULTI-SUBS\)""")
internal fun categoryLabel(raw: String): String = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKC)
    .replace(spaces, " ").trim().replace(redundantUhd, "4K").replace(vision, "DV")
    .replace(multipleSubs, " · Multi-subs").replace("DOLBy", "DOLBY", ignoreCase = true)
