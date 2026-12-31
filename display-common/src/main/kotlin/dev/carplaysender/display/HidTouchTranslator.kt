package dev.carplaysender.display

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import dev.carplaysender.protocol.hid.HidInputEvent

/**
 * Turns the head unit's absolute contact lists into Android's gesture stream for a display of
 * [width] x [height] pixels. Not thread-safe: one gesture stream, one caller.
 */
class HidTouchTranslator(private val width: Int, private val height: Int, private val now: () -> Long = SystemClock::uptimeMillis) {
    /**
     * [hidId] is whatever the head unit counts with, often a number that grows with every touch.
     * Android only accepts small ids, so [pointerId] is our own.
     */
    private data class Contact(val hidId: Int, val pointerId: Int, val x: Float, val y: Float)

    private val contacts = mutableListOf<Contact>()
    private var downTime = 0L

    /** Calls [send] for each resulting event; the event is recycled when [send] returns. */
    fun translate(points: List<HidInputEvent.TouchPoint>, send: (MotionEvent) -> Unit) {
        val time = now()
        var moved = false
        for ((index, old) in contacts.withIndex()) {
            val point = points.firstOrNull { it.pointerId == old.hidId && it.isDown } ?: continue
            val next = contact(point, old.pointerId)
            if (next != old) {
                contacts[index] = next
                moved = true
            }
        }
        if (moved) emit(MotionEvent.ACTION_MOVE, 0, time, send)

        for (old in contacts.toList()) {
            if (points.any { it.pointerId == old.hidId && it.isDown }) continue
            emit(if (contacts.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, contacts.indexOf(old), time, send)
            contacts.remove(old)
        }
        for (point in points) {
            if (!point.isDown || contacts.any { it.hidId == point.pointerId }) continue
            val free = (0 until MAX_POINTERS).firstOrNull { id -> contacts.none { it.pointerId == id } } ?: break
            contacts += contact(point, free)
            if (contacts.size == 1) downTime = time
            emit(if (contacts.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN, contacts.lastIndex, time, send)
        }
    }

    /** Ends a gesture that will get no more input, e.g. because its window is going away. */
    fun cancel(send: (MotionEvent) -> Unit) {
        if (contacts.isEmpty()) return
        emit(MotionEvent.ACTION_CANCEL, 0, now(), send)
        contacts.clear()
    }

    /** Keeps edge touches on the display: coordinate [width] itself is already outside. */
    private fun contact(point: HidInputEvent.TouchPoint, pointerId: Int) = Contact(
        point.pointerId, pointerId,
        (point.xNorm * width).coerceIn(0f, width - 1f),
        (point.yNorm * height).coerceIn(0f, height - 1f)
    )

    private fun emit(action: Int, index: Int, time: Long, send: (MotionEvent) -> Unit) {
        val properties = Array(contacts.size) { i ->
            MotionEvent.PointerProperties().apply { id = contacts[i].pointerId; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val coordinates = Array(contacts.size) { i ->
            MotionEvent.PointerCoords().apply { x = contacts[i].x; y = contacts[i].y; pressure = 1f; size = 1f }
        }
        val event = MotionEvent.obtain(
            downTime, time, action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), contacts.size,
            properties, coordinates, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0
        )
        try {
            send(event)
        } finally {
            event.recycle()
        }
    }

    private companion object {
        const val MAX_POINTERS = 10
    }
}
