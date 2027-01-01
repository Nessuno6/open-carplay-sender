package dev.carplaysender.app

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * How loud 16-bit little-endian mono sound was, second by second. It tells in the log whether a car's
 * microphone hears anything, without a trace of what was said.
 */
internal class SoundLevel(private val sampleRate: Int) {
    private val seconds = ArrayList<Int>()
    private var squares = 0.0
    private var counted = 0
    private var samples = 0L
    private var loudest = 0

    @Synchronized
    fun add(pcm: ByteArray) {
        for (i in 0 until pcm.size / 2) {
            val sample = (pcm[i * 2].toInt() and 0xFF) or (pcm[i * 2 + 1].toInt() shl 8)
            loudest = maxOf(loudest, abs(sample))
            squares += sample.toDouble() * sample
            samples++
            if (++counted == sampleRate) endSecond()
        }
    }

    private fun endSecond() {
        if (seconds.size < MOST_SECONDS) seconds += decibels(sqrt(squares / counted))
        squares = 0.0
        counted = 0
    }

    @Synchronized
    fun describe(): String {
        if (samples == 0L) return "no sound"
        val tenths = samples * 10 / sampleRate
        val silent = if (loudest < ALMOST_SILENT) ", almost silent" else ""
        return "${tenths / 10}.${tenths % 10} s, loudest ${decibels(loudest.toDouble())} dB$silent, by the second ${seconds.joinToString(" ")}".trimEnd()
    }

    private fun decibels(value: Double) = if (value < 1) QUIETEST else (20 * log10(value / 32768)).roundToInt()

    private companion object {
        const val MOST_SECONDS = 30
        const val QUIETEST = -91
        /** About -50 dB. Speech in a car peaks far above that. */
        const val ALMOST_SILENT = 100
    }
}
