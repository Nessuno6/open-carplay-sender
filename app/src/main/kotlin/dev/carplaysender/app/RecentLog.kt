package dev.carplaysender.app

import dev.carplaysender.protocol.api.ProtocolLogEntry

/** The latest log lines, oldest first. Each keeps its number for good, so a list on screen draws only the new ones. */
class RecentLog(val entries: List<ProtocolLogEntry> = emptyList(), private val dropped: Long = 0) {
    fun add(entry: ProtocolLogEntry, most: Int): RecentLog {
        val tooMany = (entries.size + 1 - most).coerceAtLeast(0)
        return RecentLog(entries.drop(tooMany) + entry, dropped + tooMany)
    }

    fun cleared() = RecentLog(dropped = dropped + entries.size)

    /** The line at [index] counted from the newest. */
    fun fromNewest(index: Int): ProtocolLogEntry = entries[entries.lastIndex - index]

    fun numberFromNewest(index: Int): Long = dropped + entries.lastIndex - index
}
