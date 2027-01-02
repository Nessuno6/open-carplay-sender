package dev.carplaysender.transport

import kotlin.math.abs

/**
 * The largest picture the encoder supports with the shape of a [width] x [height] display, give or take 1%,
 * so that nothing looks stretched. If there is none, the one whose shape is closest. Null if it supports nothing.
 *
 * From djulemidas' fork, https://github.com/djulemidas/open-carplay-sender (MIT), which had no second choice.
 */
internal fun encoderSize(width: Int, height: Int, alignX: Int, alignY: Int, supported: (Int, Int) -> Boolean): Pair<Int, Int>? {
    var closest: Pair<Int, Int>? = null
    var smallestError = Double.MAX_VALUE
    for (w in width / alignX * alignX downTo maxOf(alignX, width / 4) step alignX) {
        val ideal = w.toDouble() * height / width // the height without any stretching
        val below = (ideal / alignY).toInt() * alignY
        for (h in listOf(below, below + alignY).sortedBy { abs(it - ideal) }) {
            val error = abs(h / ideal - 1)
            if (h !in 1..height || error >= smallestError || !supported(w, h)) continue
            if (error <= MAX_STRETCH) return w to h
            closest = w to h
            smallestError = error
        }
    }
    return closest
}

private const val MAX_STRETCH = 0.01
