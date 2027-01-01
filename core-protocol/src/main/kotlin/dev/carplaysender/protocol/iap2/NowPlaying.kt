package dev.carplaysender.protocol.iap2

import dev.carplaysender.protocol.session.ProtocolLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** What the phone plays, for the car's own displays, such as the one between the instruments. */
data class TrackInfo(
    val title: String,
    val artist: String,
    val album: String,
    /** 0 if it has no end, such as live radio. */
    val durationMs: Long,
    val playing: Boolean,
    /** Where it was at [measuredAtNanos] of [System.nanoTime]. */
    val positionMs: Long,
    val measuredAtNanos: Long,
    val speed: Float,
    val appName: String
) {
    fun positionAt(nanos: Long): Long {
        val moved = if (playing) ((nanos - measuredAtNanos) / 1_000_000 * speed).toLong() else 0
        return (positionMs + moved).coerceIn(0, if (durationMs > 0) durationMs else Long.MAX_VALUE)
    }

    /** Whether this says nothing that did not follow from [earlier]. Players report the same again and again. */
    fun follows(earlier: TrackInfo): Boolean =
        copy(positionMs = earlier.positionMs, measuredAtNanos = earlier.measuredAtNanos) == earlier &&
            abs(earlier.positionAt(measuredAtNanos) - positionAt(measuredAtNanos)) < SAME_POSITION_MS

    private companion object {
        const val SAME_POSITION_MS = 700L
    }
}

/**
 * Answers a car that subscribes to song information with `0x5000`, until `0x5002`. The first answer
 * is due at once, the next ones when something changes, and the position every second. Cars that get
 * no answer show a placeholder such as "NowPlaying". Titles are never logged.
 */
internal class NowPlayingUpdates(private val track: StateFlow<TrackInfo?>, private val log: ProtocolLog, private val logTag: String) {
    /** The attributes a car asked for. Equal only to itself, because asking again wants a new answer. */
    private class Wanted(val item: Set<Int>, val playback: Set<Int>)

    private val wanted = MutableStateFlow<Wanted?>(null)

    fun onMessage(message: Iap2ControlMessage) {
        when (message.messageId) {
            Iap2Constants.MSG_START_NOW_PLAYING -> {
                fun ids(param: Int) = message.param(param)?.let { runCatching { it.asGroup() }.getOrNull() }.orEmpty().map { it.id }.toSet()
                val next = Wanted(ids(GROUP_ITEM), ids(GROUP_PLAYBACK))
                log.info(logTag, "Car wants song information: item=${next.item}, playback=${next.playback}, groups=${message.params.map { it.id }}")
                wanted.value = next
            }
            Iap2Constants.MSG_STOP_NOW_PLAYING -> wanted.value = null
        }
    }

    /** Sends updates until cancelled. Never interrupts [send], which would leave half a message on the link. */
    suspend fun run(send: suspend (Iap2ControlMessage) -> Unit): Nothing {
        val current = combine(wanted, track, ::Pair)
        var sent: Pair<Wanted?, TrackInfo?> = null to null
        while (true) {
            val (car, song) = sent
            val moving = car != null && song?.playing == true && POSITION in car.playback
            val next = if (moving) withTimeoutOrNull(POSITION_EVERY_MS) { current.first { it != sent } } else current.first { it != sent }
            if (next == null) {
                send(update(emptyList(), listOf(position(song!!))))
                continue
            }
            sent = next
            val now = next.first ?: continue
            val item = itemParams(next.second).filter { it.id in now.item }
            val playback = playbackParams(next.second).filter { it.id in now.playback }
            if (item.isEmpty() && playback.isEmpty()) continue
            log.tx(logTag, "Message 0x%04X (song information)".format(Iap2Constants.MSG_NOW_PLAYING_UPDATE))
            send(update(item, playback))
        }
    }

    private fun update(item: List<Iap2Param>, playback: List<Iap2Param>) = Iap2ControlMessage(
        Iap2Constants.MSG_NOW_PLAYING_UPDATE,
        listOf(GROUP_ITEM to item, GROUP_PLAYBACK to playback).filter { it.second.isNotEmpty() }
            .map { (id, params) -> Iap2Param(id, Iap2ControlMessage.encodeParams(params)) }
    )

    /** Empty texts clear what the car shows of the song before. */
    private fun itemParams(song: TrackInfo?) = listOf(
        Iap2Param(0, number(identify(song), 8)),
        text(1, song?.title), Iap2Param(4, number(song?.durationMs ?: 0, 4)), text(6, song?.album), text(12, song?.artist)
    )

    private fun playbackParams(song: TrackInfo?) = listOf(
        Iap2Param(0, byteArrayOf(if (song == null) STOPPED else if (song.playing) PLAYING else PAUSED)),
        if (song == null) Iap2Param(POSITION, number(0, 4)) else position(song),
        text(7, song?.appName)
    )

    private fun position(song: TrackInfo) = Iap2Param(POSITION, number(song.positionAt(System.nanoTime()), 4))

    /** The same for the same song, so that a car can tell a new one. */
    private fun identify(song: TrackInfo?): Long =
        if (song == null) 0 else "${song.title}\n${song.artist}\n${song.album}".fold(1125899906842597L) { hash, c -> 31 * hash + c.code } and Long.MAX_VALUE

    private fun text(id: Int, value: String?) = Iap2Param(id, value.orEmpty().replace("\u0000", "").take(MOST_CHARACTERS).toByteArray(Charsets.UTF_8) + 0)

    private fun number(value: Long, bytes: Int): ByteArray {
        val fitting = if (bytes == 4) value.coerceIn(0, 0xFFFFFFFFL) else value
        return ByteArray(bytes) { (fitting ushr (8 * (bytes - 1 - it))).toByte() }
    }

    private companion object {
        const val GROUP_ITEM = 0
        const val GROUP_PLAYBACK = 1
        const val POSITION = 1
        const val STOPPED: Byte = 0
        const val PLAYING: Byte = 1
        const val PAUSED: Byte = 2
        const val POSITION_EVERY_MS = 1_000L
        const val MOST_CHARACTERS = 200
    }
}
