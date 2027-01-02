package dev.carplaysender.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.carplaysender.dashboard.style.CardGroup
import dev.carplaysender.dashboard.style.ListRow
import dev.carplaysender.dashboard.style.TickRow
import dev.carplaysender.launcher.CarPreferences
import dev.carplaysender.launcher.PHONE_CALLS
import dev.carplaysender.launcher.PHONE_CALLS_HINT
import dev.carplaysender.shizuku.ICarDisplayService
import kotlinx.coroutines.launch

/** Whether normal calls use the car, and a test whether this phone allows it. */
@Composable
internal fun PhoneCallsCard(test: suspend () -> Int?) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var result by rememberSaveable { mutableStateOf<String?>(null) }
    val preferences = CarPreferences.get(LocalContext.current)
    val settings by preferences.settings.collectAsStateWithLifecycle()
    CardGroup {
        TickRow(PHONE_CALLS, settings.phoneCalls, summary = PHONE_CALLS_HINT, setting = true) {
            preferences.update { it.copy(phoneCalls = !it.phoneCalls) }
        }
        ListRow(
            title = if (running) "Testing the call…" else "Test whether your phone allows it",
            summary = when {
                running -> "The other person keeps talking, then listens for beeps. This takes about 15 seconds"
                else -> result ?: "Call someone, ask them to count aloud and then to say how many beeps they hear, and tap here. Nothing is recorded"
            },
            showDivider = false,
            onClick = {
                if (!running) {
                    running = true
                    scope.launch {
                        try {
                            result = describeCallTest(test())
                        } finally {
                            running = false
                        }
                    }
                }
            }
        )
    }
}

/** @param result the flags of `testCall`, null without Shizuku */
internal fun describeCallTest(result: Int?): String = when (result) {
    null -> "This needs Shizuku. Start it and try again"
    ICarDisplayService.CALL_TEST_NO_CALL -> "There is no call. Call someone first and tap here during the call"
    ICarDisplayService.CALL_TEST_BUSY -> "A test is already running"
    else -> {
        val sent = listOf(
            ICarDisplayService.CALL_TEST_ONE_BEEP to "1", ICarDisplayService.CALL_TEST_TWO_BEEPS to "2", ICarDisplayService.CALL_TEST_THREE_BEEPS to "3"
        ).filter { result and it.first != 0 }.joinToString(", ") { it.second }
        (if (result and ICarDisplayService.CALL_TEST_HEARD != 0) "The other person could be heard. " else "The other person could not be heard. ") +
            (if (sent.isEmpty()) "No beeps could be sent." else "Beeps were sent in groups of $sent. Which groups did the other person hear?") +
            " Share the log under Diagnostics"
    }
}
