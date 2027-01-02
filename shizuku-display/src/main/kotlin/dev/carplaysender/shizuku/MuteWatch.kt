package dev.carplaysender.shizuku

/**
 * Keeps the phone's own microphone off during a call in the car, and still tells whether the user pressed Mute.
 *
 * @param isOff whether the microphone is off, whoever did that
 * @param userMuted what Android says about the Mute button. Some phones, seemingly Samsung's, just repeat [isOff] there.
 */
internal class MuteWatch(private val isOff: () -> Boolean, private val userMuted: () -> Boolean, private val turnOff: () -> Unit) {
    var hasStarted = false
        private set
    /** Android cannot tell our mute from the user's, so the button cannot be seen being pressed. */
    var isBlind = false
        private set
    var isMuted = false
        private set

    /** Call this several times a second. */
    fun check() {
        if (!hasStarted) {
            hasStarted = true
            isMuted = userMuted()
            turnOff()
            isBlind = !isMuted && userMuted()
            return
        }
        if (!isOff()) { // the call screen turned it on, so it is not muted there
            isMuted = false
            turnOff()
            isBlind = userMuted()
        } else if (!isBlind) {
            isMuted = userMuted()
        }
    }
}
