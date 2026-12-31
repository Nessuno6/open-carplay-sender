package dev.carplaysender.protocol.api

import dev.carplaysender.protocol.hid.HidInputEvent

/**
 * Negotiated display parameters extracted from the head unit's GET /info response.
 */
data class DisplayConfig(
    val uuid: String,
    val widthPixels: Int,
    val heightPixels: Int,
    val widthPhysicalMm: Int,
    val heightPhysicalMm: Int,
    val maxFps: Int = 60,
    val densityDpi: Int = computeDpi(widthPixels, widthPhysicalMm)
) {
    companion object {
        fun computeDpi(widthPx: Int, widthMm: Int): Int {
            if (widthMm <= 0) return 160
            val inches = widthMm / 25.4
            return (widthPx / inches).toInt().coerceIn(120, 480)
        }
    }
}

/**
 * Modular source feeding frames to the CarPlay H.264 pipeline and receiving HID back-channel events.
 * Phase 2/5 binds a native Jetpack Compose VirtualDisplay; future modules can plug in an
 * Android Auto projection bridge or external screen source without changing protocol layers.
 */
interface DisplaySource {
    val sourceId: String

    /** Called once the head unit display geometry is negotiated and a surface/encoder is ready. */
    suspend fun start(config: DisplayConfig)

    /** Injects decoded touch, rotary knob, D-pad, or steering-wheel events from the head unit. */
    fun onHidEvent(event: HidInputEvent)

    /** Requests an immediate UI redraw / keyframe sync (e.g., after takeScreen / unborrowScreen). */
    fun requestRefresh()

    suspend fun stop()
}
