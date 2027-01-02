package dev.carplaysender.transport

import java.net.DatagramSocket

/** Runs [prepare] on a new socket and returns the socket, which does not stay open if that fails. */
internal inline fun <T : DatagramSocket> T.closedOnFailure(prepare: (T) -> Unit): T {
    try {
        prepare(this)
    } catch (e: Throwable) {
        close()
        throw e
    }
    return this
}
