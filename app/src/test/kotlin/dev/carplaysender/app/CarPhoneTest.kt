package dev.carplaysender.app

import android.telecom.Call
import dev.carplaysender.launcher.CarCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarPhoneTest {
    private fun urgent(vararg states: Int) = CarPhone.mostUrgent(states.toList()) { CarPhone.stateOf(it) }

    @Test
    fun aNewCallComesFirstThenTheOneBeingTalkedOn() {
        assertEquals(Call.STATE_RINGING, urgent(Call.STATE_ACTIVE, Call.STATE_RINGING))
        assertEquals(Call.STATE_ACTIVE, urgent(Call.STATE_HOLDING, Call.STATE_ACTIVE))
        assertEquals(Call.STATE_ACTIVE, urgent(Call.STATE_DIALING, Call.STATE_ACTIVE))
        assertEquals(Call.STATE_HOLDING, urgent(Call.STATE_DISCONNECTED, Call.STATE_HOLDING))
        assertNull(urgent(Call.STATE_DISCONNECTED, Call.STATE_DISCONNECTING))
        assertNull(urgent())
    }

    @Test
    fun saysHowLongACallLasts() {
        val call = CarCall("Anna", CarCall.State.ACTIVE, sinceMs = 1_000)
        assertEquals("0:00", call.describe(1_999))
        assertEquals("1:05", call.describe(66_000))
        assertEquals("1:01:01", call.describe(3_662_000))
        assertEquals("0:10 · Muted", call.copy(muted = true).describe(11_000))
        assertEquals("Incoming call", CarCall("Anna", CarCall.State.INCOMING).describe(0))
    }
}
