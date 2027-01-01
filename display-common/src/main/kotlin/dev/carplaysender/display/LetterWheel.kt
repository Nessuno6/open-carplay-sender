package dev.carplaysender.display

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Letters in a circle, chosen by turning the car's knob, like the speller of BMW and Mini. A knob pushed up
 * or down changes the letters.
 */
data class LetterWheel(val page: Page = Page.LOWER, val selected: Int = 0) {
    enum class Page(val label: String, val letters: List<String>) {
        LOWER("abc", ('a'..'z').map(Char::toString)),
        UPPER("ABC", ('A'..'Z').map(Char::toString)),
        // Only what a keyboard without a layout of its own can type.
        SYMBOLS("1@?", "1234567890.,-'/@:!?&()+#_\"=%".map(Char::toString))
    }

    val keys: List<String> get() = page.letters + SPECIAL
    val key: String get() = keys[selected]
    /** What pushing the knob up and down leads to. */
    val above: Page get() = if (page == Page.LOWER) Page.UPPER else Page.LOWER
    val below: Page get() = if (page == Page.SYMBOLS) Page.UPPER else Page.SYMBOLS

    fun turn(steps: Int) = copy(selected = (selected + steps).mod(keys.size))

    /** Stays on the same letter in the other case, and on the same special key everywhere. */
    fun show(next: Page): LetterWheel {
        val size = next.letters.size
        val fromEnd = keys.size - selected
        val sameLetters = size == page.letters.size
        return LetterWheel(next, if (fromEnd <= SPECIAL.size) size + SPECIAL.size - fromEnd else if (sameLetters) selected else 0)
    }

    /** What is at a point of the area the wheel is in. */
    sealed interface Spot {
        data class Key(val index: Int) : Spot
        data object Above : Spot
        data object Middle : Spot
        data object Below : Spot
    }

    fun spotAt(x: Float, y: Float, width: Int, height: Int): Spot? {
        val shape = WheelShape(width, height, keys.size)
        val dx = x - shape.centerX
        val dy = y - shape.centerY
        val distance = hypot(dx, dy)
        return when {
            distance <= shape.disc -> if (dy < -shape.disc * .4f) Spot.Above else if (dy > shape.disc * .4f) Spot.Below else Spot.Middle
            distance <= shape.ring * 1.2f -> Spot.Key(shape.indexAt(atan2(dy, dx)))
            else -> null
        }
    }

    companion object {
        const val SPACE = " "
        const val DELETE = "\b"
        const val DONE = "\n"
        val SPECIAL = listOf(DONE, DELETE, SPACE)
    }
}

/** Where things are in a wheel of [count] keys. The special keys are at the right and the letters start below them. */
class WheelShape(width: Int, height: Int, private val count: Int) {
    val centerX = width / 2f
    val centerY = height / 2f
    /** The circle the letters are on, and the disc in the middle. */
    val ring = min(width, height) / 2f * .82f
    val disc = ring * .6f
    private val step = 2 * PI.toFloat() / count
    private val middleOfSpecial = count - LetterWheel.SPECIAL.size / 2 - 1

    private fun angle(index: Int) = (index - middleOfSpecial) * step
    fun x(index: Int) = centerX + ring * cos(angle(index))
    fun y(index: Int) = centerY + ring * sin(angle(index))
    fun indexAt(angle: Float) = ((angle / step).roundToInt() + middleOfSpecial).mod(count)
    /** Room for one key. */
    val keySize = ring * step
}
