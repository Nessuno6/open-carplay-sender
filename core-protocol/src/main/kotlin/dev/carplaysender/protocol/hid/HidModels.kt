package dev.carplaysender.protocol.hid

data class HidUsage(val page: Int, val id: Int)

data class HidField(
    val reportId: Int,
    val bitOffset: Int,
    val bitSize: Int,
    val usagePage: Int,
    val usage: Int,
    val logicalMin: Int,
    val logicalMax: Int,
    val isRelative: Boolean,
    /** Innermost logical collection (one per finger on touchscreens), or -1 outside any. */
    val collection: Int = -1,
    /**
     * For Array inputs, the usages the slot's value selects from (value - logicalMin is the index);
     * null for Variable inputs. Slots of one Input item share the same list instance.
     */
    val arrayUsages: List<HidUsage>? = null
) {
    val isSigned: Boolean get() = logicalMin < 0
}

data class HidParsedDescriptor(
    val hasReportIds: Boolean,
    val fields: List<HidField>
) {
    fun fieldsForReport(reportId: Int): List<HidField> =
        fields.filter { it.reportId == reportId }
}

sealed interface HidInputEvent {
    data class TouchPoint(
        val pointerId: Int,
        val isDown: Boolean,
        /** Normalized coordinates in [0f, 1f], scaled to VirtualDisplay bounds by DisplaySource. */
        val xNorm: Float,
        val yNorm: Float
    )

    data class MultiTouch(val points: List<TouchPoint>) : HidInputEvent
    data class RotaryKnob(val delta: Int) : HidInputEvent
    data class Dpad(val up: Boolean, val down: Boolean, val left: Boolean, val right: Boolean) : HidInputEvent
    data class Button(val key: CarButton, val pressed: Boolean) : HidInputEvent
}

enum class CarButton {
    SELECT, BACK, HOME, PLAY, PAUSE, PLAY_PAUSE, NEXT_TRACK, PREV_TRACK, VOICE_ASSISTANT, PHONE_CALL, PHONE_DROP
}
