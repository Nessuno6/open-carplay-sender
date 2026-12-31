package dev.carplaysender.display

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import dev.carplaysender.protocol.hid.CarButton
import dev.carplaysender.protocol.hid.HidInputEvent

/**
 * Maps the head unit's knob, D-pad and buttons to the key events Android apps navigate with.
 *
 * Head-unit reports state what is held, not what changed, and repeat it whenever anything else in
 * the report changes. Only a transition to "pressed" becomes a key press, so use one instance per
 * session and feed it every event.
 */
class HidKeyTranslator {
    private val held = mutableSetOf<CarButton>()
    private var direction: Int? = null

    /** Empty for touches, which [HidTouchTranslator] handles. */
    fun translate(event: HidInputEvent): List<KeyEvent> = when (event) {
        is HidInputEvent.MultiTouch -> emptyList()
        is HidInputEvent.RotaryKnob -> {
            // Tab order works in any app; a fast spin is capped so it cannot flood the display.
            val meta = if (event.delta < 0) KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
            List(kotlin.math.abs(event.delta).coerceAtMost(8)) { press(KeyEvent.KEYCODE_TAB, meta) }.flatten()
        }
        is HidInputEvent.Dpad -> {
            val next = when {
                event.up -> KeyEvent.KEYCODE_DPAD_UP
                event.down -> KeyEvent.KEYCODE_DPAD_DOWN
                event.left -> KeyEvent.KEYCODE_DPAD_LEFT
                event.right -> KeyEvent.KEYCODE_DPAD_RIGHT
                else -> null
            }
            val changed = next != direction
            direction = next
            if (changed && next != null) press(next) else emptyList()
        }
        is HidInputEvent.Button -> when {
            !event.pressed -> { held -= event.key; emptyList() }
            held.add(event.key) -> press(keyCode(event.key))
            else -> emptyList()
        }
    }

    private fun keyCode(button: CarButton): Int = when (button) {
        CarButton.SELECT -> KeyEvent.KEYCODE_DPAD_CENTER
        CarButton.BACK -> KeyEvent.KEYCODE_BACK
        CarButton.HOME -> KeyEvent.KEYCODE_HOME
        CarButton.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
        CarButton.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
        CarButton.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        CarButton.NEXT_TRACK -> KeyEvent.KEYCODE_MEDIA_NEXT
        CarButton.PREV_TRACK -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        CarButton.VOICE_ASSISTANT -> KeyEvent.KEYCODE_VOICE_ASSIST
        CarButton.PHONE_CALL -> KeyEvent.KEYCODE_CALL
        CarButton.PHONE_DROP -> KeyEvent.KEYCODE_ENDCALL
    }

    private fun press(code: Int, meta: Int = 0): List<KeyEvent> {
        val time = SystemClock.uptimeMillis()
        return listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP).map { action ->
            KeyEvent(time, time, action, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        }
    }
}
