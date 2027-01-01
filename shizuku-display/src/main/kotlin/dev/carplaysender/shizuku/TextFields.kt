package dev.carplaysender.shizuku

import android.os.IBinder
import android.os.ParcelFileDescriptor
import java.io.BufferedReader

/** Finds out from Android's keyboard service whether the user can type somewhere on a display. */
internal object TextFields {
    /** @return one of the FIELD constants of the service */
    fun find(displayId: Int): Int {
        val service = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "input_method") as IBinder
        val (from, to) = ParcelFileDescriptor.createPipe()
        // The report goes on with every app's details, which takes seconds. Closing the pipe early ends that.
        return ParcelFileDescriptor.AutoCloseInputStream(from).bufferedReader().use { reader ->
            to.use { service.dumpAsync(it.fileDescriptor, emptyArray()) }
            find(reader, displayId)
        }
    }

    /** Reads the part about the current app: which display it is on, what its field takes, and whether the keyboard is visible. */
    fun find(report: BufferedReader, displayId: Int): Int {
        var here: Boolean? = null
        var field = false
        repeat(MOST_LINES) {
            val line = report.readLine()?.trim() ?: return if (field) ICarDisplayService.FIELD_ACTIVE else ICarDisplayService.FIELD_NONE
            when {
                here == null && CLIENT.any(line::startsWith) -> {
                    here = DISPLAY.find(line)?.groupValues?.get(1) == displayId.toString()
                    if (here == false) return ICarDisplayService.FIELD_NONE
                }
                here == true && !field && line.startsWith("inputType=0x") -> {
                    field = !line.startsWith("inputType=0x0 ")
                    if (!field) return ICarDisplayService.FIELD_NONE
                }
                field && line.startsWith("mImeWindowVis=") -> {
                    val visible = (line.substringAfter('=').takeWhile(Char::isDigit).toIntOrNull() ?: 0) and IME_VISIBLE != 0
                    return if (visible) ICarDisplayService.FIELD_WITH_KEYBOARD else ICarDisplayService.FIELD_ACTIVE
                }
            }
        }
        return if (field) ICarDisplayService.FIELD_ACTIVE else ICarDisplayService.FIELD_NONE
    }

    private const val MOST_LINES = 8_000
    /** InputMethodService.IME_VISIBLE */
    private const val IME_VISIBLE = 2
    private val CLIENT = listOf("curClient=", "mCurClient=")
    private val DISPLAY = Regex("""mSelfReportedDisplayId=(\d+)""")
}
