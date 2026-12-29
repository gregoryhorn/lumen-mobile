package dev.gregory.lumenlive.xtream

import java.util.Locale

// Provider labels only; no audio-language or title inference.
internal object LiveLabels {
    private val english = setOf(
        "US", "UK", "CA", "IE", "AU", "NZ", "4K", "8K", "HD", "FHD", "UHD",
        "CS", "RX", "MC", "WT", "HR", "MA", "EN", "ENG", "GB", "USA", "CAN", "AUS", "NZL", "IRE",
    )
    private val adult = setOf("ADULT", "XXX", "18+")
    private val prefixSeparator = Regex("[|:]")
    private val prefixTokens = Regex("[\\s_\\-]+")
    private val adultTag = Regex("(?i)\\[(?:adult|xxx|18\\+)]|\\((?:adult|xxx|18\\+)\\)")
    private val adultCategoryStart = Regex("(?i)^(?:for[\\s_\\-]+adults|adults?|xxx|18\\+)(?=$|[\\s_\\-])")
    private val strongMarkerStart = Regex("(?i)^(?:xxx|18\\+)(?=$|[\\s_\\-])")

    // A leading pipe occurs in labels such as |UK| News; it is not an empty prefix.
    private fun parts(name: String) = name.trimStart().removePrefix("|").split(prefixSeparator)
    private fun prefix(parts: List<String>) = parts.first().trim().takeIf { parts.size > 1 && it.isNotEmpty() }
    fun providerPrefix(name: String): String? = prefix(parts(name))?.uppercase(Locale.ROOT)

    private fun englishPrefix(parts: List<String>): Boolean = prefix(parts)?.split(prefixTokens)
        ?.all { it.isEmpty() || it.uppercase(Locale.ROOT) in english } ?: true

    private fun explicitAdult(name: String, parts: List<String>): Boolean =
        parts.any { it.trim().uppercase(Locale.ROOT) in adult } || adultTag.containsMatchIn(name) ||
            prefix(parts)?.split(prefixTokens)?.any { it.uppercase(Locale.ROOT) in adult } == true

    fun adultCategory(name: String): Boolean {
        val parts = parts(name)
        return explicitAdult(name, parts) || parts.any { adultCategoryStart.containsMatchIn(it.trim()) }
    }

    // A trailing rating is also private, without changing language-filter eligibility.
    private val privateMarker = Regex("(?i)(?<![\\p{L}\\d])(?:xxx|18\\+|adult)(?![\\p{L}\\d])")
    fun privateLabel(name: String) = adultCategory(name) || privateMarker.containsMatchIn(name)

    fun includesCategory(name: String): Boolean = englishPrefix(parts(name)) || adultCategory(name)

    fun isChannelDivider(name: String): Boolean {
        val label = name.trim()
        return label.length >= 6 && label.startsWith("###") && label.endsWith("###")
    }

    fun includesChannel(name: String): Boolean {
        val parts = parts(name)
        return englishPrefix(parts) || explicitAdult(name, parts) || parts.any { strongMarkerStart.containsMatchIn(it.trim()) }
    }
}
