package dev.carplaysender.shizuku

import android.util.Log

/** Logging for code in the Shizuku process: to logcat, and to the app once it has attached a sink. */
internal object ServiceLog {
    private const val FRAMES = 4
    private val relay = LogRelay()

    fun attach(sink: ICarLogSink?) = relay.attach(sink?.let { it::line })

    fun i(tag: String, message: String) {
        Log.i(tag, message)
        relay.add("$tag: $message")
    }

    fun w(tag: String, message: String, cause: Throwable? = null) {
        Log.w(tag, message, cause)
        relay.add("WARN $tag: $message${describe(cause)}")
    }

    fun e(tag: String, message: String, cause: Throwable? = null) {
        Log.e(tag, message, cause)
        relay.add("ERROR $tag: $message${describe(cause)}")
    }

    /** The cause and its innermost frames on one line, as the app's log is line-based. */
    private fun describe(cause: Throwable?): String {
        if (cause == null) return ""
        val frames = cause.stackTrace.take(FRAMES).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        return ": ${cause.toString().replace('\n', ' ')} at $frames"
    }
}
