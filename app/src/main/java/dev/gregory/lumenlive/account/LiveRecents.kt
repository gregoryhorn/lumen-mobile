package dev.gregory.lumenlive.account

import dev.gregory.lumenlive.guide.ChannelIndex
import dev.gregory.lumenlive.guide.initialGroup
import dev.gregory.lumenlive.xtream.Channel
import dev.gregory.lumenlive.xtream.Group
import dev.gregory.lumenlive.xtream.LiveLabels

internal fun automaticGroup(groups: List<Group>, preferred: String?): Group? =
    initialGroup(groups.filterNot { LiveLabels.privateLabel(it.name) }, preferred)

// Browsing elsewhere must not reassign the last successful tune to the new group.
internal data class LiveRecents(
    val group: String? = null,
    val channel: String? = null,
    val channelGroup: String? = null,
) {
    fun checked(groups: List<Group>): LiveRecents {
        fun safe(id: String?) = id != null && groups.any { it.id == id && !LiveLabels.privateLabel(it.name) }
        val selected = group.takeIf { safe(it) }
        return if (safe(channelGroup)) copy(group = selected) else LiveRecents(selected)
    }

    fun browsed(target: Group, rows: ChannelIndex): LiveRecents {
        val adult = LiveLabels.privateLabel(target.name)
        val selected = if (adult) group.takeUnless { it == target.id } else target.id
        if (channelGroup == target.id && (adult || channel?.let(rows::channel)?.let { safe(target, it) } != true)) {
            return LiveRecents(selected)
        }
        return copy(group = selected)
    }

    fun tuned(target: Group?, station: Channel): LiveRecents =
        if (target != null && safe(target, station)) LiveRecents(target.id, station.id, target.id) else this

    private fun safe(target: Group, station: Channel) = target.id == station.groupId &&
        !LiveLabels.privateLabel(target.name) && !LiveLabels.privateLabel(station.name)
}
