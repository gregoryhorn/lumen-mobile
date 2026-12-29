package dev.gregory.lumenlive.mobile

import dev.gregory.lumenlive.ui.DemandLoad
import dev.gregory.lumenlive.xtream.DemandTitle

internal sealed interface TitleRestore {
    data object Pending : TitleRestore
    data object Unavailable : TitleRestore
    data class Found(val title: DemandTitle) : TitleRestore
}

internal fun restoreTitle(id: String?, titles: DemandLoad<DemandTitle>): TitleRestore? {
    if (id == null) return null
    titles.items.firstOrNull { it.id == id }?.let { return TitleRestore.Found(it) }
    return when {
        titles is DemandLoad.Waiting || (titles is DemandLoad.Partial && !titles.failed) -> TitleRestore.Pending
        else -> TitleRestore.Unavailable
    }
}
