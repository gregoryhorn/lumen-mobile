package dev.gregory.lumenlive.xtream

import android.util.Log
import dev.gregory.lumenlive.BuildConfig
import dev.gregory.lumenlive.ui.displayTitle
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class DemandKind { Movies, Series }

internal data class DemandTitle(
    val id: String, val name: String, val extension: String = "", val posterUrl: String? = null,
    val identityTrusted: Boolean = true,
    val alternateYear: Int? = null,
    val legacyPage: Boolean = false,
) {
    // Keep the first playback row, but never lose evidence from later occurrences.
    fun mergeIdentity(other: DemandTitle): DemandTitle {
        if (!identityTrusted) return this
        if (!other.identityTrusted) return copy(identityTrusted = false)
        if (name == other.name && alternateYear == other.alternateYear) return this
        val first = displayTitle(name)
        val next = displayTitle(other.name)
        val year = first.year?.toIntOrNull() ?: alternateYear
        val nextYear = next.year?.toIntOrNull() ?: other.alternateYear
        if (!first.title.equals(next.title, ignoreCase = true) ||
            (year != null && nextYear != null && year != nextYear)) return copy(identityTrusted = false)
        // A yearless first row must not conceal two different later years.
        return if (year == null && nextYear != null) copy(alternateYear = nextYear) else this
    }

    override fun toString() = "DemandTitle(id=$id)"
}

internal data class DemandEpisode(
    val id: String,
    val name: String,
    val season: Int,
    val number: Int,
    val extension: String,
    val coordinatesTrusted: Boolean = season > 0 && number > 0,
)

internal suspend fun XtreamClient.demandGroups(account: Account, kind: DemandKind): List<Group> =
    fetchDemand(
        account,
        when (kind) {
            DemandKind.Movies -> "get_vod_categories"
            DemandKind.Series -> "get_series_categories"
        },
        limit = 2L * 1024 * 1024,
        decode = OnDemandPayload::groups,
    )

internal suspend fun XtreamClient.demandTitles(
    account: Account,
    kind: DemandKind,
    groupId: String,
): List<DemandTitle> {
    if (demandCategoryNumber(groupId) == null) throw XtreamFailure("Select a valid on-demand category.")
    return fetchDemand(
        account,
        when (kind) {
            DemandKind.Movies -> "get_vod_streams"
            DemandKind.Series -> "get_series"
        },
        parameter = "category_id" to groupId,
        limit = 16L * 1024 * 1024,
    ) { OnDemandPayload.titles(it, kind, groupId, account) }
}

internal fun List<Group>.eligibleDemandGroups(languages: BrowseLanguages = BrowseLanguages()) = filter {
    demandCategoryNumber(it.id) != null && it.streamCount != 0L && languages.category(it.name)
}

internal enum class SeriesMetadataFailure { REQUEST_REJECTED, BEFORE_DECODE, DURING_DECODE }

internal suspend fun XtreamClient.demandEpisodes(
    account: Account,
    seriesId: String,
    reportFailure: (SeriesMetadataFailure) -> Unit = ::logSeriesMetadataFailure,
    upcoming: Boolean = false,
): List<DemandEpisode> {
    if (!usableDemandId(seriesId)) throw XtreamFailure("This series has no usable identifier.")
    val enteredDecoder = AtomicBoolean(false)
    return try {
        fetchDemand(account, "get_series_info", parameter = "series_id" to seriesId, limit = 8L * 1024 * 1024) {
            enteredDecoder.set(true)
            OnDemandPayload.episodes(it, upcoming)
        }
    } catch (failure: XtreamFailure) {
        currentCoroutineContext().ensureActive()
        reportFailure(when {
            // Includes failure while reading a streaming body, not necessarily malformed JSON.
            enteredDecoder.get() -> SeriesMetadataFailure.DURING_DECODE
            failure.status != null -> SeriesMetadataFailure.REQUEST_REJECTED
            else -> SeriesMetadataFailure.BEFORE_DECODE
        })
        throw failure
    }
}

private fun logSeriesMetadataFailure(stage: SeriesMetadataFailure) {
    if (BuildConfig.DEBUG) Log.w("LumenSeries", stage.name)
}

// Xtream categories are positive decimal IDs. Zero and non-numeric values may mean "all".
internal fun demandCategoryNumber(id: String): Long? =
    id.takeIf { it.length in 1..19 && it.all { ch -> ch in '0'..'9' } }?.toLongOrNull()?.takeIf { it > 0 }

internal fun usableDemandId(id: String): Boolean =
    id.length in 1..256 && id.isNotBlank() && id == id.trim() && id != "." && id != ".." &&
        id.none(Char::isISOControl)