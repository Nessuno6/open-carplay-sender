package dev.carplaysender.app

import android.graphics.Rect
import dev.carplaysender.display.LetterWheel
import dev.carplaysender.protocol.hid.CarButton
import dev.carplaysender.protocol.hid.HidInputEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Types with the car's knob while a [LetterWheel] is open. Turning chooses a letter and pressing types it;
 * pushing the knob changes the letters, deletes, or moves on. Cars repeat what is held, so only changes count.
 *
 * @param click something was pressed: a key, or empty for other letters
 */
internal class KnobSpeller(private val click: (String) -> Unit = {}, private val type: (String) -> Unit) {
    /** @param presses counts them, so that each one can be seen */
    data class Open(val area: Rect, val wheel: LetterWheel = LetterWheel(), val presses: Int = 0)

    private val _open = MutableStateFlow<Open?>(null)
    val open: StateFlow<Open?> = _open.asStateFlow()
    private val held = mutableSetOf<CarButton>()
    private var push = HidInputEvent.Dpad(up = false, down = false, left = false, right = false)
    /** Where the finger went down on the wheel; null if it is not on the wheel. */
    private var touched: LetterWheel.Spot? = null
    private var touching = false
    private var onWheel = false

    fun open(area: Rect) {
        if (_open.value?.area != area) _open.value = Open(area, _open.value?.wheel ?: LetterWheel())
    }

    fun close() {
        _open.value = null
    }

    /** Takes every event, and returns true for those that no app may see. Touches are on a display of [width] by [height]. */
    fun handle(event: HidInputEvent, width: Int, height: Int): Boolean {
        val open = _open.value
        return when (event) {
            is HidInputEvent.Button -> {
                // Apps hear of every release, because the press may have been theirs.
                if (!event.pressed) return false.also { held -= event.key }
                val changed = held.add(event.key)
                if (open == null) return false
                when (event.key) {
                    CarButton.SELECT -> true.also { if (changed) press(open.wheel) }
                    CarButton.BACK -> true.also { if (changed) close() }
                    CarButton.HOME, CarButton.VOICE_ASSISTANT -> false.also { close() }
                    else -> false
                }
            }
            is HidInputEvent.RotaryKnob -> (open != null).also { if (open != null) _open.value = open.copy(wheel = open.wheel.turn(event.delta)) }
            is HidInputEvent.Dpad -> {
                val changed = event != push
                push = event
                if (open == null || !(event.up || event.down || event.left || event.right)) return false
                if (changed) when {
                    event.up -> show(open.wheel.above)
                    event.down -> show(open.wheel.below)
                    event.left -> enter(LetterWheel.DELETE)
                    else -> {
                        click("")
                        close()
                    }
                }
                true
            }
            is HidInputEvent.MultiTouch -> touch(event, width, height)
        }
    }

    private fun touch(event: HidInputEvent.MultiTouch, width: Int, height: Int): Boolean {
        val point = event.points.firstOrNull() ?: return onWheel && touching
        val down = event.points.any { it.isDown }
        val spot = _open.value?.let { (area, wheel) ->
            val x = point.xNorm * width
            val y = point.yNorm * height
            if (area.contains(x.toInt(), y.toInt())) wheel.spotAt(x - area.left, y - area.top, area.width(), area.height()) to true else null to false
        }
        if (down && !touching) {
            touching = true
            onWheel = spot?.second == true
            touched = spot?.first
            if (!onWheel) close() // the user goes on in the app
        }
        val mine = onWheel
        if (!down) {
            if (touching && mine && touched != null && touched == spot?.first) use(touched!!)
            touching = false
            onWheel = false
            touched = null
        }
        return mine
    }

    private fun use(spot: LetterWheel.Spot) {
        val open = _open.value ?: return
        when (spot) {
            LetterWheel.Spot.Above -> show(open.wheel.above)
            LetterWheel.Spot.Below -> show(open.wheel.below)
            LetterWheel.Spot.Middle -> press(open.wheel)
            is LetterWheel.Spot.Key -> {
                val wheel = open.wheel.copy(selected = spot.index)
                _open.value = open.copy(wheel = wheel)
                press(wheel)
            }
        }
    }

    private fun show(page: LetterWheel.Page) {
        _open.value = _open.value?.let { it.copy(wheel = it.wheel.show(page), presses = it.presses + 1) }
        click("")
    }

    private fun press(wheel: LetterWheel) {
        enter(wheel.key)
        if (wheel.key == LetterWheel.DONE) close()
    }

    private fun enter(key: String) {
        type(key)
        click(key)
        _open.value = _open.value?.let { it.copy(presses = it.presses + 1) }
    }
}
