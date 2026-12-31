package dev.carplaysender.protocol.session

import dev.carplaysender.protocol.api.ProtocolLogEntry
import dev.carplaysender.protocol.api.ProtocolLogEntry.Direction

/** Receives protocol trace lines. Never pass keys, passphrases or decrypted pairing data. */
fun interface ProtocolLog {
    fun add(entry: ProtocolLogEntry)

    fun tx(layer: String, summary: String) = line(layer, Direction.TX, summary)
    fun rx(layer: String, summary: String) = line(layer, Direction.RX, summary)
    fun info(layer: String, summary: String) = line(layer, Direction.INTERNAL, summary)

    private fun line(layer: String, direction: Direction, summary: String) =
        add(ProtocolLogEntry(System.currentTimeMillis(), layer, direction, summary))
}
