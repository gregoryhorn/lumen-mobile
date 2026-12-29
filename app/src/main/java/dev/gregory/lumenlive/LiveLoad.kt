package dev.gregory.lumenlive

internal data class LiveStatus(val heading: String, val message: String?, val retry: Boolean)

internal fun liveStatus(
    count: Int, busy: Boolean, error: String?, hasCategories: Boolean, genres: Boolean, search: Boolean,
): LiveStatus {
    if (busy) return LiveStatus("LOADING", "Loading channels…", false)
    val heading = when (count) {
        0 -> "LIVE TV"
        1 -> "1 CHANNEL"
        else -> "$count CHANNELS"
    }
    if (error != null) return LiveStatus(heading, error, true)
    if (count > 0) return LiveStatus(heading, null, false)
    if (!hasCategories) return LiveStatus(heading, "No live categories available for the selected languages.", true)
    val hint = when {
        genres -> "No channels match these filters. Change genres or choose another category."
        search -> "No channels match your search in this category."
        else -> "Choose a category to see its channels."
    }
    return LiveStatus(heading, hint, false)
}

internal enum class LiveRetry { Restore, Catalog, Category }

internal fun liveRetry(hasAccount: Boolean, hasCatalog: Boolean, categoryListed: Boolean) = when {
    !hasAccount -> LiveRetry.Restore
    !hasCatalog || !categoryListed -> LiveRetry.Catalog
    else -> LiveRetry.Category
}
