package dev.gregory.lumenlive.guide

import dev.gregory.lumenlive.xtream.Group
import dev.gregory.lumenlive.xtream.Program

internal const val HALF_HOUR = 1800L
internal const val WINDOW = 6 * HALF_HOUR
// The transport has already filtered eligible categories and kept their original order.
internal fun initialGroup(groups: List<Group>, savedId: String?): Group? =
    savedId?.let { id -> groups.firstOrNull { it.id == id } } ?: groups.firstOrNull()

private const val SHOW_PREFIX = "show:"
private const val CHANNEL_PREFIX = "channel:"
internal fun programmeKey(channel: String, start: Long) = "$SHOW_PREFIX$channel:$start"
internal fun channelKey(channel: String) = "$CHANNEL_PREFIX$channel"
internal fun channelFromKey(key: String?): String? = when {
    key == null -> null
    key.startsWith(CHANNEL_PREFIX) -> key.substring(CHANNEL_PREFIX.length)
    key.startsWith(SHOW_PREFIX) -> key.lastIndexOf(':').takeIf { it >= SHOW_PREFIX.length }
        ?.let { key.substring(SHOW_PREFIX.length, it) }
    else -> null
}
internal fun Program.isOn(epoch: Long) = start <= epoch && epoch < end
internal fun List<Program>.within(from: Long) = filter { it.start < from + WINDOW && it.end > from }
internal fun programmeAtAnchor(programs: List<Program>, anchor: Long) =
    programs.firstOrNull { it.isOn(anchor) } ?: programs.firstOrNull { it.start > anchor }
internal fun entryKey(id: String, programs: List<Program>, anchor: Long) =
    programmeAtAnchor(programs, anchor)?.let { programmeKey(id, it.start) } ?: channelKey(id)
