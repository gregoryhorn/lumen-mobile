package dev.gregory.lumenlive.guide

import dev.gregory.lumenlive.xtream.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Provider-ordered rows with lookup by the catalog's unique stream IDs. */
internal class ChannelIndex private constructor(
    val channels: List<Channel>,
    private val positions: Map<String, Int>,
) {
    fun positionOf(id: String?): Int? = id?.let { positions[it] }
    fun channel(id: String): Channel? = positionOf(id)?.let { channels[it] }
    fun adjacent(id: String?, delta: Int): Channel? = positionOf(id)?.let { channels.getOrNull(it + delta) }

    suspend fun search(query: String): ChannelIndex {
        if (query.isEmpty()) return this
        val context = currentCoroutineContext()
        val rows = ArrayList<Channel>()
        for (station in channels) {
            context.ensureActive()
            if (station.name.contains(query, ignoreCase = true)) rows.add(station)
        }
        return build(rows)
    }

    companion object {
        val Empty = ChannelIndex(emptyList(), emptyMap())

        suspend fun build(channels: List<Channel>): ChannelIndex {
            if (channels.isEmpty()) return Empty
            val context = currentCoroutineContext()
            val positions = buildMap(channels.size) {
                channels.forEachIndexed { index, station ->
                    context.ensureActive()
                    put(station.id, index)
                }
            }
            return ChannelIndex(channels, positions)
        }
    }
}
