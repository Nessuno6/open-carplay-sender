package dev.carplaysender.dashboard

import dev.carplaysender.dashboard.style.AppStyle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** What the car dashboard shows. Written and read on the main thread. */
class DashboardState(val receiverName: String, val displaySummary: String, night: Boolean, val style: AppStyle) {
    var night by mutableStateOf(night)
    var motionTest by mutableStateOf(false)
    var taps by mutableIntStateOf(0)
    /** Lets controls take focus: Compose refuses it while the window is in touch mode. Set by the UI. */
    var leaveTouchMode: () -> Unit = {}
    var lastInput by mutableStateOf("Nothing yet")
}
