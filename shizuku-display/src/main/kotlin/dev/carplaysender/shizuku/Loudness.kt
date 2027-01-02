package dev.carplaysender.shizuku

import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** How loud a recording is, without keeping any of it. */
internal class Loudness {
    private var frames = 0
    private var loudFrames = 0
    private var loudest = SILENT_DB

    fun add(samples: ShortArray, count: Int) {
        if (count <= 0) return
        var sum = 0.0
        for (i in 0 until count) sum += samples[i].toDouble() * samples[i]
        val db = if (sum == 0.0) SILENT_DB else maxOf(SILENT_DB, 20 * log10(sqrt(sum / count) / 32768))
        frames++
        if (db > SPEECH_DB) loudFrames++
        if (db > loudest) loudest = db
    }

    /** More than a click or two. */
    val heard get() = loudFrames >= 5

    fun describe() = if (frames == 0) "no sound arrived" else "loudest ${loudest.roundToInt()} dB, $loudFrames of $frames pieces with sound"

    companion object {
        private const val SILENT_DB = -96.0
        private const val SPEECH_DB = -50.0
        private const val BEEP_MS = 350
        private const val GAP_MS = 250

        /** [times] beeps of 1 kHz, each with soft edges, followed by silence. */
        fun beeps(times: Int, rate: Int): ShortArray {
            val beep = rate * BEEP_MS / 1_000
            val step = beep + rate * GAP_MS / 1_000
            val edge = rate / 100
            return ShortArray(step * times) { i ->
                val at = i % step
                if (at >= beep) return@ShortArray 0
                val volume = minOf(1.0, at / edge.toDouble(), (beep - at) / edge.toDouble())
                (8_000 * volume * sin(2 * PI * 1_000 * at / rate)).toInt().toShort()
            }
        }
    }
}
